package com.libreproject.feature.editorshell

import com.libreproject.core.common.launchReporting
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.OriginChangedExternallyException
import com.libreproject.core.data.SaveOriginOutcome
import com.libreproject.core.data.SharedFile
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Everything that writes the open document: the debounced working-copy checkpoint, saving to the
 * origin (plain, encrypted or signed), export, the final save on Back and the release on teardown.
 * All writes are serialized by [persistenceMutex]; [editTracker] decides what is still unsaved.
 */
internal class EditorPersistence(
    private val host: EditorHost,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    private val securityInspector: DocumentSecurityInspector,
    private val templateStore: TemplateStore,
) {
    private val uiState = host.uiState
    private val scope = host.scope
    private val sideEffects = host.sideEffects

    private var originBaselineModifiedMillis: Long = 0L
    private var idleCheckpointJob: Job? = null
    private val persistenceMutex = Mutex()

    private val editTracker = EditSequenceTracker()

    /** `true` once the native session was closed (Back) or handed to background release (onCleared). */
    private var sessionReleased: Boolean = false

    /** How long editing has to pause before a checkpoint. */
    var autoSaveDelayMillis: Long = EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS

    /** What the user chose for the PDF whose target is being picked. */
    private var chosenPdfOptions: PdfExportOptions? = null

    /** Edit snapshot at which a Back-flush failed; a second Back without newer edits leaves, keeping recovery data. */
    private var failedExitFlushSequence: Long? = null

    /** Whether the user was told that editing this signed document costs it its signature. */
    private var signatureLossNoticed: Boolean = false

    /** The engine's undo list when it last wrote the working copy; see [recordUnreportedEdits]. */
    private var savedUndoList: String? = null

    /** The engine wrote the working copy, but could not tell its undo list. */
    private var isUndoListUnknown = false

    private var unreportedEditsJob: Job? = null

    private var tabColorJob: Job? = null

    private var isCheckpointSoon = false

    /** Forgets the previous document's write state before a (re)open. */
    fun resetForNewSession() {
        signatureLossNoticed = false
        savedUndoList = null
        isUndoListUnknown = false
        unreportedEditsJob?.cancel()
        tabColorJob?.cancel()
        idleCheckpointJob?.cancel()
        editTracker.reset(workingCopyAheadOfOrigin = false)
        sessionReleased = false
        failedExitFlushSequence = null
        uiState.update { it.copy(isClosing = false) }
    }

    /** A session was opened; a crash-recovered working copy starts ahead of its origin. */
    fun onSessionAcquired(originBaselineModifiedMillis: Long, recoveredFromCrash: Boolean) {
        this.originBaselineModifiedMillis = originBaselineModifiedMillis
        editTracker.reset(workingCopyAheadOfOrigin = recoveredFromCrash)
    }

    /**
     * The user compared the document with the origin version of [originModifiedMillis] after a save
     * conflict, so its external changes are now in view: later saves only conflict on newer edits.
     */
    fun acceptOriginBaseline(originModifiedMillis: Long) {
        host.launchEngine {
            persistenceMutex.withLock {
                val session = uiState.value.session ?: return@withLock
                if (sessionReleased) return@withLock
                originBaselineModifiedMillis = originModifiedMillis
                workingCopyCoordinator.acceptOriginBaseline(session, originModifiedMillis)
            }
        }
    }

    fun cancelIdleCheckpoint() {
        idleCheckpointJob?.cancel()
    }

    fun markModifiedAndScheduleCheckpoint() {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        editTracker.recordEdit()
        noticeSignatureLoss()
        uiState.update { current ->
            current.copy(
                session = current.session?.copy(isModified = true),
                syncStatus = SyncBadgeState.MODIFIED_LOCAL,
            )
        }
        scheduleIdleCheckpoint()
    }

    /** The engine's `.uno:ModifiedStatus` state ([rawState] is `true` or `false`). */
    fun onEngineModifiedStatus(rawState: String) {
        val trimmed = rawState.trim()
        if (trimmed.equals("true", ignoreCase = true)) {
            markModifiedAndScheduleCheckpoint()
        } else if (trimmed.equals("false", ignoreCase = true)) {
            // Undoing everything clears it, while the origin may hold the edits that were undone.
            // Origin dirtiness comes from editTracker, never from this flag.
            publishPersistenceState()
        }
    }

    /** Pointer and dialog input went to the engine, which may have changed the document with it. */
    fun onUnrecordedInput() {
        if (savedUndoList == null) return
        unreportedEditsJob?.cancel()
        unreportedEditsJob = host.launchEngine {
            // The engine takes the input a moment after it was posted.
            delay(UNREPORTED_EDITS_DELAY_MILLIS)
            persistenceMutex.withLock {
                val session = uiState.value.session ?: return@withLock
                if (!sessionReleased) recordUnreportedEdits(session)
            }
        }
    }

    /**
     * The engine only reports the change that makes the document count as modified, and writing the
     * working copy does not end that. Of the edits this app does not record itself, such as an object
     * moved with the mouse, its undo list tells after that. Requires [persistenceMutex].
     */
    private suspend fun recordUnreportedEdits(session: DocumentSession) {
        val saved = savedUndoList
        if (saved == null || session.isReadOnly || editTracker.hasUncheckpointedEdits) return
        val current = undoList(session) ?: return
        if (current != saved) markModifiedAndScheduleCheckpoint()
    }

    private suspend fun undoList(session: DocumentSession): String? =
        host.gateway.getCommandValues(session.sessionId, UnoCommand.UNDO.command).getOrNull()

    /** Runs [write], in which the engine writes the working copy, and remembers what it held. */
    private suspend fun <T> writeByEngine(session: DocumentSession, write: suspend () -> Result<T>): Result<T> {
        // Taken before, so that an edit made meanwhile counts as one the file lacks.
        val undoList = undoListToWrite(session)
        return write().onSuccess { rememberWritten(session, undoList) }
    }

    /** A formula is held by the app, and the engine's document only shows it. */
    private suspend fun undoListToWrite(session: DocumentSession): String? =
        if (session.family == DocumentFamily.MATH) null else undoList(session)

    private fun rememberWritten(session: DocumentSession, undoList: String?) {
        savedUndoList = undoList
        isUndoListUnknown = undoList == null && session.family != DocumentFamily.MATH
    }

    private fun noticeSignatureLoss() {
        if (!isSigned || signatureLossNoticed) return
        signatureLossNoticed = true
        sideEffects.trySend(EditorSideEffect.ShowSignatureLossNotice)
    }

    private val isSigned: Boolean get() = uiState.value.securityState.signatureState != SignatureState.NONE

    /**
     * The engine drops the signature whenever it saves. While it has nothing new to save, the working
     * copy goes to the origin as it is. Ask after [recordUnreportedEdits].
     */
    private val keepsSignature: Boolean
        get() = isSigned && !editTracker.hasUncheckpointedEdits && !isUndoListUnknown

    /** The working copy was written: the signature shown must be the one in it. */
    private suspend fun refreshSignature(session: DocumentSession) {
        if (!isSigned) return
        val inFile = securityInspector.inspectSecurity(session.workingFilePath)
        uiState.update {
            it.copy(
                session = it.session?.copy(signatureState = inFile.signatureState),
                // Not whether it has a password: one that did not reach the origin does not count.
                securityState = it.securityState.copy(
                    signatureState = inFile.signatureState,
                    signatures = inFile.signatures,
                ),
            )
        }
    }

    /** Shows the sheet tab colors of the working copy of [session], where the engine has written them. */
    fun readSheetTabColors(session: DocumentSession) {
        if (session.family != DocumentFamily.CALC) return
        tabColorJob?.cancel()
        tabColorJob = host.launchEngine {
            val colors = workingCopyCoordinator.readSheetTabColors(session) ?: return@launchEngine
            uiState.update { current ->
                if (current.session?.sessionId != session.sessionId) return@update current
                current.copy(calcState = current.calcState.copy(sheetTabColors = colors))
            }
        }
    }

    /** A change that only shows once the working copy was written: checkpoint without the long wait. */
    fun checkpointSoon() = scheduleIdleCheckpoint(SOON_MILLIS)

    /** The app left the foreground: checkpoint now instead of waiting for the idle delay. */
    fun checkpointNow() {
        idleCheckpointJob?.cancel()
        launchCheckpoint()
    }

    private fun launchCheckpoint() {
        scope.launchReporting(onFailure = { host.emitError(R.string.editor_error_autosave, it) }) {
            checkpointIfNeeded()
        }
    }

    /**
     * Debounced checkpoint. Only the delay belongs to [idleCheckpointJob]: a new edit restarts the
     * countdown without cancelling a checkpoint whose native save is already in flight.
     */
    private fun scheduleIdleCheckpoint(delayMillis: Long = autoSaveDelayMillis) {
        val isSoon = delayMillis <= SOON_MILLIS
        // The engine's report of the very change that is to be written soon must not put it off.
        if (!isSoon && isCheckpointSoon && idleCheckpointJob?.isActive == true) return
        isCheckpointSoon = isSoon
        idleCheckpointJob?.cancel()
        idleCheckpointJob = scope.launch {
            delay(delayMillis)
            launchCheckpoint()
        }
    }

    /**
     * Mirrors [editTracker] into the UI after a persistence step: edits made while the write was in
     * flight keep the document modified and get a new checkpoint scheduled.
     */
    private fun publishPersistenceState() {
        val unsaved = editTracker.hasUnsavedOriginChanges
        uiState.update { current ->
            current.copy(
                session = current.session?.copy(isModified = unsaved),
                syncStatus = if (unsaved) SyncBadgeState.MODIFIED_LOCAL else SyncBadgeState.SAVED,
            )
        }
        if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
    }

    /** Writes edits made since the last checkpoint to the working copy; a failure is shown to the user. */
    suspend fun checkpointIfNeeded() {
        persistenceMutex.withLock {
            val session = uiState.value.session ?: return
            if (sessionReleased) return
            checkpointEdits(session).onFailure { err ->
                host.emitError(R.string.editor_error_autosave, err)
            }
        }
    }

    /** Requires [persistenceMutex]. */
    private suspend fun checkpointEdits(session: DocumentSession): Result<Unit> {
        recordUnreportedEdits(session)
        if (session.isReadOnly || !editTracker.hasUncheckpointedEdits) return Result.success(Unit)
        val snapshot = editTracker.snapshot()
        return writeByEngine(session) { workingCopyCoordinator.checkpointWorkingCopy(session) }.onSuccess {
            editTracker.markCheckpointed(snapshot)
            refreshSignature(session)
            readSheetTabColors(session)
        }
    }

    /** Serializes a write/export operation under [persistenceMutex], guarding against closed/read-only sessions. */
    private fun runExclusiveWrite(
        cancelCheckpoint: Boolean = true,
        requireWritable: Boolean = true,
        block: suspend (DocumentSession) -> Unit,
    ) {
        val current = uiState.value.session ?: return
        if (requireWritable && current.isReadOnly) return
        if (cancelCheckpoint) idleCheckpointJob?.cancel()
        scope.launchReporting(
            onFailure = { failure ->
                // The operations report their own failures; whatever else happens must not leave the editor locked.
                uiState.update { it.copy(isExporting = false, isClosing = false) }
                if (!sessionReleased) publishPersistenceState()
                host.emitError(R.string.editor_error_save, failure)
            },
        ) {
            persistenceMutex.withLock {
                val active = uiState.value.session ?: return@withLock
                if (sessionReleased || (requireWritable && active.isReadOnly)) return@withLock
                block(active)
            }
        }
    }

    /** The origin now holds every edit up to [snapshot]; callers publish the state and notify the user. */
    private fun acknowledgeOriginSave(snapshot: Long, originModifiedMillis: Long) {
        editTracker.markOriginSaved(snapshot)
        originBaselineModifiedMillis = originModifiedMillis
        uiState.update { it.copy(activeConflict = null, latestConflict = null) }
    }

    fun saveToOrigin() {
        runExclusiveWrite { activeSession ->
            uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(activeSession)
            // Edits arriving after this point are not acknowledged by this save.
            val snapshot = editTracker.snapshot()
            val saved = if (keepsSignature) {
                workingCopyCoordinator.writeWorkingCopyToOrigin(activeSession, originBaselineModifiedMillis)
            } else {
                writeByEngine(activeSession) {
                    workingCopyCoordinator.saveToOriginWithConflictCheck(activeSession, originBaselineModifiedMillis)
                }.onSuccess { readSheetTabColors(activeSession) }
            }
            saved
                .onSuccess { outcome ->
                    refreshSignature(activeSession)
                    when (outcome) {
                        is SaveOriginOutcome.Saved -> {
                            acknowledgeOriginSave(snapshot, outcome.originModifiedMillis)
                            publishPersistenceState()
                            sideEffects.trySend(EditorSideEffect.ShowSavedToast)
                        }
                        is SaveOriginOutcome.ConflictPreserved -> onConflictPreserved(snapshot, outcome)
                    }
                }
                .onFailure { err ->
                    uiState.update { it.copy(syncStatus = SyncBadgeState.MODIFIED_LOCAL) }
                    host.emitError(R.string.editor_error_save, err)
                    if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
                }
        }
    }

    /**
     * Resolves an active sync conflict by keeping the user's local edits and overwriting the origin
     * (the conflict copy preserved earlier remains untouched in `conflicts/` as an extra safety net).
     */
    fun resolveConflictKeepMine() {
        runExclusiveWrite { activeSession ->
            uiState.update { it.copy(activeConflict = null, syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(activeSession)
            val snapshot = editTracker.snapshot()
            val saved = if (keepsSignature) {
                workingCopyCoordinator.overwriteOriginWithWorkingCopy(activeSession)
            } else {
                writeByEngine(activeSession) { workingCopyCoordinator.saveToOrigin(activeSession) }
                    .onSuccess { readSheetTabColors(activeSession) }
            }
            saved
                .onSuccess { newOriginModifiedMillis ->
                    refreshSignature(activeSession)
                    acknowledgeOriginSave(snapshot, newOriginModifiedMillis)
                    publishPersistenceState()
                    sideEffects.trySend(EditorSideEffect.ShowSavedToast)
                }
                .onFailure { err ->
                    uiState.update { it.copy(syncStatus = SyncBadgeState.CONFLICT) }
                    host.emitError(R.string.editor_error_save, err)
                }
        }
    }

    /**
     * Resolves an active sync conflict by closing the current session cleanly (keeping the saved
     * conflict copy in `conflicts/`) and reopening the remote origin's latest version.
     */
    fun resolveConflictReloadOrigin(onReloadOrigin: (DocumentUri) -> Unit) {
        runExclusiveWrite(requireWritable = false) { activeSession ->
            uiState.update { it.copy(activeConflict = null, latestConflict = null, syncStatus = SyncBadgeState.SYNCING) }
            workingCopyCoordinator.flushAndCloseSession(
                session = activeSession,
                flushToOrigin = false,
                hasUnsavedChanges = false,
            ).onSuccess {
                sessionReleased = true
                sideEffects.trySend(EditorSideEffect.ShowConflictReloadedToast)
                onReloadOrigin(activeSession.originUri)
            }.onFailure { err ->
                uiState.update { it.copy(syncStatus = SyncBadgeState.CONFLICT) }
                host.emitError(R.string.editor_error_save, err)
            }
        }
    }

    /**
     * Protects the document with [password]. The coordinator seals the working copy after every
     * engine save from now on, so this save, later checkpoints and the origin all stay encrypted
     * (encrypting first and saving afterwards let the engine overwrite the encrypted copy in plain).
     */
    fun encryptAndSave(password: String) {
        if (password.isBlank()) return
        runExclusiveWrite { active ->
            uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(active)
            val snapshot = editTracker.snapshot()
            writeByEngine(active) {
                workingCopyCoordinator.applyPasswordProtectionAndSave(active, password, originBaselineModifiedMillis)
            }
                .onSuccess { outcome ->
                    // Either way the working copy is now sealed with the password.
                    val refreshedSecurity = securityInspector.inspectSecurity(active.workingFilePath)
                    uiState.update { current ->
                        current.copy(
                            session = current.session?.copy(signatureState = refreshedSecurity.signatureState),
                            securityState = refreshedSecurity,
                        )
                    }
                    readSheetTabColors(active)
                    when (outcome) {
                        is SaveOriginOutcome.Saved -> {
                            acknowledgeOriginSave(snapshot, outcome.originModifiedMillis)
                            publishPersistenceState()
                            sideEffects.trySend(EditorSideEffect.ShowEncryptedToast)
                        }
                        is SaveOriginOutcome.ConflictPreserved -> onConflictPreserved(snapshot, outcome)
                    }
                }
                .onFailure { err ->
                    // The working copy is the one from before, with its signature.
                    publishPersistenceState()
                    host.emitError(R.string.editor_error_encrypt_save, err)
                }
        }
    }

    /**
     * Signs the saved document. The signature is added to the package after the engine's save and
     * written to the origin as is: another engine save would drop it again (as any later edit,
     * which invalidates the signature, does).
     */
    fun signWithX509(signerCommonName: String) {
        runExclusiveWrite { active ->
            endShapeTextEdit(active)
            recordUnreportedEdits(active)
            // The signature is a change the origin lacks until written. Recorded before the engine
            // saves, so that an edit made from here on counts as one the signed file lacks.
            val signedSnapshot = editTracker.recordEdit()
            writeByEngine(active) { workingCopyCoordinator.checkpointWorkingCopy(active) }.onFailure { err ->
                editTracker.withdrawEdit(signedSnapshot)
                publishPersistenceState()
                host.emitError(R.string.editor_error_sign, err)
                return@runExclusiveWrite
            }
            editTracker.markCheckpointed(signedSnapshot)
            securityInspector.signDocumentArchive(
                workingFilePath = active.workingFilePath,
                signerCommonName = signerCommonName,
            ).onSuccess { updatedSecurity ->
                signatureLossNoticed = false
                uiState.update { current ->
                    current.copy(
                        session = current.session?.copy(signatureState = updatedSecurity.signatureState),
                        securityState = updatedSecurity,
                    )
                }
                uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                var conflict: SaveOriginOutcome.ConflictPreserved? = null
                workingCopyCoordinator.writeWorkingCopyToOrigin(active, originBaselineModifiedMillis)
                    .onSuccess { outcome ->
                        when (outcome) {
                            is SaveOriginOutcome.Saved -> {
                                acknowledgeOriginSave(signedSnapshot, outcome.originModifiedMillis)
                                sideEffects.trySend(EditorSideEffect.ShowSignedToast)
                            }
                            is SaveOriginOutcome.ConflictPreserved -> conflict = outcome
                        }
                    }
                    .onFailure { err ->
                        host.emitError(R.string.editor_error_signed_save, err)
                    }
                // After the badge refresh, so the conflict badge is the one that stays.
                publishPersistenceState()
                conflict?.let { onConflictPreserved(signedSnapshot, it) }
                // Typed while the file was being signed: the next save ends the signature again.
                if (editTracker.hasUncheckpointedEdits) noticeSignatureLoss()
            }.onFailure { err ->
                editTracker.withdrawEdit(signedSnapshot)
                refreshSignature(active)
                publishPersistenceState()
                host.emitError(R.string.editor_error_sign, err)
            }
        }
    }

    /**
     * What is typed into a shape joins the engine's undo list only when the shape is left, although
     * the file has it already. After signing that would count as an edit, and end the signature.
     */
    private suspend fun endShapeTextEdit(session: DocumentSession) {
        val isSlide = session.family == DocumentFamily.IMPRESS || session.family == DocumentFamily.DRAW
        if (!isSlide || !uiState.value.selectionOverlay.isCaretVisible) return
        host.gateway.pressEscape(session)
        withTimeoutOrNull(SHAPE_TEXT_TIMEOUT_MILLIS) { uiState.first { !it.selectionOverlay.isCaretVisible } }
    }

    /**
     * The origin changed outside this editor since the last save: the local version was kept as a
     * conflict copy instead of overwriting the external changes.
     */
    private fun onConflictPreserved(snapshot: Long, outcome: SaveOriginOutcome.ConflictPreserved) {
        editTracker.markCheckpointed(snapshot)
        uiState.update { current ->
            current.copy(
                syncStatus = SyncBadgeState.CONFLICT,
                activeConflict = outcome.conflict,
                latestConflict = outcome.conflict,
            )
        }
        sideEffects.trySend(
            EditorSideEffect.OpenConflictComparison(
                originalUri = outcome.conflict.originUri,
                conflictCopyUri = outcome.conflict.conflictCopyUri,
            ),
        )
    }

    fun choosePdfOptions(options: PdfExportOptions) {
        chosenPdfOptions = options
    }

    fun export(format: ExportFormat, targetUri: DocumentUri) {
        val chosen = chosenPdfOptions
        chosenPdfOptions = null
        if (format == ExportFormat.PDF && chosen == null) {
            // The app was restarted while the target was picked. The choice may have been a password,
            // so the document must not be written without asking again.
            host.emitError(R.string.editor_error_pdf_options_lost)
            return
        }
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = false) { activeSession ->
            uiState.update { it.copy(isExporting = true) }
            workingCopyCoordinator.exportWorkingCopy(
                session = activeSession,
                targetUri = targetUri,
                formatFilter = format.lokFilterFormat,
                pdfOptions = chosen ?: PdfExportOptions(),
            ).onSuccess {
                uiState.update { it.copy(isExporting = false) }
                sideEffects.trySend(EditorSideEffect.ShowExportedToast(format))
            }.onFailure { err ->
                uiState.update { it.copy(isExporting = false) }
                host.emitError(R.string.editor_error_export, err)
            }
        }
    }

    fun saveAsTemplate(name: String) {
        if (name.isBlank() || uiState.value.session?.family?.templateExtension == null) return
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = false) { activeSession ->
            // Neither the template nor the documents made from it would ask for the password.
            if (uiState.value.securityState.isPasswordEncrypted) {
                host.emitError(R.string.editor_error_template_encrypted)
                return@runExclusiveWrite
            }
            uiState.update { it.copy(isExporting = true) }
            val saved = templateStore.addTemplate(name, activeSession.family) { target ->
                workingCopyCoordinator.writeTemplate(activeSession, target).getOrThrow()
            }
            uiState.update { it.copy(isExporting = false) }
            saved
                .onSuccess { sideEffects.trySend(EditorSideEffect.ShowTemplateSavedToast(it.displayName)) }
                .onFailure { host.emitError(R.string.editor_error_template, it) }
        }
    }

    fun sharePdf(options: PdfExportOptions) = share { session ->
        workingCopyCoordinator.prepareSharedPdf(session, options)
    }

    fun shareDocument() = share { session ->
        checkpointEdits(session).getOrThrow()
        workingCopyCoordinator.prepareSharedDocument(session)
    }

    private fun share(prepare: suspend (DocumentSession) -> Result<SharedFile>) {
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = false) { activeSession ->
            uiState.update { it.copy(isExporting = true) }
            val prepared = suspendRunCatching { prepare(activeSession).getOrThrow() }
            uiState.update { it.copy(isExporting = false) }
            prepared
                .onSuccess { sideEffects.trySend(EditorSideEffect.ShareFile(it.file.path, it.needsPassword)) }
                .onFailure { host.emitError(R.string.editor_error_share, it) }
        }
    }

    /**
     * Desktop LibreOffice "File -> Save As": writes the open document to [targetUri] in [format]
     * (e.g. `.docx`, `.xlsx`, `.pptx`, `.doc`, `.xls`, `.ppt`, `.odt`, `.ods`, `.odp`).
     * When [format] is editable, closes the previous session cleanly and opens [targetUri] so
     * subsequent saves target the new file and format.
     */
    fun saveAs(
        format: ExportFormat,
        targetUri: DocumentUri,
        onOpenSaved: (DocumentUri) -> Unit,
    ) {
        if (!format.isEditableDocument) {
            export(format, targetUri)
            return
        }
        exportThenSwitch(format, targetUri, EditorSideEffect.ShowSavedAsToast(format), onOpenSaved)
    }

    /**
     * Creates a writable copy of a read-only document at [targetUri] and immediately switches the
     * editor over to that new editable copy.
     */
    fun saveEditableCopyAndOpen(
        format: ExportFormat,
        targetUri: DocumentUri,
        onOpenCopy: (DocumentUri) -> Unit,
    ) {
        exportThenSwitch(format, targetUri, EditorSideEffect.ShowEditableCopyOpenedToast, onOpenCopy)
    }

    /**
     * Writes the document to [targetUri] in [format], closes this session and opens the new file.
     * The old session is closed as clean, so nothing may be missing from the new file: the editor
     * takes no input meanwhile (`isClosing`), and edits that were still on their way to the engine
     * when the export started are picked up by a second export.
     */
    private fun exportThenSwitch(
        format: ExportFormat,
        targetUri: DocumentUri,
        savedNotice: EditorSideEffect,
        onOpenSaved: (DocumentUri) -> Unit,
    ) {
        runExclusiveWrite(cancelCheckpoint = true, requireWritable = false) { activeSession ->
            uiState.update { it.copy(isExporting = true, isClosing = true) }
            suspend fun exportDocument() = workingCopyCoordinator.exportWorkingCopy(
                session = activeSession,
                targetUri = targetUri,
                formatFilter = format.lokFilterFormat,
            )

            val exportedSnapshot = editTracker.snapshot()
            var exported = exportDocument()
            if (exported.isSuccess && editTracker.snapshot() != exportedSnapshot) {
                exported = exportDocument()
            }
            exported.onSuccess {
                // The new file holds everything: even if closing fails, the editor moves on to it.
                workingCopyCoordinator.flushAndCloseSession(
                    session = activeSession,
                    flushToOrigin = false,
                    hasUnsavedChanges = false,
                ).onFailure {
                    workingCopyCoordinator.releaseSessionInBackground(
                        session = activeSession,
                        checkpointPendingEdits = false,
                        hasUnsavedChanges = false,
                    )
                }
                sessionReleased = true
                uiState.update { it.copy(isExporting = false, isClosing = false) }
                sideEffects.trySend(savedNotice)
                onOpenSaved(targetUri)
            }.onFailure { err ->
                uiState.update { it.copy(isExporting = false, isClosing = false) }
                host.emitError(R.string.editor_error_export, err)
                // The pending checkpoint was cancelled above, and the document stays open.
                if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
            }
        }
    }

    /**
     * Final Back: writes unsaved edits to the origin and closes the session. A failed write keeps the
     * document open (nothing is lost) and tells the user; a second Back without newer edits then
     * leaves anyway, keeping the working copy as a recoverable journal instead of discarding it.
     */
    fun closeDocumentFromBack() {
        if (uiState.value.isClosing) return
        idleCheckpointJob?.cancel()
        val hasSession = uiState.value.session != null && !sessionReleased
        if (hasSession) {
            uiState.update { it.copy(isClosing = true) }
        }
        scope.launchReporting(onFailure = ::onCloseFailed) {
            val closeResult = persistenceMutex.withLock {
                val session = uiState.value.session
                if (session == null || sessionReleased) return@withLock Result.success(Unit)
                recordUnreportedEdits(session)
                val snapshot = editTracker.snapshot()
                // Read-only sessions only carry "unsaved" state when recovered; they keep it as a journal.
                val unsaved = editTracker.hasUnsavedOriginChanges
                val flush = unsaved && !session.isReadOnly && failedExitFlushSequence != snapshot
                if (flush) {
                    uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                }
                if (unsaved && !flush && !session.isReadOnly) {
                    // Leaving after a failed save: make sure in-memory edits reach the recoverable working copy.
                    if (!keepsSignature) workingCopyCoordinator.checkpointWorkingCopy(session)
                }
                val letEngineSave = !keepsSignature
                val undoList = if (flush && letEngineSave) undoListToWrite(session) else null
                workingCopyCoordinator.flushAndCloseSession(
                    session = session,
                    flushToOrigin = flush,
                    letEngineSave = letEngineSave,
                    hasUnsavedChanges = unsaved,
                    // Same external-change check as Save: Back must not overwrite someone else's edit.
                    baselineOriginModifiedMillis = originBaselineModifiedMillis,
                )
                    .onSuccess {
                        sessionReleased = true
                        failedExitFlushSequence = null
                        if (flush) editTracker.markOriginSaved(snapshot)
                    }
                    .onFailure { err ->
                        // A second Back then leaves without writing, keeping the edits recoverable.
                        failedExitFlushSequence = snapshot
                        if (err is OriginChangedExternallyException) {
                            // Found only after the engine had written the working copy.
                            if (letEngineSave) rememberWritten(session, undoList)
                            onConflictPreserved(snapshot, err.outcome)
                        }
                        refreshSignature(session)
                    }
            }
            closeResult
                .onSuccess {
                    // Represent closure in persistent UI state so a dropped/missed one-shot event
                    // can never strand the screen in an infinite isClosing spinner.
                    uiState.update {
                        it.copy(
                            loadingPhase = EditorUiState.LoadingPhase.Closed,
                            isClosing = false,
                        )
                    }
                    sideEffects.trySend(EditorSideEffect.FinishDocumentActivity)
                }
                .onFailure(::onCloseFailed)
        }
    }

    /** The document stays open; nothing is lost. */
    private fun onCloseFailed(failure: Throwable) {
        val conflict = failure is OriginChangedExternallyException
        uiState.update {
            it.copy(
                isClosing = false,
                syncStatus = if (conflict) SyncBadgeState.CONFLICT else SyncBadgeState.MODIFIED_LOCAL,
            )
        }
        // A conflict already opened its comparison screen.
        if (!conflict) {
            host.emitError(R.string.editor_error_close_save, failure)
        }
        if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
    }

    /**
     * Hands the session to the coordinator's process-scoped release instead of blocking the main
     * thread with `runBlocking` (ANR risk). Unsaved edits keep the journal recoverable.
     */
    fun releaseSessionOnTeardown() {
        val session = uiState.value.session ?: return
        if (sessionReleased) return
        sessionReleased = true
        workingCopyCoordinator.releaseSessionInBackground(
            session = session,
            checkpointPendingEdits = editTracker.hasUncheckpointedEdits,
            hasUnsavedChanges = editTracker.hasUnsavedOriginChanges,
        )
    }

    private companion object {
        const val SOON_MILLIS = 1_000L

        const val UNREPORTED_EDITS_DELAY_MILLIS = 500L

        const val SHAPE_TEXT_TIMEOUT_MILLIS = 1_000L
    }
}
