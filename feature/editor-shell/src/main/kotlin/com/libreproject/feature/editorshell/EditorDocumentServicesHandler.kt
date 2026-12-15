package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.MacroExecutionPolicy
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Printing, password protection and X.509 signing, StarBasic macros, the save-conflict dialog and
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
) : EditorDomainHandler(host, persistence::markModifiedAndScheduleCheckpoint) {

    fun handle(intent: EditorIntent.DocumentServices) {
        when (intent) {
            EditorIntent.PrintDocument -> prepareAndLaunchPrintJob()
            is EditorIntent.SaveEncryptedCopy -> persistence.encryptAndSave(intent.password)
            is EditorIntent.SignDocumentWithX509 -> persistence.signWithX509(intent.signerCommonName)
            is EditorIntent.SetMacroPolicy -> uiState.update { it.copy(macroPolicy = intent.policy) }
            is EditorIntent.ApproveAndRunMacro -> {
                val state = uiState.value
                val session = state.session ?: return
                if (session.isReadOnly) {
                    emitError(R.string.editor_error_macro_read_only)
                    return
                }
                if (!isMacroExecutionAllowed(state.macroPolicy, state.securityState.signatureState)) {
                    val errorRes = if (state.macroPolicy == MacroExecutionPolicy.TRUSTED_ONLY) {
                        R.string.editor_error_macro_untrusted_signature
                    } else {
                        R.string.editor_error_macro_blocked
                    }
                    emitError(errorRes)
                    return
                }
                launchEngine {
                    gateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.RUN_MACRO,
                        args = mapOf("ScriptUri" to UnoArgValue.Str(intent.macro.scriptUri)),
                    )
                    sideEffects.trySend(EditorSideEffect.ShowMacroExecutedToast(intent.macro.macroName))
                }
            }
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
        scope.launch {
            uiState.update { it.copy(isPrinting = true) }
            workingCopyCoordinator.preparePrintablePdf(session)
                .onSuccess { pdfFile ->
                    uiState.update { it.copy(isPrinting = false) }
                    sideEffects.trySend(
                        EditorSideEffect.LaunchSystemPrintJob(
                            jobName = session.displayName,
                            pdfTempPath = pdfFile.absolutePath,
                        ),
                    )
                }
                .onFailure { err ->
                    uiState.update { it.copy(isPrinting = false) }
                    emitError(R.string.editor_error_print, err.message)
                }
        }
    }

    private fun insertDroppedTextAt(text: String, xTwip: Twip, yTwip: Twip) {
        val session = uiState.value.session ?: return
        val normalized = text.trim()
        if (session.isReadOnly || normalized.isEmpty()) return
        launchEngine {
            for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
                gateway.postTouchEvent(
                    sessionId = session.sessionId,
                    viewId = session.primaryViewId,
                    action = action,
                    xTwip = xTwip,
                    yTwip = yTwip,
                )
            }
            for (phase in listOf(LokEngineGateway.ImeCompositionPhase.COMPOSING, LokEngineGateway.ImeCompositionPhase.COMMITTED)) {
                gateway.postImeExtTextInput(
                    sessionId = session.sessionId,
                    viewId = session.primaryViewId,
                    phase = phase,
                    text = normalized,
                )
            }
            sideEffects.trySend(EditorSideEffect.ShowDroppedTextToast)
        }
        markModified()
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
                    for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
                        gateway.postTouchEvent(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            action = action,
                            xTwip = xTwip,
                            yTwip = yTwip,
                        )
                    }
                    gateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.INSERT_GRAPHIC,
                        args = mapOf("FileName" to UnoArgValue.Str(toLokFileUrl(staged.localFilePath))),
                    )
                    markModified()
                    sideEffects.trySend(EditorSideEffect.ShowDroppedImageToast(staged.displayName))
                }
                .onFailure { err ->
                    emitError(R.string.editor_error_drop_image, err.message)
                }
        }.invokeOnCompletion { releaseSource() }
    }

    private fun insertImageAtCurrentCursor(imageUri: DocumentUri) {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        launchEngine {
            workingCopyCoordinator.stageComparisonFile(imageUri, sessionId = session.sessionId)
                .onSuccess { staged ->
                    gateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.INSERT_GRAPHIC,
                        args = mapOf("FileName" to UnoArgValue.Str(toLokFileUrl(staged.localFilePath))),
                    )
                    markModified()
                    sideEffects.trySend(EditorSideEffect.ShowDroppedImageToast(staged.displayName))
                }
                .onFailure { err ->
                    emitError(R.string.editor_error_drop_image, err.message)
                }
        }
    }

    private fun toLokFileUrl(localPath: String): String {
        val normalized = File(localPath).absolutePath.replace('\\', '/')
        val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
        return URI("file", "", absolutePath, null).toASCIIString()
    }

    private fun onceOnly(action: () -> Unit): () -> Unit {
        val done = AtomicBoolean(false)
        return { if (done.compareAndSet(false, true)) action() }
    }
}

/**
 * Pure policy check for StarBasic macro execution:
 * - [MacroExecutionPolicy.BLOCK_ALL]: always denied.
 * - [MacroExecutionPolicy.TRUSTED_ONLY]: permitted strictly when the document carries a CA-verified [SignatureState.VALID] signature.
 * - [MacroExecutionPolicy.PROMPT_ALWAYS]: permitted after explicit user approval.
 */
internal fun isMacroExecutionAllowed(
    policy: MacroExecutionPolicy,
    signatureState: SignatureState,
): Boolean = when (policy) {
    MacroExecutionPolicy.BLOCK_ALL -> false
    MacroExecutionPolicy.TRUSTED_ONLY -> signatureState == SignatureState.VALID
    MacroExecutionPolicy.PROMPT_ALWAYS -> true
}
