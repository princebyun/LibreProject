package com.libreproject.feature.editorshell

import com.libreproject.core.common.launchReporting
import com.libreproject.core.data.DroppedTextTooLargeException
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.Twip
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Printing, password protection and X.509 signing, the save-conflict dialog and
 * text/image drops from other windows.
 */
internal class EditorDocumentServicesHandler(
    host: EditorHost,
    private val persistence: EditorPersistence,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    /** Compares the open document with another one; the callback runs once the comparison started. */
    private val compareWithDocument: (DocumentUri, () -> Unit) -> Unit,
    /** Reopens the remote origin cleanly when the user discards local edits in a sync conflict. */
    private val reloadOriginDocument: (DocumentUri) -> Unit,
    private val commitPendingFormula: suspend () -> Boolean = { true },
) : EditorDomainHandler(host, persistence::markModifiedAndScheduleCheckpoint) {

    fun handle(intent: EditorIntent.DocumentServices) {
        when (intent) {
            EditorIntent.PrintDocument -> prepareAndLaunchPrintJob()
            is EditorIntent.SaveEncryptedCopy -> persistence.encryptAndSave(intent.password)
            EditorIntent.RemovePasswordProtection -> persistence.removePasswordAndSave()
            is EditorIntent.SignDocumentWithX509 -> persistence.signWithX509(intent.signerCommonName)
            is EditorIntent.SignDocumentWithPkcs12 -> persistence.signWithPkcs12(intent.certificateUri, intent.password)
            is EditorIntent.SignDocumentWithKeyChain -> persistence.signWithKeyChain(intent.privateKey, intent.certificateChain)
            EditorIntent.ResolveConflictByCompare -> resolveConflictByCompare()
            EditorIntent.ResolveConflictKeepMine -> persistence.resolveConflictKeepMine()
            EditorIntent.ResolveConflictReloadOrigin -> persistence.resolveConflictReloadOrigin(reloadOriginDocument)
            EditorIntent.ReopenConflictDialog -> {
                uiState.update { current ->
                    current.latestConflict?.let { current.copy(activeConflict = it) } ?: current
                }
            }
            EditorIntent.DismissConflictDialog -> uiState.update { it.copy(activeConflict = null) }
            is EditorIntent.HandleDroppedText -> insertDroppedTextAt(intent.text, intent.xTwip, intent.yTwip)
            is EditorIntent.HandleDroppedTextUri -> {
                insertDroppedTextUriAt(intent.textUri, intent.xTwip, intent.yTwip, intent.onSourceReleased)
            }
            is EditorIntent.HandleDroppedImage -> {
                insertDroppedImageAt(intent.imageUri, intent.xTwip, intent.yTwip, intent.onSourceReleased)
            }
            is EditorIntent.InsertImageFromUri -> insertImageAtCurrentCursor(intent.imageUri)
        }
    }

    /**
     * Shows what changed in the origin behind this session's back: the open document (local edits)
     * is compared with the origin's current version, whose differences appear as tracked changes.
     * Once that version is in view it becomes the conflict baseline, so the merged result can be
     * saved; the conflict copy of the local edits stays where the save put it.
     */
    private fun resolveConflictByCompare() {
        val conflict = uiState.value.activeConflict ?: return
        uiState.update { it.copy(activeConflict = null) }
        launchEngine {
            // Read before the origin is copied: an edit landing in between keeps conflicting on save.
            val originModifiedMillis = workingCopyCoordinator.originModifiedMillis(conflict.originUri)
            compareWithDocument(conflict.originUri) {
                persistence.acceptOriginBaseline(originModifiedMillis)
            }
        }
    }

    /** Renders the working copy to a temporary PDF and hands it to the system print dialog. */
    fun prepareAndLaunchPrintJob() {
        val session = uiState.value.session ?: return
        if (uiState.value.isPrinting) return
        uiState.update { it.copy(isPrinting = true) }
        scope.launchReporting(
            onFailure = { emitError(R.string.editor_error_print, it) },
            onFinally = { uiState.update { it.copy(isPrinting = false) } },
        ) {
            if (!session.isReadOnly && !commitPendingFormula()) return@launchReporting
            val pdfFile = workingCopyCoordinator.preparePrintablePdf(session).getOrThrow()
            sideEffects.trySend(
                EditorSideEffect.LaunchSystemPrintJob(
                    jobName = session.displayName,
                    pdfTempPath = pdfFile.absolutePath,
                ),
            )
        }
    }

    private fun insertDroppedTextAt(text: String, xTwip: Twip, yTwip: Twip) {
        val session = uiState.value.session ?: return
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (session.isReadOnly || normalized.isEmpty()) return
        launchEngine {
            gateway.postClick(session, xTwip, yTwip)
            val lines = normalized.split('\n')
            for (index in lines.indices) {
                val line = lines[index]
                if (line.isNotEmpty()) {
                    for (phase in listOf(LokEngineGateway.ImeCompositionPhase.COMPOSING, LokEngineGateway.ImeCompositionPhase.COMMITTED)) {
                        gateway.postImeExtTextInput(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            phase = phase,
                            text = line,
                        )
                    }
                }
                if (index < lines.lastIndex) {
                    // Split multiline dropped text via real Return keystrokes (#51).
                    gateway.postKeyStroke(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        charCode = 13,
                        keyCode = VCL_KEY_RETURN,
                    )
                }
            }
            sideEffects.trySend(EditorSideEffect.ShowDroppedTextToast)
        }
        markModified()
    }

    /** Reads a dropped text file URI off the main thread capped at 256 KiB and always releases the drag grant (#26). */
    private fun insertDroppedTextUriAt(
        textUri: DocumentUri,
        xTwip: Twip,
        yTwip: Twip,
        onSourceReleased: () -> Unit,
    ) {
        val releaseSource = onceOnly(onSourceReleased)
        val session = uiState.value.session
        if (session == null || session.isReadOnly) {
            releaseSource()
            return
        }
        launchEngine {
            val readResult = try {
                workingCopyCoordinator.readDroppedTextSnippet(textUri)
            } finally {
                releaseSource()
            }
            readResult
                .onSuccess { snippet -> insertDroppedTextAt(snippet, xTwip, yTwip) }
                .onFailure { err ->
                    if (err is DroppedTextTooLargeException) {
                        emitError(R.string.editor_error_drop_text_too_large)
                    } else {
                        emitError(R.string.editor_error_drop_text, err)
                    }
                }
        }.invokeOnCompletion { releaseSource() }
    }

    /**
     * Copies the dropped image next to the working copy, then clicks at the drop point and inserts it
     * there. [onSourceReleased] runs exactly once, as soon as the copy no longer needs the source.
     */
    private fun insertDroppedImageAt(
        imageUri: DocumentUri,
        xTwip: Twip,
        yTwip: Twip,
        onSourceReleased: () -> Unit,
    ) {
        val releaseSource = onceOnly(onSourceReleased)
        val session = uiState.value.session
        if (session == null || session.isReadOnly) {
            releaseSource()
            return
        }
        launchEngine {
            val stagedResult = try {
                workingCopyCoordinator.stageComparisonFile(imageUri, sessionId = session.sessionId)
            } finally {
                // The copy is done (or failed): the source grant is no longer needed.
                releaseSource()
            }
            stagedResult
                .onSuccess { staged ->
                    gateway.postClick(session, xTwip, yTwip)
                    gateway.postUnoCall(session, EngineCommands.insertGraphic(staged.localFilePath))
                    markModified()
                    sideEffects.trySend(EditorSideEffect.ShowDroppedImageToast(staged.displayName))
                }
                .onFailure { err ->
                    emitError(R.string.editor_error_drop_image, err)
                }
        }.invokeOnCompletion { releaseSource() }
    }

    private fun insertImageAtCurrentCursor(imageUri: DocumentUri) {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        launchEngine {
            workingCopyCoordinator.stageComparisonFile(imageUri, sessionId = session.sessionId)
                .onSuccess { staged ->
                    gateway.postUnoCall(session, EngineCommands.insertGraphic(staged.localFilePath))
                    markModified()
                    sideEffects.trySend(EditorSideEffect.ShowDroppedImageToast(staged.displayName))
                }
                .onFailure { err ->
                    emitError(R.string.editor_error_drop_image, err)
                }
        }
    }

    private fun onceOnly(action: () -> Unit): () -> Unit {
        val done = AtomicBoolean(false)
        return { if (done.compareAndSet(false, true)) action() }
    }

    private companion object {
        const val VCL_KEY_RETURN = 1280
    }
}
