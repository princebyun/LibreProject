package com.libreproject.feature.editorshell

import com.libreproject.core.common.launchReporting
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.OriginChangedExternallyException
import com.libreproject.core.data.SaveOriginOutcome
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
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
    templateStore: TemplateStore,
    private val commitPendingFormula: suspend () -> Boolean = { true },
) {
    private val uiState = host.uiState
    private val scope = host.scope
    private val sideEffects = host.sideEffects

    private var originBaselineModifiedMillis: Long = 0L
    private var idleCheckpointJob: Job? = null
    private var maxWaitCheckpointJob: Job? = null
    private val persistenceMutex = Mutex()

    private val editTracker = EditSequenceTracker()

    /** Exports, templates and shared files: written by the same lock as everything else here. */
    val copies = EditorCopies(host, workingCopyCoordinator, templateStore, commitPendingFormula, { checkpointEdits(it) }) { block ->
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = false, block = block)
    }

    /** `true` once the native session was closed (Back) or handed to background release (onCleared). */
    private var sessionReleased: Boolean = false

    /** How long editing has to pause before a checkpoint. */
    var autoSaveDelayMillis: Long = EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS

    /** How long the last working-copy checkpoint took, so slow documents widen their max wait. */
    private var lastCheckpointDurationMillis: Long = 0L

    /** Edit snapshot at which a Back-flush failed; a second Back without newer edits leaves, keeping recovery data. */
    private var failedExitFlushSequence: Long? = null

    /** The edits the last conflict copy holds, `null` when there is none. */
    private var conflictCopySnapshot: Long? = null

    /** Whether the user was told that editing this signed document costs it its signature. */
    private var signatureLossNoticed: Boolean = false

    /** Whether the user was reminded once that CSV/TSV only saves plain cell values of one sheet. */
    private var csvLossySaveNoticed: Boolean = false

    /** The engine's undo list when it last wrote the working copy; see [recordUnreportedEdits]. */
    private var savedUndoList: String? = null

    /** The engine wrote the working copy, but could not tell its undo list. */
    private var isUndoListUnknown = false

    private var unreportedEditsJob: Job? = null

    private var tabColorJob: Job? = null

    private var isCheckpointSoon = false

    /** See [refreshFromWorkingCopy]. */
    private var isShownFileStateStale = false
    private var sheetNamesWhenRead: List<String> = emptyList()

    /** Forgets the previous document's write state before a (re)open. */
    fun resetForNewSession() {
        signatureLossNoticed = false
        csvLossySaveNoticed = false
        lastCheckpointDurationMillis = 0L
        copies.forgetChoices()
        savedUndoList = null
        isUndoListUnknown = false
        unreportedEditsJob?.cancel()
        tabColorJob?.cancel()
        isShownFileStateStale = false
        sheetNamesWhenRead = emptyList()
        idleCheckpointJob?.cancel()
        maxWaitCheckpointJob?.cancel()
        editTracker.reset(workingCopyAheadOfOrigin = false)
        sessionReleased = false
        failedExitFlushSequence = null
        conflictCopySnapshot = null
        uiState.update { it.copy(isClosing = false, isSigning = false) }
    }

    /**
     * Locks the open document against accidental changes, or gives it back for editing. What was edited
     * before goes to the working copy first: a read-only session takes no checkpoints.
     */
    fun setViewMode(enabled: Boolean) {
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = enabled) { session ->
            if (enabled == session.isReadOnly || (!enabled && !uiState.value.isViewMode)) return@runExclusiveWrite
            if (enabled) {
                endShapeTextEdit(session)
                checkpointEdits(session).onFailure { err ->
                    host.emitError(R.string.editor_error_autosave, err)
                    return@runExclusiveWrite
                }
            }
            switchViewMode(session, enabled)
        }
    }

    private suspend fun switchViewMode(session: DocumentSession, enabled: Boolean) {
        val isLocked = host.gateway.setReadOnly(session.sessionId, enabled).getOrElse { err ->
            host.reportEngineError(err)
            return
        }
        if (isLocked != enabled) {
            host.emitError(R.string.editor_error_view_mode)
            return
        }
        uiState.update { it.copy(session = it.session?.copy(isReadOnly = enabled), isViewMode = enabled) }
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
        maxWaitCheckpointJob?.cancel()
    }

    /** Records an edit event arriving while `isClosing` is true so Save As re-exports if needed. */
    fun recordEditDuringClose() {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        editTracker.recordEdit()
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
        val inFile = workingCopyCoordinator.inspectSessionSecurity(session)
        uiState.update {
            it.copy(
                session = it.session?.copy(signatureState = inFile.signatureState),
                // Not whether it has a password: one that did not reach the origin does not count.
                securityState = it.securityState.copy(
                    signatureState = inFile.signatureState,
                    signatures = inFile.signatures,
                    hasUnencryptedEntries = inFile.hasUnencryptedEntries,
                ),
            )
        }
    }

    /** Shows the sheet tab colors of the working copy of [session], where the engine has written them. */
    fun readSheetTabColors(session: DocumentSession) {
        if (session.family != DocumentFamily.CALC) return
        tabColorJob?.cancel()
        sheetNamesWhenRead = uiState.value.session?.parts.orEmpty().map { it.name }
        tabColorJob = host.launchEngine {
            val colors = workingCopyCoordinator.readSheetTabColors(session) ?: return@launchEngine
            uiState.update { current ->
                if (current.session?.sessionId != session.sessionId) return@update current
                current.copy(calcState = current.calcState.copy(sheetTabColors = colors))
            }
        }
    }

    /** A change that only shows once the working copy was written: checkpoint without the long wait. */
    fun checkpointSoon() {
        isShownFileStateStale = true
        scheduleIdleCheckpoint(SOON_MILLIS)
    }

    /** Undo and redo also change what the engine does not report: sheet tab colors and layers. */
    fun onUndoOrRedo() {
        isShownFileStateStale = true
    }

    /**
     * After the engine wrote the working copy: reads what only the file tells, when it may have changed.
     * Reading it with every autosave would unpack the whole document each time.
     */
    private fun refreshFromWorkingCopy(session: DocumentSession) {
        val sheetNames = uiState.value.session?.parts.orEmpty().map { it.name }
        if (!isShownFileStateStale && sheetNames == sheetNamesWhenRead) return
        when (session.family) {
            DocumentFamily.CALC -> readSheetTabColors(session)
            DocumentFamily.DRAW -> if (isShownFileStateStale) readDrawLayers(session)
            else -> Unit
        }
        isShownFileStateStale = false
    }

    /** Shows the layers the working copy of [session] has; without them the standard ones stay. */
    fun readDrawLayers(session: DocumentSession) {
        if (session.family != DocumentFamily.DRAW) return
        host.launchEngine {
            val layers = workingCopyCoordinator.readDrawLayers(session) ?: return@launchEngine
            uiState.update { current ->
                if (current.session?.sessionId != session.sessionId) return@update current
                current.copy(impressDrawState = current.impressDrawState.withLayers(layers))
            }
        }
    }

    /** The app left the foreground: checkpoint now instead of waiting for the idle delay. */
    fun checkpointNow() {
        cancelIdleCheckpoint()
        launchCheckpoint()
    }

    private fun launchCheckpoint(isTimed: Boolean = false) {
        scope.launchReporting(onFailure = { host.emitError(R.string.editor_error_autosave, it) }) {
            checkpointIfNeeded(isTimed)
        }
    }

    /**
     * Debounced checkpoint paired with an unresettable max-wait cap so continuous typing without a
     * pause still checkpoints periodically (widened proportionally if a document is slow to save).
     */
    private fun scheduleIdleCheckpoint(delayMillis: Long = autoSaveDelayMillis) {
        val isSoon = delayMillis <= SOON_MILLIS
        // The engine's report of the very change that is to be written soon must not put it off.
        if (!isSoon && isCheckpointSoon && idleCheckpointJob?.isActive == true) return
        isCheckpointSoon = isSoon
        idleCheckpointJob?.cancel()
        idleCheckpointJob = scope.launch {
            delay(delayMillis)
            launchCheckpoint(isTimed = true)
        }
        if (!isSoon && maxWaitCheckpointJob?.isActive != true) {
            val maxWait = maxOf(
                MAX_AUTO_SAVE_WAIT_MILLIS,
                autoSaveDelayMillis * 2L,
                lastCheckpointDurationMillis * 4L,
            )
            maxWaitCheckpointJob = scope.launch {
                delay(maxWait)
                launchCheckpoint(isTimed = true)
            }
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

    /**
     * Writes edits made since the last checkpoint to the working copy; a failure is shown to the user.
     * One the clock started ([isTimed]) leaves a formula alone that is still being written.
     */
    suspend fun checkpointIfNeeded(isTimed: Boolean = false) {
        persistenceMutex.withLock {
            val session = uiState.value.session ?: return
            if (sessionReleased) return
            checkpointEdits(session, keepsFormulaDraft = isTimed).onFailure { err ->
                host.emitError(R.string.editor_error_autosave, err)
            }
        }
    }

    /** Shows modified state while a Calc formula-bar edit is unsaved, or restores tracked state on cancel. */
    fun onFormulaDraftChanged(hasUnsavedDraft: Boolean) {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        if (hasUnsavedDraft) {
            uiState.update { current ->
                current.copy(
                    session = current.session?.copy(isModified = true),
                    syncStatus = SyncBadgeState.MODIFIED_LOCAL,
                )
            }
            scheduleIdleCheckpoint()
        } else {
            publishPersistenceState()
        }
    }

    private fun noticeCsvLossySaveIfNeeded(session: DocumentSession) {
        if (!session.isDelimitedText || csvLossySaveNoticed) return
        csvLossySaveNoticed = true
        sideEffects.trySend(EditorSideEffect.ShowCsvLossySaveNotice)
    }

    /** Requires [persistenceMutex]. */
    private suspend fun checkpointEdits(session: DocumentSession, keepsFormulaDraft: Boolean = false): Result<Unit> {
        val calc = uiState.value.calcState
        // Half a formula in the cell is an error there, and the engine would complete it under the user's hands.
        val isWritingFormula = calc.isFormulaEditing && calc.formulaInputText.trimStart().startsWith("=")
        if (!session.isReadOnly && !(keepsFormulaDraft && isWritingFormula) && !commitPendingFormula()) {
            return Result.failure(IllegalStateException("Pending formula edit could not be committed"))
        }
        recordUnreportedEdits(session)
        if (session.isReadOnly || !editTracker.hasUncheckpointedEdits) return Result.success(Unit)
        val snapshot = editTracker.snapshot()
        val startedAt = System.nanoTime()
        return writeByEngine(session) { workingCopyCoordinator.checkpointWorkingCopy(session) }.onSuccess {
            lastCheckpointDurationMillis = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
            editTracker.markCheckpointed(snapshot)
            if (!editTracker.hasUncheckpointedEdits) maxWaitCheckpointJob?.cancel()
            refreshSignature(session)
            refreshFromWorkingCopy(session)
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
        if (!editTracker.hasUncheckpointedEdits) maxWaitCheckpointJob?.cancel()
        originBaselineModifiedMillis = originModifiedMillis
        uiState.update { it.copy(activeConflict = null, latestConflict = null) }
    }

    fun saveToOrigin() {
        runExclusiveWrite { activeSession ->
            if (!commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(activeSession)
            // Edits arriving after this point are not acknowledged by this save.
            val snapshot = editTracker.snapshot()
            val saved = if (keepsSignature) {
                workingCopyCoordinator.writeWorkingCopyToOrigin(activeSession, originBaselineModifiedMillis)
            } else {
                writeByEngine(activeSession) {
                    workingCopyCoordinator.saveToOriginWithConflictCheck(activeSession, originBaselineModifiedMillis)
                }.onSuccess { refreshFromWorkingCopy(activeSession) }
            }
            saved
                .onSuccess { outcome ->
                    refreshSignature(activeSession)
                    when (outcome) {
                        is SaveOriginOutcome.Saved -> {
                            acknowledgeOriginSave(snapshot, outcome.originModifiedMillis)
                            publishPersistenceState()
                            sideEffects.trySend(EditorSideEffect.ShowSavedToast)
                            noticeCsvLossySaveIfNeeded(activeSession)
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
     * Renames the active document's origin file in place (in-app or external SAF with rename
     * support) without closing the editing session, preserving unsaved edits and migrating
     * recents, versions, WebDAV links, and window claims (G10).
     */
    fun renameDocument(newBaseName: String, onRenamed: (DocumentUri) -> Unit) {
        runExclusiveWrite(cancelCheckpoint = false, requireWritable = false) { activeSession ->
            if (!uiState.value.isOriginRenameable) {
                host.emitError(
                    R.string.editor_error_rename,
                    com.libreproject.core.data.DocumentRenameUnsupportedException(activeSession.originUri.raw),
                )
                return@runExclusiveWrite
            }
            workingCopyCoordinator.renameOpenSessionOrigin(activeSession, newBaseName)
                .onSuccess { renamed ->
                    onRenamed(renamed.originUri)
                    uiState.update { current ->
                        current.copy(
                            session = current.session?.copy(
                                originUri = renamed.originUri,
                                displayName = renamed.displayName,
                            ),
                        )
                    }
                    sideEffects.trySend(EditorSideEffect.ShowRenamedToast(renamed.displayName))
                }
                .onFailure { err ->
                    host.emitError(R.string.editor_error_rename, err)
                }
        }
    }

    /**
     * Resolves an active sync conflict by keeping the user's local edits and overwriting the origin
     * (the conflict copy preserved earlier remains untouched in `conflicts/` as an extra safety net).
     */
    fun resolveConflictKeepMine() {
        runExclusiveWrite { activeSession ->
            if (!commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(activeConflict = null, syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(activeSession)
            val snapshot = editTracker.snapshot()
            val saved = if (keepsSignature) {
                workingCopyCoordinator.overwriteOriginWithWorkingCopy(activeSession)
            } else {
                writeByEngine(activeSession) { workingCopyCoordinator.saveToOrigin(activeSession) }
                    .onSuccess { refreshFromWorkingCopy(activeSession) }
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
            // Edits typed while the conflict save ran are not in the earlier conflict copy: keep them before closing.
            if (!activeSession.isReadOnly) {
                commitPendingFormula()
                recordUnreportedEdits(activeSession)
                // Not "uncheckpointed" ones: the autosave may have run since, into the working copy that goes now.
                if (editTracker.snapshot() != conflictCopySnapshot) {
                    workingCopyCoordinator.preserveAdditionalConflictEdits(activeSession).onFailure { err ->
                        uiState.update { it.copy(syncStatus = SyncBadgeState.CONFLICT) }
                        host.emitError(R.string.editor_error_save, err)
                        return@runExclusiveWrite
                    }
                }
            }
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
            if (!commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(active)
            val snapshot = editTracker.snapshot()
            writeByEngine(active) {
                workingCopyCoordinator.applyPasswordProtectionAndSave(active, password, originBaselineModifiedMillis)
            }
                .onSuccess { outcome ->
                    // Either way the working copy is now sealed with the password.
                    val refreshedSecurity = workingCopyCoordinator.inspectSessionSecurity(active)
                    uiState.update { current ->
                        current.copy(
                            session = current.session?.copy(signatureState = refreshedSecurity.signatureState),
                            securityState = refreshedSecurity,
                        )
                    }
                    refreshFromWorkingCopy(active)
                    when (outcome) {
                        is SaveOriginOutcome.Saved -> {
                            acknowledgeOriginSave(snapshot, outcome.originModifiedMillis)
                            publishPersistenceState()
                            val hasKept = workingCopyCoordinator.hasExistingKeptCopies(active.displayName)
                            sideEffects.trySend(
                                if (hasKept) {
                                    EditorSideEffect.ShowEncryptedWithExistingCopiesNotice
                                } else {
                                    EditorSideEffect.ShowEncryptedToast
                                },
                            )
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

    /** Removes password protection from the open ODF document and saves plaintext to the origin (G16). */
    fun removePasswordAndSave() {
        runExclusiveWrite { active ->
            if (!commitPendingFormula()) return@runExclusiveWrite
            uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
            recordUnreportedEdits(active)
            val snapshot = editTracker.snapshot()
            writeByEngine(active) {
                workingCopyCoordinator.removePasswordProtectionAndSave(active, originBaselineModifiedMillis)
            }
                .onSuccess { outcome ->
                    val refreshedSecurity = workingCopyCoordinator.inspectSessionSecurity(active)
                    uiState.update { current ->
                        current.copy(
                            session = current.session?.copy(signatureState = refreshedSecurity.signatureState),
                            securityState = refreshedSecurity,
                        )
                    }
                    refreshFromWorkingCopy(active)
                    when (outcome) {
                        is SaveOriginOutcome.Saved -> {
                            acknowledgeOriginSave(snapshot, outcome.originModifiedMillis)
                            publishPersistenceState()
                            sideEffects.trySend(EditorSideEffect.ShowPasswordRemovedToast)
                        }
                        is SaveOriginOutcome.ConflictPreserved -> onConflictPreserved(snapshot, outcome)
                    }
                }
                .onFailure { err ->
                    publishPersistenceState()
                    host.emitError(R.string.editor_error_remove_password, err)
                }
        }
    }

    /**
     * Records a local hash-only integrity record (without a cryptographic certificate) over
     * decrypted plaintext payload entries and saves it to the origin (#21, #22).
     */
    fun signWithX509(signerCommonName: String) {
        signDocumentInternal { plainFile, includeManifest ->
            securityInspector.signDocumentArchive(
                workingFilePath = plainFile.absolutePath,
                signerCommonName = signerCommonName,
                includeManifest = includeManifest,
            ).getOrThrow()
        }
    }

    /** Signs the document with a real X.509 certificate & private key from a `.p12`/`.pfx` file (G24). */
    fun signWithPkcs12(certificateUri: DocumentUri, password: String) {
        signDocumentInternal { plainFile, includeManifest ->
            val p12Bytes = workingCopyCoordinator.readAuxiliaryBytes(certificateUri).getOrThrow()
            securityInspector.signDocumentWithPkcs12(
                workingFilePath = plainFile.absolutePath,
                p12Bytes = p12Bytes,
                p12Password = password,
                includeManifest = includeManifest,
            ).getOrThrow()
        }
    }

    /** Signs the document with a real X.509 certificate & private key from Android `KeyChain` (G24). */
    fun signWithKeyChain(
        privateKey: java.security.PrivateKey,
        certificateChain: List<java.security.cert.X509Certificate>,
    ) {
        signDocumentInternal { plainFile, includeManifest ->
            securityInspector.signDocumentWithKey(
                workingFilePath = plainFile.absolutePath,
                privateKey = privateKey,
                certificateChain = certificateChain,
                includeManifest = includeManifest,
            ).getOrThrow()
        }
    }

    /**
     * Signs the saved document over plaintext payload entries (keeping encrypted documents sealed
     * on disk so signatures remain valid across reopens, #22) and writes the package to the origin.
     */
    private fun signDocumentInternal(
        signPlainFile: suspend (plainFile: java.io.File, includeManifest: Boolean) -> com.libreproject.core.model.DocumentSecurityState,
    ) {
        if (uiState.value.isSigning) return
        uiState.update { it.copy(isSigning = true) }
        runExclusiveWrite { active ->
            try {
                if (!commitPendingFormula()) return@runExclusiveWrite
                endShapeTextEdit(active)
                recordUnreportedEdits(active)
                val signedSnapshot = editTracker.recordEdit()
                val signedResult = writeByEngine(active) {
                    workingCopyCoordinator.signWorkingCopy(active, signPlainFile)
                }
                signedResult.onSuccess { updatedSecurity ->
                    editTracker.markCheckpointed(signedSnapshot)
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
            } finally {
                uiState.update { it.copy(isSigning = false) }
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
        conflictCopySnapshot = snapshot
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
        if (!format.isEditableDocument || !format.preservesFullDocument) {
            copies.export(format, targetUri)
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
            if (!activeSession.isReadOnly && !commitPendingFormula()) return@runExclusiveWrite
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
                val opened = uiState.value.session
                if (opened == null || sessionReleased) return@withLock Result.success(Unit)
                // View mode only locked the screen: what was edited before belongs in the origin.
                if (uiState.value.isViewMode && editTracker.hasUnsavedOriginChanges) switchViewMode(opened, enabled = false)
                val session = uiState.value.session ?: opened
                if (!session.isReadOnly && !commitPendingFormula()) {
                    return@withLock Result.failure(IllegalStateException("Pending formula edit could not be committed"))
                }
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
                    // The window need not stay for a slow cloud storage.
                    mayWriteLater = true,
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
        const val MAX_AUTO_SAVE_WAIT_MILLIS = 60_000L

        const val UNREPORTED_EDITS_DELAY_MILLIS = 500L

        const val SHAPE_TEXT_TIMEOUT_MILLIS = 1_000L
    }
}
