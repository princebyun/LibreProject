package com.libreproject.feature.editorshell

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
data class EditorUiState(
    val loadingPhase: LoadingPhase = LoadingPhase.Initializing,
    val session: DocumentSession? = null,
    val activeContext: EditingContext = EditingContext.DEFAULT,
    val formattingState: FormattingToolbarState = FormattingToolbarState(),
    val zoomPercent: Int = 100,
    val activeInspectorSheet: InspectorDeckType? = null,
    val activeModalJsDialog: JsDialogPayload? = null,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val isInPlaceOleActive: Boolean = false,
    val syncStatus: SyncBadgeState = SyncBadgeState.SAVED,
    val searchBarState: SearchBarState? = null,
    val recoveredFromCrash: Boolean = false,
) {
    sealed interface LoadingPhase {
        data object Initializing : LoadingPhase
        data class PasswordPrompt(val isToModify: Boolean, val errorMessage: String? = null) : LoadingPhase
        data object Ready : LoadingPhase
        data class FatalError(val reason: String) : LoadingPhase
    }
}

sealed interface EditorIntent {
    data class OpenDocument(val uri: DocumentUri) : EditorIntent
    data class SubmitPassword(val password: String) : EditorIntent
    data class ExecuteUno(val command: UnoCommand, val args: Map<String, UnoArgValue> = emptyMap()) : EditorIntent
    data class SelectPart(val partIndex: Int) : EditorIntent
    data class UpdateZoomMilli(val zoomMilli: Int) : EditorIntent
    data class SendDocumentTap(val xTwip: Twip, val yTwip: Twip) : EditorIntent
    data class ToggleInspectorDeck(val deck: InspectorDeckType?) : EditorIntent
    data class DispatchJsDialogEvent(
        val dialogId: String,
        val widgetId: String,
        val action: String,
        val data: String? = null,
    ) : EditorIntent
    data class DismissJsDialog(val dialogId: String) : EditorIntent
    data object RequestNavigateBack : EditorIntent
    data object RetryOpen : EditorIntent
}

sealed interface EditorSideEffect {
    data class ShowRecoveryBanner(val message: String) : EditorSideEffect
    data class ShowError(val message: String) : EditorSideEffect
    data object FinishDocumentActivity : EditorSideEffect
}

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    val lokEngineGateway: LokEngineGateway,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _sideEffects = Channel<EditorSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<EditorSideEffect> = _sideEffects.receiveAsFlow()

    private var currentUri: DocumentUri? = null
    private var callbackCollectorJob: Job? = null

    fun onIntent(intent: EditorIntent) {
        when (intent) {
            is EditorIntent.OpenDocument -> {
                if (currentUri != intent.uri || _uiState.value.session == null) {
                    openUri(intent.uri, password = null)
                }
            }
            EditorIntent.RetryOpen -> {
                currentUri?.let { openUri(it, password = null) }
            }
            is EditorIntent.SubmitPassword -> {
                currentUri?.let { openUri(it, password = intent.password) }
            }
            is EditorIntent.ExecuteUno -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = intent.command,
                        args = intent.args,
                    )
                }
            }
            is EditorIntent.SelectPart -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                }
            }
            is EditorIntent.UpdateZoomMilli -> {
                _uiState.update { it.copy(zoomPercent = (intent.zoomMilli / 10).coerceIn(25, 400)) }
            }
            is EditorIntent.SendDocumentTap -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.DOWN,
                        xTwip = intent.xTwip,
                        yTwip = intent.yTwip,
                    )
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.UP,
                        xTwip = intent.xTwip,
                        yTwip = intent.yTwip,
                    )
                }
            }
            is EditorIntent.ToggleInspectorDeck -> {
                _uiState.update { current ->
                    val next = if (current.activeInspectorSheet == intent.deck) null else intent.deck
                    current.copy(activeInspectorSheet = next)
                }
            }
            is EditorIntent.DispatchJsDialogEvent -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.sendJsDialogAction(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        dialogId = intent.dialogId,
                        widgetId = intent.widgetId,
                        action = intent.action,
                        data = intent.data,
                    )
                }
            }
            is EditorIntent.DismissJsDialog -> {
                val session = _uiState.value.session
                if (session != null) {
                    viewModelScope.launch {
                        lokEngineGateway.sendJsDialogAction(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            dialogId = intent.dialogId,
                            widgetId = "cancel",
                            action = "close",
                        )
                    }
                }
                _uiState.update { it.copy(activeModalJsDialog = null) }
            }
            EditorIntent.RequestNavigateBack -> handleBackPriorityChain()
        }
    }

    /**
     * ARCHITECTURE.md Section 6.3 deterministic BackHandler priority chain:
     * 1. Modal JSDialog -> 2. Inspector Sheet -> 3. Search Bar -> 4. In-place OLE -> 5. Close Session.
     */
    private fun handleBackPriorityChain() {
        val state = _uiState.value
        when {
            state.activeModalJsDialog != null -> {
                onIntent(EditorIntent.DismissJsDialog(state.activeModalJsDialog.dialogId))
            }
            state.activeInspectorSheet != null -> {
                _uiState.update { it.copy(activeInspectorSheet = null) }
            }
            state.searchBarState != null -> {
                _uiState.update { it.copy(searchBarState = null) }
            }
            state.isInPlaceOleActive -> {
                state.session?.let { session ->
                    viewModelScope.launch {
                        lokEngineGateway.postKeyEvent(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            type = LokEngineGateway.KeyAction.PRESS,
                            charCode = 0,
                            keyCode = 1281, // KEY_ESCAPE in LibreOffice VCL keycodes
                        )
                    }
                }
                _uiState.update { it.copy(isInPlaceOleActive = false) }
            }
            else -> {
                viewModelScope.launch {
                    state.session?.let { session ->
                        workingCopyCoordinator.flushAndCloseSession(session, flushToOrigin = session.isModified)
                    }
                    _sideEffects.trySend(EditorSideEffect.FinishDocumentActivity)
                }
            }
        }
    }

    private fun openUri(uri: DocumentUri, password: String?) {
        currentUri = uri
        callbackCollectorJob?.cancel()
        _uiState.update { it.copy(loadingPhase = EditorUiState.LoadingPhase.Initializing) }

        viewModelScope.launch {
            workingCopyCoordinator.acquireAndOpenSession(uri, password = password)
                .onSuccess { acquired ->
                    val session = acquired.session
                    _uiState.update {
                        it.copy(
                            loadingPhase = EditorUiState.LoadingPhase.Ready,
                            session = session,
                            recoveredFromCrash = acquired.recoveredFromCrash,
                            syncStatus = if (acquired.recoveredFromCrash) {
                                SyncBadgeState.MODIFIED_LOCAL
                            } else {
                                SyncBadgeState.SAVED
                            },
                        )
                    }
                    if (acquired.recoveredFromCrash) {
                        _sideEffects.trySend(EditorSideEffect.ShowRecoveryBanner(session.displayName))
                    }
                    subscribeToLokCallbacks(session)
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            loadingPhase = EditorUiState.LoadingPhase.FatalError(
                                reason = error.message ?: "Unknown document error",
                            ),
                        )
                    }
                }
        }
    }

    private fun subscribeToLokCallbacks(session: DocumentSession) {
        callbackCollectorJob?.cancel()
        callbackCollectorJob = viewModelScope.launch {
            lokEngineGateway.events
                .filter { it.sessionId == session.sessionId }
                .collect { event ->
                    when (event) {
                        is LokCallbackEvent.ContextChanged -> {
                            val oleActive = event.context == EditingContext.EMBEDDED_CHART ||
                                event.context == EditingContext.EMBEDDED_MATH
                            _uiState.update {
                                it.copy(activeContext = event.context, isInPlaceOleActive = oleActive)
                            }
                        }
                        is LokCallbackEvent.DocumentSizeOrPartsChanged -> {
                            _uiState.update { current ->
                                current.copy(
                                    session = current.session?.copy(
                                        documentSizeTwips = event.sizeTwips,
                                        currentPartIndex = event.currentPart,
                                        parts = event.parts,
                                        pageOrPartCount = event.parts.size,
                                    ),
                                )
                            }
                        }
                        is LokCallbackEvent.UnoStateChanged -> {
                            applyUnoStateChange(event.command, event.rawStateValue)
                        }
                        is LokCallbackEvent.JsDialogUpdated -> {
                            val payload = event.payload
                            _uiState.update { current ->
                                when {
                                    payload.actionType == JsDialogActionType.CLOSE -> current.copy(
                                        activeModalJsDialog = current.activeModalJsDialog?.takeUnless { it.dialogId == payload.dialogId },
                                        activeSidebarJsDialog = current.activeSidebarJsDialog?.takeUnless { it.dialogId == payload.dialogId },
                                    )
                                    payload.kind == JsDialogKind.SIDEBAR_DECK -> current.copy(activeSidebarJsDialog = payload)
                                    else -> current.copy(activeModalJsDialog = payload)
                                }
                            }
                        }
                        is LokCallbackEvent.PasswordRequired -> {
                            _uiState.update {
                                it.copy(loadingPhase = EditorUiState.LoadingPhase.PasswordPrompt(event.isToModify))
                            }
                        }
                        is LokCallbackEvent.ErrorOccurred -> {
                            _sideEffects.trySend(EditorSideEffect.ShowError(event.message))
                        }
                        else -> Unit
                    }
                }
        }
    }

    private fun applyUnoStateChange(command: UnoCommand, rawState: String) {
        val boolVal = rawState.equals("true", ignoreCase = true)
        _uiState.update { current ->
            val fmt = current.formattingState
            val nextFmt = when (command) {
                UnoCommand.BOLD -> fmt.copy(isBold = boolVal)
                UnoCommand.ITALIC -> fmt.copy(isItalic = boolVal)
                UnoCommand.UNDERLINE -> fmt.copy(isUnderline = boolVal)
                UnoCommand.UNDO -> fmt.copy(canUndo = !rawState.equals("disabled", ignoreCase = true))
                UnoCommand.REDO -> fmt.copy(canRedo = !rawState.equals("disabled", ignoreCase = true))
                else -> fmt
            }
            current.copy(formattingState = nextFmt)
        }
    }

    override fun onCleared() {
        val session = _uiState.value.session
        if (session != null) {
            kotlinx.coroutines.runBlocking {
                workingCopyCoordinator.flushAndCloseSession(session, flushToOrigin = false)
            }
        }
        super.onCleared()
    }
}
