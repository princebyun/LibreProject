package com.libreproject.feature.editorshell

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.canvas.LokVclKeyCodes
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.common.JsDialogTreeMerger
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.writer.LokSearchCommand
import com.libreproject.feature.suite.writer.buildExecuteSearchUnoArgs
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@Immutable
data class EditorUiState(
    val loadingPhase: LoadingPhase = LoadingPhase.Initializing,
    val session: DocumentSession? = null,
    val activeContext: EditingContext = EditingContext.DEFAULT,
    val selectionOverlay: SelectionOverlayState = SelectionOverlayState(),
    val formattingState: FormattingToolbarState = FormattingToolbarState(),
    val comments: List<DocumentComment> = emptyList(),
    val selectedCommentId: String? = null,
    val trackChangesState: TrackChangesState = TrackChangesState(),
    val zoomPercent: Int = 100,
    val activeInspectorSheet: InspectorDeckType? = null,
    val activeModalJsDialog: JsDialogPayload? = null,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val isInPlaceOleActive: Boolean = false,
    val syncStatus: SyncBadgeState = SyncBadgeState.SAVED,
    val isExporting: Boolean = false,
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
    data class SendDocumentLongPress(val xTwip: Twip, val yTwip: Twip) : EditorIntent
    data class DragSelectionHandle(
        val handle: SelectionHandleKind,
        val action: LokEngineGateway.TouchAction,
        val xTwip: Twip,
        val yTwip: Twip,
    ) : EditorIntent
    data object MarkDocumentModified : EditorIntent
    data object SaveToOrigin : EditorIntent
    data class ExportDocument(val format: ExportFormat, val targetUri: DocumentUri) : EditorIntent
    data object OnAppBackgrounded : EditorIntent
    data class ToggleInspectorDeck(val deck: InspectorDeckType?) : EditorIntent
    data class SelectInspectorDeck(val deck: InspectorDeckType) : EditorIntent
    data object ToggleSearchBar : EditorIntent
    data class UpdateSearchQuery(val query: String) : EditorIntent
    data class UpdateReplaceQuery(val replaceQuery: String) : EditorIntent
    data object ToggleReplaceExpanded : EditorIntent
    data object ToggleSearchMatchCase : EditorIntent
    data object ToggleSearchRegex : EditorIntent
    data class ExecuteSearch(val backward: Boolean = false) : EditorIntent
    data class ExecuteReplace(val replaceAll: Boolean = false) : EditorIntent
    data class SelectComment(val commentId: String) : EditorIntent
    data class AddComment(val text: String) : EditorIntent
    data class ReplyToComment(val parentId: String, val text: String) : EditorIntent
    data class ResolveComment(val commentId: String) : EditorIntent
    data class DeleteComment(val commentId: String) : EditorIntent
    data class CompareWithDocument(val compareUri: DocumentUri) : EditorIntent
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
    data object ShowSavedToast : EditorSideEffect
    data class ShowExportedToast(val format: ExportFormat) : EditorSideEffect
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
    private var idleCheckpointJob: Job? = null
    private val persistenceMutex = Mutex()

    @Volatile
    private var hasUncheckpointedEdits: Boolean = false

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
                if (intent.command == UnoCommand.SAVE) {
                    saveCurrentSessionToOrigin()
                    return
                }
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = intent.command,
                        args = intent.args,
                    )
                }
                if (!session.isReadOnly && isMutatingUnoCommand(intent.command)) {
                    markModifiedAndScheduleCheckpoint()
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
            is EditorIntent.SendDocumentLongPress -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.DOWN,
                        xTwip = intent.xTwip,
                        yTwip = intent.yTwip,
                        clickCount = 2,
                    )
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.UP,
                        xTwip = intent.xTwip,
                        yTwip = intent.yTwip,
                        clickCount = 2,
                    )
                }
            }
            is EditorIntent.DragSelectionHandle -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = intent.action,
                        xTwip = intent.xTwip,
                        yTwip = intent.yTwip,
                        clickCount = 1,
                        modifiers = LokVclKeyCodes.MOD_SHIFT,
                    )
                }
            }
            EditorIntent.MarkDocumentModified -> {
                markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.SaveToOrigin -> {
                saveCurrentSessionToOrigin()
            }
            is EditorIntent.ExportDocument -> {
                exportCurrentSession(intent.format, intent.targetUri)
            }
            EditorIntent.OnAppBackgrounded -> {
                idleCheckpointJob?.cancel()
                viewModelScope.launch {
                    performCheckpointIfNeeded()
                }
            }
            is EditorIntent.ToggleInspectorDeck -> {
                _uiState.update { current ->
                    val next = if (current.activeInspectorSheet == intent.deck) null else intent.deck
                    current.copy(activeInspectorSheet = next)
                }
            }
            is EditorIntent.SelectInspectorDeck -> {
                _uiState.update { it.copy(activeInspectorSheet = intent.deck) }
            }
            EditorIntent.ToggleSearchBar -> {
                _uiState.update { current ->
                    val next = if (current.searchBarState == null) SearchBarState() else null
                    val nextOverlay = if (next == null) {
                        current.selectionOverlay.copy(searchHighlightRects = emptyList())
                    } else {
                        current.selectionOverlay
                    }
                    current.copy(searchBarState = next, selectionOverlay = nextOverlay)
                }
            }
            is EditorIntent.UpdateSearchQuery -> {
                _uiState.update { current ->
                    val sb = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = sb.copy(query = intent.query, notFound = false))
                }
            }
            is EditorIntent.UpdateReplaceQuery -> {
                _uiState.update { current ->
                    val sb = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = sb.copy(replaceQuery = intent.replaceQuery))
                }
            }
            EditorIntent.ToggleReplaceExpanded -> {
                _uiState.update { current ->
                    val sb = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = sb.copy(isReplaceExpanded = !sb.isReplaceExpanded))
                }
            }
            EditorIntent.ToggleSearchMatchCase -> {
                _uiState.update { current ->
                    val sb = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = sb.copy(matchCase = !sb.matchCase, notFound = false))
                }
            }
            EditorIntent.ToggleSearchRegex -> {
                _uiState.update { current ->
                    val sb = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = sb.copy(useRegex = !sb.useRegex, notFound = false))
                }
            }
            is EditorIntent.ExecuteSearch -> {
                val session = _uiState.value.session ?: return
                val sb = _uiState.value.searchBarState ?: return
                if (sb.query.isEmpty()) return
                val args = buildExecuteSearchUnoArgs(
                    query = sb.query,
                    replaceQuery = sb.replaceQuery,
                    command = LokSearchCommand.FIND,
                    backward = intent.backward,
                    matchCase = sb.matchCase,
                    useRegex = sb.useRegex,
                )
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.EXECUTE_SEARCH,
                        args = args,
                    )
                }
            }
            is EditorIntent.ExecuteReplace -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val sb = _uiState.value.searchBarState ?: return
                if (sb.query.isEmpty()) return
                val args = buildExecuteSearchUnoArgs(
                    query = sb.query,
                    replaceQuery = sb.replaceQuery,
                    command = if (intent.replaceAll) LokSearchCommand.REPLACE_ALL else LokSearchCommand.REPLACE,
                    backward = false,
                    matchCase = sb.matchCase,
                    useRegex = sb.useRegex,
                )
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.EXECUTE_SEARCH,
                        args = args,
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.SelectComment -> {
                _uiState.update {
                    it.copy(
                        selectedCommentId = intent.commentId,
                        activeInspectorSheet = InspectorDeckType.COMMENTS,
                    )
                }
            }
            is EditorIntent.AddComment -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.text.isBlank()) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.INSERT_ANNOTATION,
                        args = mapOf("Text" to UnoArgValue.Str(intent.text)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.ReplyToComment -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.text.isBlank()) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.REPLY_COMMENT,
                        args = mapOf(
                            "Id" to UnoArgValue.Str(intent.parentId),
                            "Text" to UnoArgValue.Str(intent.text),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.ResolveComment -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.RESOLVE_COMMENT,
                        args = mapOf("Id" to UnoArgValue.Str(intent.commentId)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.DeleteComment -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.DELETE_COMMENT,
                        args = mapOf("Id" to UnoArgValue.Str(intent.commentId)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.CompareWithDocument -> {
                compareWithSecondaryDocument(intent.compareUri)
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

    private fun compareWithSecondaryDocument(compareUri: DocumentUri) {
        val session = _uiState.value.session ?: return
        if (session.isReadOnly) return
        viewModelScope.launch {
            workingCopyCoordinator.stageComparisonFile(compareUri)
                .onSuccess { staged ->
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.COMPARE_DOCUMENTS,
                        args = mapOf("URL" to UnoArgValue.Str("file://${staged.localFilePath}")),
                    )
                    _uiState.update { current ->
                        current.copy(
                            trackChangesState = current.trackChangesState.copy(
                                isShowingChanges = true,
                                lastComparedDocumentName = staged.displayName,
                            ),
                            activeInspectorSheet = InspectorDeckType.TRACK_CHANGES,
                        )
                    }
                    markModifiedAndScheduleCheckpoint()
                }
                .onFailure { err ->
                    _sideEffects.trySend(
                        EditorSideEffect.ShowError(err.message ?: "Failed to stage comparison document"),
                    )
                }
        }
    }

    private fun markModifiedAndScheduleCheckpoint() {
        val session = _uiState.value.session ?: return
        if (session.isReadOnly) return
        hasUncheckpointedEdits = true
        _uiState.update { current ->
            current.copy(
                session = current.session?.copy(isModified = true),
                syncStatus = SyncBadgeState.MODIFIED_LOCAL,
            )
        }
        idleCheckpointJob?.cancel()
        idleCheckpointJob = viewModelScope.launch {
            delay(AUTO_CHECKPOINT_IDLE_DELAY_MS)
            performCheckpointIfNeeded()
        }
    }

    private suspend fun performCheckpointIfNeeded() {
        persistenceMutex.withLock {
            val session = _uiState.value.session ?: return
            if (session.isReadOnly || !hasUncheckpointedEdits) return
            workingCopyCoordinator.checkpointWorkingCopy(session)
                .onSuccess {
                    hasUncheckpointedEdits = false
                }
                .onFailure { err ->
                    _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Auto-save checkpoint failed"))
                }
        }
    }

    private fun saveCurrentSessionToOrigin() {
        val currentSession = _uiState.value.session ?: return
        if (currentSession.isReadOnly) return
        idleCheckpointJob?.cancel()
        viewModelScope.launch {
            persistenceMutex.withLock {
                val activeSession = _uiState.value.session ?: return@withLock
                _uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                workingCopyCoordinator.saveToOrigin(activeSession)
                    .onSuccess {
                        hasUncheckpointedEdits = false
                        _uiState.update { current ->
                            current.copy(
                                session = current.session?.copy(isModified = false),
                                syncStatus = SyncBadgeState.SAVED,
                            )
                        }
                        _sideEffects.trySend(EditorSideEffect.ShowSavedToast)
                    }
                    .onFailure { err ->
                        _uiState.update { it.copy(syncStatus = SyncBadgeState.MODIFIED_LOCAL) }
                        _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Failed to save document"))
                    }
            }
        }
    }

    private fun exportCurrentSession(format: ExportFormat, targetUri: DocumentUri) {
        if (_uiState.value.session == null) return
        viewModelScope.launch {
            persistenceMutex.withLock {
                val activeSession = _uiState.value.session ?: return@withLock
                _uiState.update { it.copy(isExporting = true) }
                workingCopyCoordinator.exportWorkingCopy(
                    session = activeSession,
                    targetUri = targetUri,
                    formatFilter = format.lokFilterFormat,
                ).onSuccess {
                    _uiState.update { it.copy(isExporting = false) }
                    _sideEffects.trySend(EditorSideEffect.ShowExportedToast(format))
                }.onFailure { err ->
                    _uiState.update { it.copy(isExporting = false) }
                    _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Failed to export document"))
                }
            }
        }
    }

    /**
     * ARCHITECTURE.md Section 6.3 deterministic BackHandler priority chain:
     * 1. Modal JSDialog -> 2. Inspector Sheet -> 3. Search Bar -> 4. In-place OLE
     * -> 5. Active text/graphic selection -> 6. Close Session.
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
                _uiState.update {
                    it.copy(
                        searchBarState = null,
                        selectionOverlay = it.selectionOverlay.copy(searchHighlightRects = emptyList()),
                    )
                }
            }
            state.isInPlaceOleActive -> {
                state.session?.let { session ->
                    viewModelScope.launch {
                        lokEngineGateway.postKeyEvent(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            type = LokEngineGateway.KeyAction.PRESS,
                            charCode = 0,
                            keyCode = LokVclKeyCodes.KEY_ESCAPE,
                        )
                    }
                }
                _uiState.update { it.copy(isInPlaceOleActive = false) }
            }
            state.selectionOverlay.textSelectionRects.isNotEmpty() ||
                state.selectionOverlay.graphicSelection != null -> {
                state.session?.let { session ->
                    viewModelScope.launch {
                        lokEngineGateway.postKeyEvent(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            type = LokEngineGateway.KeyAction.PRESS,
                            charCode = 0,
                            keyCode = LokVclKeyCodes.KEY_ESCAPE,
                        )
                        lokEngineGateway.postKeyEvent(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            type = LokEngineGateway.KeyAction.RELEASE,
                            charCode = 0,
                            keyCode = LokVclKeyCodes.KEY_ESCAPE,
                        )
                    }
                }
                _uiState.update { current ->
                    current.copy(
                        selectionOverlay = current.selectionOverlay.copy(
                            textSelectionRects = emptyList(),
                            handleStart = null,
                            handleEnd = null,
                            graphicSelection = null,
                        ),
                    )
                }
            }
            else -> {
                idleCheckpointJob?.cancel()
                viewModelScope.launch {
                    persistenceMutex.withLock {
                        _uiState.value.session?.let { session ->
                            workingCopyCoordinator.flushAndCloseSession(
                                session = session,
                                flushToOrigin = session.isModified,
                            )
                        }
                        hasUncheckpointedEdits = false
                    }
                    _sideEffects.trySend(EditorSideEffect.FinishDocumentActivity)
                }
            }
        }
    }

    private fun openUri(uri: DocumentUri, password: String?) {
        currentUri = uri
        callbackCollectorJob?.cancel()
        idleCheckpointJob?.cancel()
        hasUncheckpointedEdits = false
        _uiState.update { it.copy(loadingPhase = EditorUiState.LoadingPhase.Initializing) }

        viewModelScope.launch {
            workingCopyCoordinator.acquireAndOpenSession(uri, password = password)
                .onSuccess { acquired ->
                    val session = acquired.session.copy(isModified = acquired.recoveredFromCrash)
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
                        is LokCallbackEvent.SelectionChanged -> {
                            _uiState.update { current ->
                                val highlights = event.overlay.searchHighlightRects
                                val nextSearch = current.searchBarState?.let { sb ->
                                    if (highlights.isNotEmpty()) {
                                        sb.copy(matchCount = highlights.size, notFound = false)
                                    } else {
                                        sb
                                    }
                                }
                                current.copy(
                                    selectionOverlay = event.overlay,
                                    searchBarState = nextSearch,
                                )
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
                                        activeModalJsDialog = JsDialogTreeMerger.applyUpdate(
                                            current.activeModalJsDialog,
                                            payload,
                                        ),
                                        activeSidebarJsDialog = JsDialogTreeMerger.applyUpdate(
                                            current.activeSidebarJsDialog,
                                            payload,
                                        ),
                                    )
                                    payload.kind == JsDialogKind.SIDEBAR_DECK ||
                                        current.activeSidebarJsDialog?.dialogId == payload.dialogId -> {
                                        current.copy(
                                            activeSidebarJsDialog = JsDialogTreeMerger.applyUpdate(
                                                current.activeSidebarJsDialog,
                                                payload,
                                            ),
                                        )
                                    }
                                    else -> current.copy(
                                        activeModalJsDialog = JsDialogTreeMerger.applyUpdate(
                                            current.activeModalJsDialog,
                                            payload,
                                        ),
                                    )
                                }
                            }
                        }
                        is LokCallbackEvent.CommentsUpdated -> {
                            _uiState.update { current ->
                                val validSelection = current.selectedCommentId?.takeIf { id ->
                                    event.comments.any { it.id == id }
                                }
                                current.copy(
                                    comments = event.comments,
                                    selectedCommentId = validSelection,
                                )
                            }
                        }
                        is LokCallbackEvent.SearchNotFound -> {
                            _uiState.update { current ->
                                current.copy(
                                    searchBarState = current.searchBarState?.copy(
                                        matchCount = 0,
                                        notFound = true,
                                    ),
                                )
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
        val trimmed = rawState.trim()
        val boolVal = trimmed.equals("true", ignoreCase = true)

        if (command == UnoCommand.MODIFIED_STATUS) {
            if (boolVal) {
                markModifiedAndScheduleCheckpoint()
            } else if (trimmed.equals("false", ignoreCase = true)) {
                hasUncheckpointedEdits = false
                idleCheckpointJob?.cancel()
                _uiState.update { current ->
                    current.copy(
                        session = current.session?.copy(isModified = false),
                        syncStatus = SyncBadgeState.SAVED,
                    )
                }
            }
            return
        }

        if (command == UnoCommand.TRACK_CHANGES) {
            _uiState.update { current ->
                current.copy(trackChangesState = current.trackChangesState.copy(isRecording = boolVal))
            }
            return
        }

        if (command == UnoCommand.SHOW_TRACKED_CHANGES) {
            _uiState.update { current ->
                current.copy(trackChangesState = current.trackChangesState.copy(isShowingChanges = boolVal))
            }
            return
        }

        _uiState.update { current ->
            val fmt = current.formattingState
            val nextFmt = when (command) {
                UnoCommand.BOLD -> fmt.copy(isBold = boolVal)
                UnoCommand.ITALIC -> fmt.copy(isItalic = boolVal)
                UnoCommand.UNDERLINE -> fmt.copy(isUnderline = boolVal)
                UnoCommand.STRIKEOUT -> fmt.copy(isStrikeout = boolVal)
                UnoCommand.UNDO -> fmt.copy(
                    canUndo = trimmed.isNotEmpty() && !trimmed.equals("disabled", ignoreCase = true),
                )
                UnoCommand.REDO -> fmt.copy(
                    canRedo = trimmed.isNotEmpty() && !trimmed.equals("disabled", ignoreCase = true),
                )
                UnoCommand.CHAR_FONT_NAME -> {
                    val parsedFont = trimmed.substringBefore(';').trim()
                    if (parsedFont.isNotEmpty() && !parsedFont.equals("disabled", ignoreCase = true)) {
                        fmt.copy(fontName = parsedFont)
                    } else {
                        fmt
                    }
                }
                UnoCommand.FONT_HEIGHT -> {
                    val parsedSize = trimmed.substringBefore(' ').toFloatOrNull()
                    if (parsedSize != null && parsedSize > 0f) {
                        fmt.copy(fontSizePt = parsedSize)
                    } else {
                        fmt
                    }
                }
                UnoCommand.LEFT_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.LEFT) else fmt
                UnoCommand.CENTER_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.CENTER) else fmt
                UnoCommand.RIGHT_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.RIGHT) else fmt
                UnoCommand.JUSTIFY_PARA -> if (boolVal) fmt.copy(alignment = TextAlignment.JUSTIFY) else fmt
                UnoCommand.DEFAULT_BULLET -> fmt.copy(isBulletedList = boolVal)
                UnoCommand.DEFAULT_NUMBERING -> fmt.copy(isNumberedList = boolVal)
                else -> fmt
            }
            current.copy(formattingState = nextFmt)
        }
    }

    private fun isMutatingUnoCommand(command: UnoCommand): Boolean = when (command.command) {
        ".uno:Copy",
        ".uno:SelectAll",
        ".uno:PageUp",
        ".uno:PageDown",
        ".uno:Save",
        ".uno:ExecuteSearch",
        ".uno:WordCountDialog",
        ".uno:Navigator",
        ".uno:DesignerDialog",
        ".uno:ParagraphDialog",
        ".uno:PageDialog",
        ".uno:TableDialog",
        ".uno:ShowTrackedChanges",
        ".uno:NextTrackedChange",
        ".uno:PreviousTrackedChange" -> false
        else -> true
    }

    override fun onCleared() {
        idleCheckpointJob?.cancel()
        val session = _uiState.value.session
        if (session != null) {
            kotlinx.coroutines.runBlocking {
                if (hasUncheckpointedEdits && !session.isReadOnly) {
                    workingCopyCoordinator.checkpointWorkingCopy(session)
                }
                workingCopyCoordinator.flushAndCloseSession(session, flushToOrigin = false)
            }
        }
        super.onCleared()
    }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 15_000L
    }
}
