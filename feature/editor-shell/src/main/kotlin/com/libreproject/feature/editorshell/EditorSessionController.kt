package com.libreproject.feature.editorshell

import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Opens the document (password prompt and crash recovery included) and feeds the session's engine
 * callbacks into the UI state through [EditorLokEventReducer].
 */
internal class EditorSessionController(
    host: EditorHost,
    private val persistence: EditorPersistence,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    private val securityInspector: DocumentSecurityInspector,
) {
    private val uiState = host.uiState
    private val scope = host.scope
    private val gateway = host.gateway
    private val sideEffects = host.sideEffects

    private var currentUri: DocumentUri? = null
    private var callbackCollectorJob: Job? = null

    /** Opens [uri] unless it is the document already open. */
    fun openDocument(uri: DocumentUri) {
        if (currentUri != uri || uiState.value.session == null) {
            open(uri, password = null)
        }
    }

    fun retryOpen() {
        currentUri?.let { open(it, password = null) }
    }

    fun submitPassword(password: String) {
        currentUri?.let { open(it, password = password) }
    }

    private fun open(uri: DocumentUri, password: String?) {
        currentUri = uri
        callbackCollectorJob?.cancel()
        persistence.resetForNewSession()
        uiState.update { it.copy(loadingPhase = EditorUiState.LoadingPhase.Initializing) }

        scope.launch {
            workingCopyCoordinator.acquireAndOpenSession(uri, password = password)
                .onSuccess { acquired ->
                    persistence.onSessionAcquired(
                        originBaselineModifiedMillis = acquired.originBaselineModifiedMillis,
                        recoveredFromCrash = acquired.recoveredFromCrash,
                    )
                    val session = acquired.session.copy(isModified = acquired.recoveredFromCrash)
                    val security = securityInspector.inspectSecurity(session.workingFilePath)
                    val macros = securityInspector.scanStarBasicMacros(session.workingFilePath)
                    val enrichedSession = session.copy(signatureState = security.signatureState)
                    uiState.update {
                        it.copy(
                            loadingPhase = EditorUiState.LoadingPhase.Ready,
                            session = enrichedSession,
                            recoveredFromCrash = acquired.recoveredFromCrash,
                            securityState = security,
                            detectedMacros = macros,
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
                    subscribeToLokCallbacks(enrichedSession)
                }
                .onFailure { error ->
                    uiState.update {
                        it.copy(
                            loadingPhase = if (error is DocumentPasswordRequiredException) {
                                // The engine asks while loading, before any session exists to carry
                                // a callback; the prompt re-opens with the password (SubmitPassword).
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
        }
    }

    private fun subscribeToLokCallbacks(session: DocumentSession) {
        callbackCollectorJob?.cancel()
        callbackCollectorJob = scope.launch {
            gateway.events
                .filter { it.sessionId == session.sessionId }
                .collect { event ->
                    when {
                        event is LokCallbackEvent.UnoStateChanged && event.command == UnoCommand.MODIFIED_STATUS ->
                            persistence.onEngineModifiedStatus(event.rawStateValue)
                        event is LokCallbackEvent.ErrorOccurred ->
                            sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_engine, event.message))
                        else -> uiState.update { current -> EditorLokEventReducer.reduce(current, event) }
                    }
                }
        }
    }
}
