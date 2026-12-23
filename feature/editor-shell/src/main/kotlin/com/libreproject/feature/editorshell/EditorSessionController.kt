package com.libreproject.feature.editorshell

import com.libreproject.core.common.launchReporting
import com.libreproject.core.data.AcquiredDocumentSession
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Opens the document (password prompt and crash recovery included) and feeds the session's engine
 * callbacks into the UI state through [EditorLokEventReducer].
 *
 * Subscribes to [gateway.events] eagerly before [WorkingCopyCoordinator.acquireAndOpenSession]
 * starts and buffers events until the session is published into [uiState], so early callbacks
 * emitted during load or while the security scan runs (`ContextChanged`, initial formatting/cell
 * state, comments) are never dropped.
 */
internal class EditorSessionController(
    private val host: EditorHost,
    private val persistence: EditorPersistence,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    private val securityInspector: DocumentSecurityInspector,
    private val onCurrentCellReported: () -> Unit,
    private val onSearchFinished: (success: Boolean) -> Unit,
    private val onDocumentOpened: () -> Unit,
) {
    private val uiState = host.uiState
    private val scope = host.scope
    private val gateway = host.gateway
    private val sideEffects = host.sideEffects

    private var currentUri: DocumentUri? = null
    private var callbackCollectorJob: Job? = null
    private var openJob: Job? = null

    private var boundSessionId: SessionId? = null
    private val bufferedOpenEvents = ArrayDeque<LokCallbackEvent>()

    /** Slides repainted since the last thumbnail refresh; flushed after a quiet moment. */
    private val dirtyThumbnailParts = HashSet<Int>()
    private var thumbnailRefreshJob: Job? = null

    /** Opens [uri] unless it is the document already open. */
    fun openDocument(uri: DocumentUri) {
        if (currentUri != uri ||
            uiState.value.session == null ||
            uiState.value.loadingPhase == EditorUiState.LoadingPhase.Closed
        ) {
            open(uri, password = null, readOnly = false)
        }
    }

    /** Unconditionally reopens [uri] (e.g. after resolving a sync conflict or creating an editable copy). */
    fun reloadDocument(uri: DocumentUri) {
        open(uri, password = null, readOnly = false)
    }

    fun retryOpen() {
        currentUri?.let { open(it, password = null, readOnly = false) }
    }

    fun submitPassword(password: String) {
        currentUri?.let { open(it, password = password, readOnly = false) }
    }

    /** Opens a modify-password-protected document in read-only mode without requiring the edit password. */
    fun openReadOnlyWithoutModifyPassword() {
        currentUri?.let { open(it, password = null, readOnly = true) }
    }

    /** Stops any in-flight open and event collection when the user backs out before Ready. */
    fun cancelPendingOpen() {
        if (openJob?.isActive == true) {
            openJob?.cancel()
            stopCallbackCollection()
        }
    }

    private fun open(uri: DocumentUri, password: String?, readOnly: Boolean) {
        if (openJob?.isActive == true) {
            // A second tap on retry/password, or a re-delivered open, must not load the document
            // twice: the first engine session would never be closed.
            if (uri == currentUri) return
            // Another document: cancelling makes the coordinator close whatever it already opened.
            openJob?.cancel()
        }
        currentUri = uri
        stopCallbackCollection()
        // Every caller that switches documents closes the old session first; anything still open here
        // (a stray re-open of another file) would otherwise stay loaded in the engine for good.
        persistence.releaseSessionOnTeardown()
        persistence.resetForNewSession()
        uiState.update { previous -> stateForOpening(previous) }

        // Subscribe before openSession starts so initial ContextChanged and LOK callbacks emitted
        // during load or security inspection are buffered instead of lost on the replay=0 flow.
        startCallbackCollection()

        val opening = scope.launchReporting(
            onFailure = { failure ->
                if (uiState.value.session == null) showOpenFailure(failure) else host.reportEngineError(failure)
            },
        ) {
            workingCopyCoordinator.acquireAndOpenSession(uri, password = password, readOnly = readOnly)
                .onSuccess { acquired ->
                    try {
                        publishOpenedSession(acquired)
                    } catch (interrupted: Throwable) {
                        // Cancelled or failed after the engine opened the document but before the UI owned
                        // the session (e.g. back pressed during the security scan): close it here.
                        if (uiState.value.session?.sessionId != acquired.session.sessionId) {
                            workingCopyCoordinator.releaseSessionInBackground(
                                session = acquired.session,
                                checkpointPendingEdits = false,
                                hasUnsavedChanges = acquired.recoveredFromCrash,
                            )
                        }
                        throw interrupted
                    }
                }
                .onFailure(::showOpenFailure)
        }
        openJob = opening
        host.launchEngine {
            // Only once the open is over: what waits for the document may switch to another one (Save As).
            opening.join()
            if (openJob === opening && uiState.value.session != null) onDocumentOpened()
        }
    }

    private fun showOpenFailure(error: Throwable) {
        stopCallbackCollection()
        uiState.update {
            it.copy(
                loadingPhase = if (error is DocumentPasswordRequiredException) {
                    // The engine asks while loading, before any session exists to carry a callback;
                    // the prompt re-opens with the password (SubmitPassword).
                    EditorUiState.LoadingPhase.PasswordPrompt(
                        isToModify = error.isToModify,
                        wrongPassword = error.wrongPassword,
                    )
                } else {
                    EditorUiState.LoadingPhase.FatalError(reason = error.message)
                },
            )
        }
    }

    private suspend fun publishOpenedSession(acquired: AcquiredDocumentSession) {
        persistence.onSessionAcquired(
            originBaselineModifiedMillis = acquired.originBaselineModifiedMillis,
            recoveredFromCrash = acquired.recoveredFromCrash,
        )
        val session = acquired.session.copy(isModified = acquired.recoveredFromCrash)
        val security = securityInspector.inspectSecurity(session.workingFilePath)
        val enrichedSession = session.copy(signatureState = security.signatureState)
        val formula = gateway.formulaMarkup(session.sessionId).orEmpty()
        uiState.update {
            it.copy(
                loadingPhase = EditorUiState.LoadingPhase.Ready,
                session = enrichedSession,
                recoveredFromCrash = acquired.recoveredFromCrash,
                isOriginWritable = acquired.isOriginWritable,
                engineFailure = gateway.lastInitDiagnostic,
                securityState = security,
                starMathState = StarMathState(markupText = formula, cursorPosition = formula.length),
                syncStatus = if (acquired.recoveredFromCrash) {
                    SyncBadgeState.MODIFIED_LOCAL
                } else {
                    SyncBadgeState.SAVED
                },
            )
        }
        if (acquired.recoveredFromCrash) {
            sideEffects.trySend(EditorSideEffect.ShowRecoveryBanner(enrichedSession.displayName))
        }
        acquired.quarantinedRecoveryCopy?.let { copy ->
            sideEffects.trySend(EditorSideEffect.ShowRecoveryQuarantined(copy))
        }
        bindCallbackCollection(enrichedSession.sessionId)
        persistence.readSheetTabColors(enrichedSession)
    }

    private fun startCallbackCollection() {
        stopCallbackCollection()
        callbackCollectorJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            gateway.events.collect { event ->
                val activeId = boundSessionId
                if (activeId == null) {
                    if (bufferedOpenEvents.size >= MAX_BUFFERED_OPEN_EVENTS) {
                        bufferedOpenEvents.removeFirst()
                    }
                    bufferedOpenEvents.addLast(event)
                } else if (event.sessionId == activeId) {
                    handleLokEvent(event)
                }
            }
        }
    }

    private fun bindCallbackCollection(sessionId: SessionId) {
        boundSessionId = sessionId
        if (bufferedOpenEvents.isEmpty()) return
        val drained = bufferedOpenEvents.toList()
        bufferedOpenEvents.clear()
        for (event in drained) {
            if (event.sessionId == sessionId) {
                handleLokEvent(event)
            }
        }
    }

    private fun stopCallbackCollection() {
        callbackCollectorJob?.cancel()
        callbackCollectorJob = null
        boundSessionId = null
        bufferedOpenEvents.clear()
        thumbnailRefreshJob?.cancel()
        thumbnailRefreshJob = null
        dirtyThumbnailParts.clear()
    }

    /**
     * A slide's tiles were repainted: its sorter thumbnail is stale. Typing repaints many times a
     * second, so the revisions are bumped once the burst settles, not per callback.
     */
    private fun markThumbnailDirty(partIndex: Int) {
        val family = uiState.value.session?.family
        if (family != DocumentFamily.IMPRESS && family != DocumentFamily.DRAW) return
        dirtyThumbnailParts += partIndex
        if (thumbnailRefreshJob?.isActive == true) return
        thumbnailRefreshJob = host.launchEngine {
            delay(THUMBNAIL_REFRESH_DELAY_MS)
            val dirty = dirtyThumbnailParts.toSet()
            dirtyThumbnailParts.clear()
            uiState.update { current -> withBumpedThumbnails(current, dirty) }
        }
    }

    private fun handleLokEvent(event: LokCallbackEvent) {
        if (event is LokCallbackEvent.ClipboardLimited) {
            host.emitError(
                when (event.limit) {
                    LokCallbackEvent.ClipboardLimited.Limit.COPY_TOO_LARGE -> R.string.editor_error_copy_too_large
                    LokCallbackEvent.ClipboardLimited.Limit.NOTHING_TO_PASTE -> R.string.editor_error_nothing_to_paste
                },
            )
            return
        }
        when {
            event is LokCallbackEvent.UnoStateChanged && event.command == UnoCommand.MODIFIED_STATUS ->
                persistence.onEngineModifiedStatus(event.rawStateValue)
            event is LokCallbackEvent.UnoCommandResult && event.commandName == UnoCommand.EXECUTE_SEARCH.command ->
                onSearchFinished(event.success)
            event is LokCallbackEvent.ErrorOccurred ->
                sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_engine, event.message))
            else -> {
                if (event is LokCallbackEvent.InvalidateTiles) markThumbnailDirty(event.partIndex)
                uiState.update { current -> EditorLokEventReducer.reduce(current, event) }
                if (event is LokCallbackEvent.CalcFormulaOrAddressChanged || event is LokCallbackEvent.SelectionChanged) {
                    onCurrentCellReported()
                }
            }
        }
    }

    internal companion object {
        const val MAX_BUFFERED_OPEN_EVENTS = 512
        const val THUMBNAIL_REFRESH_DELAY_MS = 800L

        fun withBumpedThumbnails(state: EditorUiState, dirtyPartIndices: Set<Int>): EditorUiState {
            val parts = state.session?.parts ?: return state
            val all = dirtyPartIndices.any { it < 0 }
            val hashes = parts.filter { all || it.index in dirtyPartIndices }.map { it.hash }
            if (hashes.isEmpty()) return state
            val revisions = state.impressDrawState.thumbnailRevisions.toMutableMap()
            for (hash in hashes) revisions[hash] = (revisions[hash] ?: 0) + 1
            return state.copy(impressDrawState = state.impressDrawState.copy(thumbnailRevisions = revisions))
        }

        /**
         * The state while a document loads: nothing of the previous document (its session, comments,
         * sheets and slides, selection, search, open sheets and dialogs, conflicts) carries over to
         * the next one. Only what belongs to the app or the window survives.
         */
        fun stateForOpening(previous: EditorUiState): EditorUiState = EditorUiState(
            loadingPhase = EditorUiState.LoadingPhase.Initializing,
            customFontFamilies = previous.customFontFamilies,
            // Mirrors the viewport, which outlives the document.
            zoomPercent = previous.zoomPercent,
            openZoomMilli = previous.openZoomMilli,
        )
    }
}
