package com.libreproject.feature.editorshell

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.canvas.LokVclKeyCodes
import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.common.JsDialogTreeMerger
import com.libreproject.core.data.CustomFontCatalog
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.SaveOriginOutcome
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.FormattingToolbarState
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.MacroExecutionPolicy
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.StarBasicMacroEntry
import com.libreproject.core.model.StarMathState
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.TrackChangesState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.calc.insertFunctionIntoFormula
import com.libreproject.feature.suite.math.insertStarMathToken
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
    /** Family names of the fonts the user imported (Font vault), offered next to the standard ones. */
    val customFontFamilies: List<String> = emptyList(),
    val comments: List<DocumentComment> = emptyList(),
    val selectedCommentId: String? = null,
    val trackChangesState: TrackChangesState = TrackChangesState(),
    val calcState: CalcSpreadsheetState = CalcSpreadsheetState(),
    val impressDrawState: ImpressDrawState = ImpressDrawState(),
    val starMathState: StarMathState = StarMathState(),
    val zoomPercent: Int = 100,
    val activeInspectorSheet: InspectorDeckType? = null,
    val activeModalJsDialog: JsDialogPayload? = null,
    val activeSidebarJsDialog: JsDialogPayload? = null,
    val isInPlaceOleActive: Boolean = false,
    val syncStatus: SyncBadgeState = SyncBadgeState.SAVED,
    val isExporting: Boolean = false,
    val isPrinting: Boolean = false,
    val searchBarState: SearchBarState? = null,
    val recoveredFromCrash: Boolean = false,
    val securityState: DocumentSecurityState = DocumentSecurityState(),
    val detectedMacros: List<StarBasicMacroEntry> = emptyList(),
    val macroPolicy: MacroExecutionPolicy = MacroExecutionPolicy.PROMPT_ALWAYS,
    val activeConflict: CloudSyncConflict? = null,
) {
    sealed interface LoadingPhase {
        data object Initializing : LoadingPhase
        data class PasswordPrompt(
            val isToModify: Boolean,
            val errorMessage: String? = null,
            /** The password just submitted was rejected. */
            val wrongPassword: Boolean = false,
        ) : LoadingPhase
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
    data class SendDocumentDoubleTap(val xTwip: Twip, val yTwip: Twip) : EditorIntent
    data class SendDocumentLongPress(val xTwip: Twip, val yTwip: Twip) : EditorIntent

    /** A long press that may keep moving to extend the selection; see [LongPressDragPhase]. */
    data class SendDocumentLongPressDrag(val phase: LongPressDragPhase, val xTwip: Twip, val yTwip: Twip) : EditorIntent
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
    data class UpdateFormulaInput(val text: String) : EditorIntent
    data class CommitFormulaBarText(val formula: String) : EditorIntent
    data object CancelFormulaEdit : EditorIntent
    data class NavigateToCellAddress(val address: String) : EditorIntent
    data class InsertCalcFunctionTemplate(val functionName: String) : EditorIntent
    data class ResizeCalcHeader(val axis: CalcHeaderAxis, val index: Int, val newSizeTwips: Twip) : EditorIntent
    data class SelectCalcHeader(val axis: CalcHeaderAxis, val index: Int) : EditorIntent
    data object SelectAllCalcCells : EditorIntent
    data class ToggleCalcFreezePanes(val mode: CalcFreezeMode) : EditorIntent
    data class AddCalcSheet(val name: String) : EditorIntent
    data class RenameCalcSheet(val partIndex: Int, val newName: String) : EditorIntent
    data class DuplicateCalcSheet(val partIndex: Int) : EditorIntent
    data class MoveCalcSheet(val fromIndex: Int, val toIndex: Int) : EditorIntent
    data class SetCalcSheetTabColor(val partIndex: Int, val colorHex: String?) : EditorIntent
    data class ToggleCalcSheetProtection(val partIndex: Int) : EditorIntent
    data class DeleteCalcSheet(val partIndex: Int) : EditorIntent
    data object ExitInPlaceOle : EditorIntent
    // Impress, Draw, Slideshow & StarMath intents
    data object AddSlide : EditorIntent
    data class DuplicateSlide(val partIndex: Int) : EditorIntent
    data class DeleteSlide(val partIndex: Int) : EditorIntent
    data class MoveSlide(val fromIndex: Int, val toIndex: Int) : EditorIntent
    data class ToggleHideSlide(val partIndex: Int) : EditorIntent
    data class ToggleSlideSelection(val partIndex: Int) : EditorIntent
    data object ToggleMasterView : EditorIntent
    data object ToggleBezierMode : EditorIntent
    data class ApplySlideTransition(val transitionId: String, val durationSec: Float) : EditorIntent
    data class AddDrawLayer(val name: String) : EditorIntent
    data class SelectDrawLayer(val index: Int) : EditorIntent
    data class ToggleDrawLayerVisibility(val index: Int) : EditorIntent
    data class DeleteDrawLayer(val index: Int) : EditorIntent
    data object StartSlideshow : EditorIntent
    data object StopSlideshow : EditorIntent
    data class SlideshowGoToSlide(val slideIndex: Int) : EditorIntent
    data object ToggleSlideshowTimer : EditorIntent
    data object ResetSlideshowTimer : EditorIntent
    data object TickSlideshowTimer : EditorIntent
    data object ToggleSlideshowLaser : EditorIntent
    data class UpdateSlideshowLaser(val point: PresentationLaserPoint?) : EditorIntent
    data object ToggleSlideshowInk : EditorIntent
    data class SelectSlideshowInkColor(val colorHex: String) : EditorIntent
    data class AppendSlideshowInkStroke(val slideIndex: Int, val stroke: PresentationInkStroke) : EditorIntent
    data class ClearSlideshowInk(val slideIndex: Int) : EditorIntent
    data class UpdateSpeakerNotes(val slideIndex: Int, val notes: String) : EditorIntent
    data class UpdateExternalDisplayName(val displayName: String?) : EditorIntent
    data class UpdateStarMathMarkup(val markup: String) : EditorIntent
    data class InsertStarMathSymbol(val token: String) : EditorIntent
    data class CommitStarMathMarkup(val markup: String) : EditorIntent
    // Milestone 6: Security, X.509 Signatures, StarBasic Macros, Print & Conflict Compare
    data object PrintDocument : EditorIntent
    data class SaveEncryptedCopy(val password: String) : EditorIntent
    data class SignDocumentWithX509(val signerCommonName: String) : EditorIntent
    data class SetMacroPolicy(val policy: MacroExecutionPolicy) : EditorIntent
    data class ApproveAndRunMacro(val macro: StarBasicMacroEntry) : EditorIntent
    data object ResolveConflictByCompare : EditorIntent
    data object DismissConflictDialog : EditorIntent
    // Milestone 7: Cross-Window Drag & Drop & Desktop Shortcut Routing
    data class HandleDroppedText(val text: String, val xTwip: Twip, val yTwip: Twip) : EditorIntent
    /**
     * [onSourceReleased] is called once the image was copied out of [imageUri] (or was not going to
     * be): the drop's temporary read grant must last until then.
     */
    data class HandleDroppedImage(
        val imageUri: DocumentUri,
        val xTwip: Twip,
        val yTwip: Twip,
        val onSourceReleased: () -> Unit = {},
    ) : EditorIntent
    data class HandleDesktopShortcut(val command: UnoCommand) : EditorIntent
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
    data object ShowEncryptedToast : EditorSideEffect
    data object ShowSignedToast : EditorSideEffect
    data class ShowMacroExecutedToast(val macroName: String) : EditorSideEffect
    data class ShowExportedToast(val format: ExportFormat) : EditorSideEffect
    data class LaunchSystemPrintJob(val jobName: String, val pdfTempPath: String) : EditorSideEffect
    data class OpenConflictComparison(val originalUri: DocumentUri, val conflictCopyUri: DocumentUri) : EditorSideEffect
    data object ShowDroppedTextToast : EditorSideEffect
    data class ShowDroppedImageToast(val fileName: String) : EditorSideEffect
    data class ShowError(val message: String) : EditorSideEffect
    data object FinishDocumentActivity : EditorSideEffect
}

@HiltViewModel
class EditorViewModel @Inject constructor(
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    val lokEngineGateway: LokEngineGateway,
    private val securityInspector: DocumentSecurityInspector,
    private val customFontCatalog: CustomFontCatalog = CustomFontCatalog.NONE,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _sideEffects = Channel<EditorSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<EditorSideEffect> = _sideEffects.receiveAsFlow()

    private var currentUri: DocumentUri? = null
    private var originBaselineModifiedMillis: Long = 0L
    private var callbackCollectorJob: Job? = null
    private var idleCheckpointJob: Job? = null
    private val persistenceMutex = Mutex()

    private val editTracker = EditSequenceTracker()

    /** `true` once the native session was closed (Back) or handed to background release (onCleared). */
    private var sessionReleased: Boolean = false

    /** Edit snapshot at which a Back-flush failed; a second Back without newer edits leaves, keeping recovery data. */
    private var failedExitFlushSequence: Long? = null

    /**
     * Canvas pointer work runs strictly in arrival order: each gesture step may post several native
     * calls (a DOWN/UP pair), and the next drag point must never overtake them.
     */
    private val pointerQueue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    /** Last point of the long-press selection drag in progress, `null` when none is. */
    private var longPressDragPoint: Pair<Twip, Twip>? = null

    init {
        viewModelScope.launch {
            for (step in pointerQueue) step()
        }
        viewModelScope.launch {
            val families = runCatching { customFontCatalog.familyNames() }.getOrDefault(emptyList())
            _uiState.update { it.copy(customFontFamilies = families) }
        }
    }

    private fun enqueuePointer(step: suspend () -> Unit) {
        pointerQueue.trySend(step)
    }

    private suspend fun postClick(session: DocumentSession, xTwip: Twip, yTwip: Twip, clickCount: Int) {
        for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
            lokEngineGateway.postTouchEvent(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                action = action,
                xTwip = xTwip,
                yTwip = yTwip,
                clickCount = clickCount,
            )
        }
    }

    /** The whole slide/page [partIndex] as an image about [widthPx] wide (slideshow); null if unavailable. */
    suspend fun renderPartImage(partIndex: Int, widthPx: Int): androidx.compose.ui.graphics.ImageBitmap? {
        val session = _uiState.value.session ?: return null
        return try {
            PartImageRenderer.render(lokEngineGateway, session, partIndex, widthPx)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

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
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 1) }
            }
            is EditorIntent.SendDocumentDoubleTap -> {
                val session = _uiState.value.session ?: return
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 2) }
            }
            is EditorIntent.SendDocumentLongPress -> {
                val session = _uiState.value.session ?: return
                enqueuePointer { postClick(session, intent.xTwip, intent.yTwip, clickCount = 2) }
            }
            is EditorIntent.SendDocumentLongPressDrag -> {
                handleLongPressDrag(intent)
            }
            is EditorIntent.DragSelectionHandle -> {
                dragSelectionHandle(intent)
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
            is EditorIntent.UpdateFormulaInput -> {
                _uiState.update { current ->
                    current.copy(
                        calcState = current.calcState.copy(
                            formulaInputText = intent.text,
                            isFormulaEditing = true,
                        ),
                    )
                }
            }
            is EditorIntent.CommitFormulaBarText -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_ENTER_STRING,
                        args = mapOf("StringName" to UnoArgValue.Str(intent.formula)),
                    )
                }
                _uiState.update { current ->
                    current.copy(
                        calcState = current.calcState.copy(
                            formulaInputText = intent.formula,
                            engineFormulaText = intent.formula,
                            isFormulaEditing = false,
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.CancelFormulaEdit -> {
                val session = _uiState.value.session
                if (session != null) {
                    viewModelScope.launch {
                        lokEngineGateway.postUnoCommand(
                            sessionId = session.sessionId,
                            viewId = session.primaryViewId,
                            command = UnoCommand.CANCEL,
                        )
                    }
                }
                _uiState.update { current ->
                    current.copy(
                        calcState = current.calcState.copy(
                            formulaInputText = current.calcState.engineFormulaText,
                            isFormulaEditing = false,
                        ),
                    )
                }
            }
            is EditorIntent.NavigateToCellAddress -> {
                val session = _uiState.value.session ?: return
                val target = intent.address.trim()
                if (target.isEmpty()) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_GO_TO_CELL,
                        args = mapOf("ToPoint" to UnoArgValue.Str(target)),
                    )
                }
                _uiState.update { current ->
                    val updatedNamed = if (target in current.calcState.namedRanges) {
                        current.calcState.namedRanges
                    } else {
                        (listOf(target) + current.calcState.namedRanges).take(12)
                    }
                    current.copy(
                        calcState = current.calcState.copy(
                            activeAddressLabel = target,
                            namedRanges = updatedNamed,
                        ),
                    )
                }
            }
            is EditorIntent.InsertCalcFunctionTemplate -> {
                _uiState.update { current ->
                    val updatedFormula = insertFunctionIntoFormula(
                        currentFormula = current.calcState.formulaInputText,
                        functionName = intent.functionName,
                    )
                    current.copy(
                        calcState = current.calcState.copy(
                            formulaInputText = updatedFormula,
                            isFormulaEditing = true,
                        ),
                    )
                }
            }
            is EditorIntent.ResizeCalcHeader -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val hundredthsMm = CalcSpreadsheetState.twipsToHundredthsMm(intent.newSizeTwips.value)
                _uiState.update { current ->
                    val nextCalc = when (intent.axis) {
                        CalcHeaderAxis.COLUMN -> current.calcState.copy(
                            columnWidthsTwips = current.calcState.columnWidthsTwips +
                                (intent.index to intent.newSizeTwips.value),
                        )
                        CalcHeaderAxis.ROW -> current.calcState.copy(
                            rowHeightsTwips = current.calcState.rowHeightsTwips +
                                (intent.index to intent.newSizeTwips.value),
                        )
                    }
                    current.copy(calcState = nextCalc)
                }
                viewModelScope.launch {
                    val (cmd, args) = when (intent.axis) {
                        CalcHeaderAxis.COLUMN -> UnoCommand.CALC_COLUMN_WIDTH to mapOf(
                            "Column" to UnoArgValue.Int32(intent.index + 1),
                            "Width" to UnoArgValue.UnsignedInt32(hundredthsMm),
                        )
                        CalcHeaderAxis.ROW -> UnoCommand.CALC_ROW_HEIGHT to mapOf(
                            "Row" to UnoArgValue.Int32(intent.index + 1),
                            "RowHeight" to UnoArgValue.UnsignedInt32(hundredthsMm),
                        )
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = cmd,
                        args = args,
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.SelectCalcHeader -> {
                val rangeAddress = when (intent.axis) {
                    CalcHeaderAxis.COLUMN -> {
                        val col = CalcSpreadsheetState.columnIndexToLabel(intent.index)
                        "$col:$col"
                    }
                    CalcHeaderAxis.ROW -> {
                        val rowNum = intent.index + 1
                        "$rowNum:$rowNum"
                    }
                }
                onIntent(EditorIntent.NavigateToCellAddress(rangeAddress))
            }
            EditorIntent.SelectAllCalcCells -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.SELECT_ALL,
                    )
                }
            }
            is EditorIntent.ToggleCalcFreezePanes -> {
                val session = _uiState.value.session ?: return
                val cursor = _uiState.value.selectionOverlay.cellCursor
                val (command, nextFrozen, frozenCols, frozenRows) = when (intent.mode) {
                    CalcFreezeMode.AT_CURSOR -> FreezeUpdate(
                        command = UnoCommand.CALC_FREEZE_PANES,
                        frozen = true,
                        cols = (cursor?.column ?: 0).coerceAtLeast(0),
                        rows = (cursor?.row ?: 1).coerceAtLeast(1),
                    )
                    CalcFreezeMode.FIRST_ROW -> FreezeUpdate(
                        command = UnoCommand.CALC_FREEZE_PANES_FIRST_ROW,
                        frozen = true,
                        cols = 0,
                        rows = 1,
                    )
                    CalcFreezeMode.FIRST_COLUMN -> FreezeUpdate(
                        command = UnoCommand.CALC_FREEZE_PANES_FIRST_COLUMN,
                        frozen = true,
                        cols = 1,
                        rows = 0,
                    )
                    CalcFreezeMode.UNFREEZE -> FreezeUpdate(
                        command = UnoCommand.CALC_FREEZE_PANES,
                        frozen = false,
                        cols = 0,
                        rows = 0,
                    )
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = command,
                    )
                }
                _uiState.update { current ->
                    current.copy(
                        calcState = current.calcState.copy(
                            isFrozenPanes = nextFrozen,
                            frozenColumnCount = frozenCols,
                            frozenRowCount = frozenRows,
                        ),
                    )
                }
            }
            is EditorIntent.AddCalcSheet -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.name.isBlank()) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_INSERT_SHEET,
                        args = mapOf(
                            "Name" to UnoArgValue.Str(intent.name.trim()),
                            "Index" to UnoArgValue.Int32(session.parts.size + 1),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.RenameCalcSheet -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.newName.isBlank()) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_RENAME_SHEET,
                        args = mapOf(
                            "Name" to UnoArgValue.Str(intent.newName.trim()),
                            "Index" to UnoArgValue.Int32(intent.partIndex + 1),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.DuplicateCalcSheet -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                        args = mapOf(
                            "DocName" to UnoArgValue.Str(""),
                            "Index" to UnoArgValue.Int32(intent.partIndex + 2),
                            "Copy" to UnoArgValue.Bool(true),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.MoveCalcSheet -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.fromIndex == intent.toIndex) return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.fromIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.fromIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                        args = mapOf(
                            "DocName" to UnoArgValue.Str(""),
                            "Index" to UnoArgValue.Int32(intent.toIndex + 1),
                            "Copy" to UnoArgValue.Bool(false),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.SetCalcSheetTabColor -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val rgbInt = intent.colorHex?.trim()?.removePrefix("#")?.toIntOrNull(16) ?: -1
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_SET_TAB_BG_COLOR,
                        args = mapOf("TabBgColor" to UnoArgValue.Int32(rgbInt)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.ToggleCalcSheetProtection -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val targetPart = session.parts.getOrNull(intent.partIndex) ?: return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_PROTECT_SHEET,
                        args = mapOf("Protect" to UnoArgValue.Bool(!targetPart.isProtected)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.DeleteCalcSheet -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || session.parts.size <= 1) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_DELETE_SHEET,
                        args = mapOf("Index" to UnoArgValue.Int32(intent.partIndex + 1)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.ExitInPlaceOle -> {
                exitActiveOleObject()
            }
            EditorIntent.AddSlide -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.IMPRESS_INSERT_SLIDE,
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.DuplicateSlide -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.IMPRESS_DUPLICATE_SLIDE,
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.DeleteSlide -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || session.parts.size <= 1) return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.IMPRESS_DELETE_SLIDE,
                        args = mapOf("Index" to UnoArgValue.Int32(intent.partIndex)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.MoveSlide -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.fromIndex == intent.toIndex) return
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.fromIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.fromIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.IMPRESS_MOVE_SLIDE,
                        args = mapOf("TargetIndex" to UnoArgValue.Int32(intent.toIndex)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.ToggleHideSlide -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val part = session.parts.getOrNull(intent.partIndex) ?: return
                val cmd = if (part.isVisible) UnoCommand.IMPRESS_HIDE_SLIDE else UnoCommand.IMPRESS_SHOW_SLIDE
                viewModelScope.launch {
                    if (session.currentPartIndex != intent.partIndex) {
                        lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                    }
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = cmd,
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.ToggleSlideSelection -> {
                _uiState.update { current ->
                    val existing = current.impressDrawState.selectedSlideIndices
                    val nextSet = if (intent.partIndex in existing) existing - intent.partIndex else existing + intent.partIndex
                    current.copy(impressDrawState = current.impressDrawState.copy(selectedSlideIndices = nextSet))
                }
            }
            EditorIntent.ToggleMasterView -> {
                val session = _uiState.value.session ?: return
                val nextMaster = !_uiState.value.impressDrawState.isMasterView
                val cmd = if (nextMaster) UnoCommand.IMPRESS_SLIDE_MASTER_PAGE else UnoCommand.IMPRESS_NORMAL_VIEW
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = cmd,
                    )
                }
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(isMasterView = nextMaster),
                        activeContext = if (nextMaster) EditingContext.MASTER_PAGE else EditingContext.SLIDE_PAGE,
                    )
                }
            }
            EditorIntent.ToggleBezierMode -> {
                val session = _uiState.value.session ?: return
                val nextBezier = !_uiState.value.impressDrawState.isBezierEditMode
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.DRAW_TOGGLE_BEZIER_MODE,
                    )
                }
                _uiState.update { current ->
                    current.copy(impressDrawState = current.impressDrawState.copy(isBezierEditMode = nextBezier))
                }
            }
            is EditorIntent.ApplySlideTransition -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly) return
                val clampedDuration = intent.durationSec.coerceIn(0.2f, 3.0f)
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            activeTransitionId = intent.transitionId,
                            transitionDurationSec = clampedDuration,
                        ),
                    )
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.IMPRESS_SLIDE_TRANSITION,
                        args = mapOf(
                            "Transition" to UnoArgValue.Str(intent.transitionId),
                            "Duration" to UnoArgValue.Float64(clampedDuration.toDouble()),
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.AddDrawLayer -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.name.isBlank()) return
                val clean = intent.name.trim()
                _uiState.update { current ->
                    val existing = current.impressDrawState.layers
                    val nextIdx = (existing.maxOfOrNull { it.index } ?: -1) + 1
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            layers = existing + DrawLayer(index = nextIdx, name = clean),
                            activeLayerIndex = nextIdx,
                        ),
                    )
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.DRAW_INSERT_LAYER,
                        args = mapOf("LayerName" to UnoArgValue.Str(clean)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            is EditorIntent.SelectDrawLayer -> {
                _uiState.update { current ->
                    current.copy(impressDrawState = current.impressDrawState.copy(activeLayerIndex = intent.index))
                }
            }
            is EditorIntent.ToggleDrawLayerVisibility -> {
                val session = _uiState.value.session ?: return
                val target = _uiState.value.impressDrawState.layers.firstOrNull { it.index == intent.index } ?: return
                val nextVisible = !target.isVisible
                _uiState.update { current ->
                    val updatedLayers = current.impressDrawState.layers.map { layer ->
                        if (layer.index == intent.index) layer.copy(isVisible = nextVisible) else layer
                    }
                    current.copy(impressDrawState = current.impressDrawState.copy(layers = updatedLayers))
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.DRAW_MODIFY_LAYER,
                        args = mapOf(
                            "LayerName" to UnoArgValue.Str(target.name),
                            "IsVisible" to UnoArgValue.Bool(nextVisible),
                        ),
                    )
                }
            }
            is EditorIntent.DeleteDrawLayer -> {
                val session = _uiState.value.session ?: return
                val existing = _uiState.value.impressDrawState.layers
                if (session.isReadOnly || existing.size <= 1) return
                val target = existing.firstOrNull { it.index == intent.index } ?: return
                _uiState.update { current ->
                    val remaining = current.impressDrawState.layers.filterNot { it.index == intent.index }
                    val nextActive = if (current.impressDrawState.activeLayerIndex == intent.index) {
                        remaining.first().index
                    } else {
                        current.impressDrawState.activeLayerIndex
                    }
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            layers = remaining,
                            activeLayerIndex = nextActive,
                        ),
                    )
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.DRAW_DELETE_LAYER,
                        args = mapOf("LayerName" to UnoArgValue.Str(target.name)),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.StartSlideshow -> {
                val session = _uiState.value.session ?: return
                val visibleSlides = session.parts.filter { it.isVisible }.ifEmpty { session.parts }
                val startSlideIdx = visibleSlides.indexOfFirst { it.index == session.currentPartIndex }.coerceAtLeast(0)
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(
                                isActive = true,
                                currentSlideIndex = startSlideIdx,
                                isTimerRunning = true,
                                laserPoint = null,
                            ),
                        ),
                    )
                }
            }
            EditorIntent.StopSlideshow -> {
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(
                                isActive = false,
                                isTimerRunning = false,
                                laserPoint = null,
                            ),
                        ),
                    )
                }
            }
            is EditorIntent.SlideshowGoToSlide -> {
                val session = _uiState.value.session ?: return
                val visibleSlides = session.parts.filter { it.isVisible }.ifEmpty { session.parts }
                val bounded = intent.slideIndex.coerceIn(0, (visibleSlides.size - 1).coerceAtLeast(0))
                val targetPart = visibleSlides.getOrNull(bounded)
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(
                                currentSlideIndex = bounded,
                                laserPoint = null,
                            ),
                        ),
                    )
                }
                if (targetPart != null) {
                    viewModelScope.launch {
                        lokEngineGateway.selectPart(session.sessionId, targetPart.index)
                    }
                }
            }
            EditorIntent.ToggleSlideshowTimer -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(isTimerRunning = !show.isTimerRunning),
                        ),
                    )
                }
            }
            EditorIntent.ResetSlideshowTimer -> {
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(elapsedSeconds = 0L),
                        ),
                    )
                }
            }
            EditorIntent.TickSlideshowTimer -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    if (!show.isActive || !show.isTimerRunning) return@update current
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(elapsedSeconds = show.elapsedSeconds + 1L),
                        ),
                    )
                }
            }
            EditorIntent.ToggleSlideshowLaser -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    val nextLaser = !show.isLaserActive
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(
                                isLaserActive = nextLaser,
                                isInkModeActive = if (nextLaser) false else show.isInkModeActive,
                                laserPoint = if (!nextLaser) null else show.laserPoint,
                            ),
                        ),
                    )
                }
            }
            is EditorIntent.UpdateSlideshowLaser -> {
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(laserPoint = intent.point),
                        ),
                    )
                }
            }
            EditorIntent.ToggleSlideshowInk -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    val nextInk = !show.isInkModeActive
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(
                                isInkModeActive = nextInk,
                                isLaserActive = if (nextInk) false else show.isLaserActive,
                                laserPoint = if (nextInk) null else show.laserPoint,
                            ),
                        ),
                    )
                }
            }
            is EditorIntent.SelectSlideshowInkColor -> {
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(activeInkColorHex = intent.colorHex),
                        ),
                    )
                }
            }
            is EditorIntent.AppendSlideshowInkStroke -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    val existing = show.strokesBySlide[intent.slideIndex].orEmpty()
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(
                                strokesBySlide = show.strokesBySlide + (intent.slideIndex to (existing + intent.stroke)),
                            ),
                        ),
                    )
                }
            }
            is EditorIntent.ClearSlideshowInk -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(strokesBySlide = show.strokesBySlide - intent.slideIndex),
                        ),
                    )
                }
            }
            is EditorIntent.UpdateSpeakerNotes -> {
                _uiState.update { current ->
                    val show = current.impressDrawState.slideshow
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = show.copy(
                                speakerNotesBySlide = show.speakerNotesBySlide + (intent.slideIndex to intent.notes),
                            ),
                        ),
                    )
                }
            }
            is EditorIntent.UpdateExternalDisplayName -> {
                _uiState.update { current ->
                    current.copy(
                        impressDrawState = current.impressDrawState.copy(
                            slideshow = current.impressDrawState.slideshow.copy(externalDisplayName = intent.displayName),
                        ),
                    )
                }
            }
            is EditorIntent.UpdateStarMathMarkup -> {
                _uiState.update { current ->
                    current.copy(
                        starMathState = current.starMathState.copy(
                            markupText = intent.markup,
                            cursorPosition = intent.markup.length,
                            isDirty = true,
                        ),
                    )
                }
            }
            is EditorIntent.InsertStarMathSymbol -> {
                _uiState.update { current ->
                    val cur = current.starMathState
                    val (nextText, nextCursor) = insertStarMathToken(cur.markupText, cur.cursorPosition, intent.token)
                    current.copy(
                        starMathState = cur.copy(
                            markupText = nextText,
                            cursorPosition = nextCursor,
                            isDirty = true,
                        ),
                    )
                }
            }
            is EditorIntent.CommitStarMathMarkup -> {
                val session = _uiState.value.session ?: return
                if (session.isReadOnly || intent.markup.isBlank()) return
                viewModelScope.launch {
                    lokEngineGateway.postImeExtTextInput(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        phase = LokEngineGateway.ImeCompositionPhase.COMMITTED,
                        text = intent.markup,
                    )
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_ENTER_STRING,
                        args = mapOf("StringName" to UnoArgValue.Str(intent.markup)),
                    )
                }
                _uiState.update { current ->
                    current.copy(
                        starMathState = current.starMathState.copy(
                            markupText = intent.markup,
                            cursorPosition = intent.markup.length,
                            isDirty = false,
                        ),
                    )
                }
                markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.PrintDocument -> {
                prepareAndLaunchPrintJob()
            }
            is EditorIntent.SaveEncryptedCopy -> {
                encryptAndSaveCurrentSession(intent.password)
            }
            is EditorIntent.SignDocumentWithX509 -> {
                signCurrentSessionWithX509(intent.signerCommonName)
            }
            is EditorIntent.SetMacroPolicy -> {
                _uiState.update { it.copy(macroPolicy = intent.policy) }
            }
            is EditorIntent.ApproveAndRunMacro -> {
                val session = _uiState.value.session ?: return
                if (_uiState.value.macroPolicy == MacroExecutionPolicy.BLOCK_ALL) {
                    _sideEffects.trySend(EditorSideEffect.ShowError("Macro execution is blocked by current policy"))
                    return
                }
                viewModelScope.launch {
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.RUN_MACRO,
                        args = mapOf("ScriptUri" to UnoArgValue.Str(intent.macro.scriptUri)),
                    )
                    _sideEffects.trySend(EditorSideEffect.ShowMacroExecutedToast(intent.macro.macroName))
                }
            }
            EditorIntent.ResolveConflictByCompare -> {
                val conflict = _uiState.value.activeConflict ?: return
                _uiState.update { it.copy(activeConflict = null) }
                compareWithSecondaryDocument(conflict.conflictCopyUri)
            }
            EditorIntent.DismissConflictDialog -> {
                _uiState.update { it.copy(activeConflict = null) }
            }
            is EditorIntent.HandleDroppedText -> {
                insertDroppedTextAt(intent.text, intent.xTwip, intent.yTwip)
            }
            is EditorIntent.HandleDroppedImage -> {
                insertDroppedImageAt(intent.imageUri, intent.xTwip, intent.yTwip, intent.onSourceReleased)
            }
            is EditorIntent.HandleDesktopShortcut -> {
                handleDesktopShortcut(intent.command)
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
        editTracker.recordEdit()
        _uiState.update { current ->
            current.copy(
                session = current.session?.copy(isModified = true),
                syncStatus = SyncBadgeState.MODIFIED_LOCAL,
            )
        }
        scheduleIdleCheckpoint()
    }

    /**
     * Debounced checkpoint. Only the delay belongs to [idleCheckpointJob]: a new edit restarts the
     * countdown without cancelling a checkpoint whose native save is already in flight.
     */
    private fun scheduleIdleCheckpoint() {
        idleCheckpointJob?.cancel()
        idleCheckpointJob = viewModelScope.launch {
            delay(AUTO_CHECKPOINT_IDLE_DELAY_MS)
            viewModelScope.launch { performCheckpointIfNeeded() }
        }
    }

    /**
     * Mirrors [editTracker] into the UI after a persistence step: edits made while the write was in
     * flight keep the document modified and get a new checkpoint scheduled.
     */
    private fun publishPersistenceState() {
        val unsaved = editTracker.hasUnsavedOriginChanges
        _uiState.update { current ->
            current.copy(
                session = current.session?.copy(isModified = unsaved),
                syncStatus = if (unsaved) SyncBadgeState.MODIFIED_LOCAL else SyncBadgeState.SAVED,
            )
        }
        if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
    }

    private suspend fun performCheckpointIfNeeded() {
        persistenceMutex.withLock {
            val session = _uiState.value.session ?: return
            if (sessionReleased || session.isReadOnly || !editTracker.hasUncheckpointedEdits) return
            val snapshot = editTracker.snapshot()
            workingCopyCoordinator.checkpointWorkingCopy(session)
                .onSuccess {
                    editTracker.markCheckpointed(snapshot)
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
                if (sessionReleased) return@withLock
                _uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                // Edits arriving after this point are not acknowledged by this save.
                val snapshot = editTracker.snapshot()
                workingCopyCoordinator.saveToOriginWithConflictCheck(
                    session = activeSession,
                    baselineOriginModifiedMillis = originBaselineModifiedMillis,
                )
                    .onSuccess { outcome ->
                        when (outcome) {
                            is SaveOriginOutcome.Saved -> {
                                editTracker.markOriginSaved(snapshot)
                                originBaselineModifiedMillis = outcome.originModifiedMillis
                                _uiState.update { it.copy(activeConflict = null) }
                                publishPersistenceState()
                                _sideEffects.trySend(EditorSideEffect.ShowSavedToast)
                            }
                            is SaveOriginOutcome.ConflictPreserved -> {
                                editTracker.markCheckpointed(snapshot)
                                _uiState.update { current ->
                                    current.copy(
                                        syncStatus = SyncBadgeState.CONFLICT,
                                        activeConflict = outcome.conflict,
                                    )
                                }
                                _sideEffects.trySend(
                                    EditorSideEffect.OpenConflictComparison(
                                        originalUri = outcome.conflict.originUri,
                                        conflictCopyUri = outcome.conflict.conflictCopyUri,
                                    ),
                                )
                            }
                        }
                    }
                    .onFailure { err ->
                        _uiState.update { it.copy(syncStatus = SyncBadgeState.MODIFIED_LOCAL) }
                        _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Failed to save document"))
                        if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
                    }
            }
        }
    }

    private fun prepareAndLaunchPrintJob() {
        val session = _uiState.value.session ?: return
        if (_uiState.value.isPrinting) return
        viewModelScope.launch {
            _uiState.update { it.copy(isPrinting = true) }
            workingCopyCoordinator.preparePrintablePdf(session)
                .onSuccess { pdfFile ->
                    _uiState.update { it.copy(isPrinting = false) }
                    _sideEffects.trySend(
                        EditorSideEffect.LaunchSystemPrintJob(
                            jobName = session.displayName,
                            pdfTempPath = pdfFile.absolutePath,
                        ),
                    )
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isPrinting = false) }
                    _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Failed to prepare PDF for printing"))
                }
        }
    }

    /**
     * Protects the document with [password]. The coordinator seals the working copy after every
     * engine save from now on, so this save, later checkpoints and the origin all stay encrypted
     * (encrypting first and saving afterwards let the engine overwrite the encrypted copy in plain).
     */
    private fun encryptAndSaveCurrentSession(password: String) {
        val session = _uiState.value.session ?: return
        if (session.isReadOnly || password.isBlank()) return
        idleCheckpointJob?.cancel()
        viewModelScope.launch {
            persistenceMutex.withLock {
                val active = _uiState.value.session ?: return@withLock
                if (sessionReleased) return@withLock
                _uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                workingCopyCoordinator.enablePasswordSealing(active.sessionId, password)
                // Turning protection on changes the file even without an edit: the origin is behind.
                val snapshot = editTracker.recordEdit()
                workingCopyCoordinator.saveToOrigin(active)
                    .onSuccess { savedModifiedMillis ->
                        originBaselineModifiedMillis = savedModifiedMillis
                        editTracker.markOriginSaved(snapshot)
                        val refreshedSecurity = securityInspector.inspectSecurity(active.workingFilePath)
                        _uiState.update { current -> current.copy(securityState = refreshedSecurity) }
                        publishPersistenceState()
                        _sideEffects.trySend(EditorSideEffect.ShowEncryptedToast)
                    }
                    .onFailure { err ->
                        publishPersistenceState()
                        _sideEffects.trySend(
                            EditorSideEffect.ShowError(err.message ?: "Failed to save the encrypted document"),
                        )
                    }
            }
        }
    }

    /**
     * Signs the saved document. The signature is added to the package after the engine's save and
     * written to the origin as is: another engine save would drop it again (as any later edit,
     * which invalidates the signature, does).
     */
    private fun signCurrentSessionWithX509(signerCommonName: String) {
        val session = _uiState.value.session ?: return
        if (session.isReadOnly) return
        idleCheckpointJob?.cancel()
        viewModelScope.launch {
            persistenceMutex.withLock {
                val active = _uiState.value.session ?: return@withLock
                if (sessionReleased) return@withLock
                val snapshot = editTracker.snapshot()
                workingCopyCoordinator.checkpointWorkingCopy(active).onFailure { err ->
                    _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Signing failed"))
                    return@withLock
                }
                editTracker.markCheckpointed(snapshot)
                securityInspector.signDocumentArchive(
                    workingFilePath = active.workingFilePath,
                    signerCommonName = signerCommonName,
                ).onSuccess { updatedSecurity ->
                    _uiState.update { current ->
                        current.copy(
                            session = current.session?.copy(signatureState = updatedSecurity.signatureState),
                            securityState = updatedSecurity,
                        )
                    }
                    // The package changed after the checkpoint: the origin is behind until written.
                    val signedSnapshot = editTracker.recordEdit()
                    editTracker.markCheckpointed(signedSnapshot)
                    _uiState.update { it.copy(syncStatus = SyncBadgeState.SYNCING) }
                    workingCopyCoordinator.writeWorkingCopyToOrigin(active)
                        .onSuccess { savedModifiedMillis ->
                            originBaselineModifiedMillis = savedModifiedMillis
                            editTracker.markOriginSaved(signedSnapshot)
                            _sideEffects.trySend(EditorSideEffect.ShowSignedToast)
                        }
                        .onFailure { err ->
                            _sideEffects.trySend(
                                EditorSideEffect.ShowError(err.message ?: "Failed to save the signed document"),
                            )
                        }
                    publishPersistenceState()
                }.onFailure { err ->
                    _sideEffects.trySend(EditorSideEffect.ShowError(err.message ?: "Signing failed"))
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
            state.impressDrawState.slideshow.isActive -> {
                onIntent(EditorIntent.StopSlideshow)
            }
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
            state.calcState.isFormulaEditing -> {
                onIntent(EditorIntent.CancelFormulaEdit)
            }
            state.isInPlaceOleActive -> {
                exitActiveOleObject()
            }
            state.selectionOverlay.textSelectionRects.isNotEmpty() ||
                state.selectionOverlay.cellSelectionArea != null ||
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
                            cellSelectionArea = null,
                            cellAutoFillArea = null,
                            graphicSelection = null,
                        ),
                    )
                }
            }
            else -> closeDocumentFromBack()
        }
    }

    /**
     * Final Back: writes unsaved edits to the origin and closes the session. A failed write keeps the
     * document open (nothing is lost) and tells the user; a second Back without newer edits then
     * leaves anyway, keeping the working copy as a recoverable journal instead of discarding it.
     */
    private fun closeDocumentFromBack() {
        idleCheckpointJob?.cancel()
        viewModelScope.launch {
            val closeResult = persistenceMutex.withLock {
                val session = _uiState.value.session
                if (session == null || sessionReleased) return@withLock Result.success(Unit)
                val snapshot = editTracker.snapshot()
                // Read-only sessions only carry "unsaved" state when recovered; they keep it as a journal.
                val unsaved = editTracker.hasUnsavedOriginChanges
                val flush = unsaved && !session.isReadOnly && failedExitFlushSequence != snapshot
                if (unsaved && !flush && !session.isReadOnly) {
                    // Leaving after a failed save: make sure in-memory edits reach the recoverable working copy.
                    workingCopyCoordinator.checkpointWorkingCopy(session)
                }
                workingCopyCoordinator.flushAndCloseSession(
                    session = session,
                    flushToOrigin = flush,
                    hasUnsavedChanges = unsaved,
                )
                    .onSuccess {
                        sessionReleased = true
                        failedExitFlushSequence = null
                        if (flush) editTracker.markOriginSaved(snapshot)
                    }
                    .onFailure { failedExitFlushSequence = snapshot }
            }
            closeResult
                .onSuccess { _sideEffects.trySend(EditorSideEffect.FinishDocumentActivity) }
                .onFailure { err ->
                    _uiState.update { it.copy(syncStatus = SyncBadgeState.MODIFIED_LOCAL) }
                    _sideEffects.trySend(
                        EditorSideEffect.ShowError(
                            "Could not save to the original file (${err.message ?: "unknown error"}). " +
                                "Press Back again to close and keep your changes for recovery.",
                        ),
                    )
                    if (editTracker.hasUncheckpointedEdits) scheduleIdleCheckpoint()
                }
        }
    }

    private fun openUri(uri: DocumentUri, password: String?) {
        currentUri = uri
        callbackCollectorJob?.cancel()
        idleCheckpointJob?.cancel()
        editTracker.reset(workingCopyAheadOfOrigin = false)
        sessionReleased = false
        failedExitFlushSequence = null
        _uiState.update { it.copy(loadingPhase = EditorUiState.LoadingPhase.Initializing) }

        viewModelScope.launch {
            workingCopyCoordinator.acquireAndOpenSession(uri, password = password)
                .onSuccess { acquired ->
                    originBaselineModifiedMillis = acquired.originBaselineModifiedMillis
                    editTracker.reset(workingCopyAheadOfOrigin = acquired.recoveredFromCrash)
                    val session = acquired.session.copy(isModified = acquired.recoveredFromCrash)
                    val security = securityInspector.inspectSecurity(session.workingFilePath)
                    val macros = securityInspector.scanStarBasicMacros(session.workingFilePath)
                    val enrichedSession = session.copy(signatureState = security.signatureState)
                    _uiState.update {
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
                        _sideEffects.trySend(EditorSideEffect.ShowRecoveryBanner(enrichedSession.displayName))
                    }
                    subscribeToLokCallbacks(enrichedSession)
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            loadingPhase = if (error is DocumentPasswordRequiredException) {
                                // The engine asks while loading, before any session exists to carry
                                // a callback; the prompt re-opens with the password (SubmitPassword).
                                EditorUiState.LoadingPhase.PasswordPrompt(
                                    isToModify = error.isToModify,
                                    wrongPassword = error.wrongPassword,
                                )
                            } else {
                                EditorUiState.LoadingPhase.FatalError(
                                    reason = error.message ?: "Unknown document error",
                                )
                            },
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
                            val isChart = event.context == EditingContext.EMBEDDED_CHART
                            val oleActive = isChart || event.context == EditingContext.EMBEDDED_MATH
                            _uiState.update { current ->
                                current.copy(
                                    activeContext = event.context,
                                    isInPlaceOleActive = oleActive,
                                    calcState = current.calcState.copy(activeChartEditing = isChart),
                                )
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
                                val cell = event.overlay.cellCursor
                                val nextCalc = if (cell != null) {
                                    current.calcState.copy(
                                        activeAddressLabel = cell.addressLabel.ifBlank { current.calcState.activeAddressLabel },
                                        engineFormulaText = cell.formulaText,
                                        formulaInputText = if (current.calcState.isFormulaEditing) {
                                            current.calcState.formulaInputText
                                        } else {
                                            cell.formulaText
                                        },
                                    )
                                } else {
                                    current.calcState
                                }
                                current.copy(
                                    selectionOverlay = event.overlay,
                                    searchBarState = nextSearch,
                                    calcState = nextCalc,
                                )
                            }
                        }
                        is LokCallbackEvent.CalcFormulaOrAddressChanged -> {
                            _uiState.update { current ->
                                val curCalc = current.calcState
                                val nextEngineFormula = event.formulaText ?: curCalc.engineFormulaText
                                current.copy(
                                    calcState = curCalc.copy(
                                        activeAddressLabel = event.addressLabel ?: curCalc.activeAddressLabel,
                                        engineFormulaText = nextEngineFormula,
                                        formulaInputText = if (curCalc.isFormulaEditing) {
                                            curCalc.formulaInputText
                                        } else {
                                            nextEngineFormula
                                        },
                                    ),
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
                // LOK clears ModifiedStatus after every working-copy checkpoint, while the origin may
                // still lack those edits. Origin dirtiness comes from editTracker, never from this flag.
                publishPersistenceState()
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

        if (command == UnoCommand.CALC_AUTO_FILTER) {
            _uiState.update { current ->
                current.copy(calcState = current.calcState.copy(isAutoFilterActive = boolVal))
            }
            return
        }

        if (command == UnoCommand.CALC_FREEZE_PANES) {
            _uiState.update { current ->
                current.copy(
                    calcState = current.calcState.copy(
                        isFrozenPanes = boolVal,
                        frozenColumnCount = if (boolVal) current.calcState.frozenColumnCount else 0,
                        frozenRowCount = if (boolVal) current.calcState.frozenRowCount else 0,
                    ),
                )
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
        ".uno:PreviousTrackedChange",
        ".uno:GoToCell",
        ".uno:Cancel",
        ".uno:FunctionDialog",
        ".uno:DataSort",
        ".uno:DataFilterStandardFilter",
        ".uno:DataDataPilotRun",
        ".uno:ConditionalFormatDialog",
        ".uno:ColorScaleFormatDialog",
        ".uno:DataBarFormatDialog",
        ".uno:ConditionalFormatManagerDialog",
        ".uno:Validation",
        ".uno:DiagramType",
        ".uno:DataRanges",
        ".uno:FormatChartArea",
        ".uno:FreezePanes",
        ".uno:FreezePanesFirstRow",
        ".uno:FreezePanesFirstColumn",
        ".uno:SlideMasterPage",
        ".uno:NormalMultiPaneGUI",
        ".uno:NotesMode",
        ".uno:CustomAnimation",
        ".uno:SlideChangeWindow",
        ".uno:Presentation",
        ".uno:ToggleObjectBezierMode",
        ".uno:TransformDialog",
        ".uno:ChangeFont",
        ".uno:ChangeFontSize",
        ".uno:ChangeDistance",
        ".uno:ChangeAlignment",
        ".uno:Signature",
        ".uno:MacroDialog",
        ".uno:PrintDefault",
        ".uno:SearchDialog",
        ".uno:HyperlinkDialog",
        ".uno:SaveAs",
        ".uno:ZoomPlus",
        ".uno:ZoomMinus",
        ".uno:Zoom100Percent" -> false
        else -> true
    }

    private fun handleDesktopShortcut(command: UnoCommand) {
        val session = _uiState.value.session ?: return
        when (command) {
            UnoCommand.SAVE -> saveCurrentSessionToOrigin()
            UnoCommand.PRINT_DEFAULT -> prepareAndLaunchPrintJob()
            UnoCommand.SEARCH_DIALOG -> {
                _uiState.update { current ->
                    val existing = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = existing.copy(isReplaceExpanded = false))
                }
            }
            UnoCommand.EXECUTE_SEARCH -> {
                _uiState.update { current ->
                    val existing = current.searchBarState ?: SearchBarState()
                    current.copy(searchBarState = existing.copy(isReplaceExpanded = true))
                }
            }
            UnoCommand.IMPRESS_PRESENTATION -> {
                if (session.family == DocumentFamily.IMPRESS) {
                    onIntent(EditorIntent.StartSlideshow)
                }
            }
            UnoCommand.DESIGNER_DIALOG -> {
                _uiState.update { current ->
                    val nextDeck = if (current.activeInspectorSheet == InspectorDeckType.STYLES) {
                        null
                    } else {
                        InspectorDeckType.STYLES
                    }
                    current.copy(activeInspectorSheet = nextDeck)
                }
            }
            UnoCommand.INSERT_ANNOTATION -> {
                _uiState.update { current ->
                    current.copy(activeInspectorSheet = InspectorDeckType.COMMENTS)
                }
            }
            else -> Unit
        }
    }

    private fun insertDroppedTextAt(text: String, xTwip: Twip, yTwip: Twip) {
        val session = _uiState.value.session ?: return
        val normalized = text.trim()
        if (session.isReadOnly || normalized.isEmpty()) return
        viewModelScope.launch {
            lokEngineGateway.postTouchEvent(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                action = LokEngineGateway.TouchAction.DOWN,
                xTwip = xTwip,
                yTwip = yTwip,
            )
            lokEngineGateway.postTouchEvent(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                action = LokEngineGateway.TouchAction.UP,
                xTwip = xTwip,
                yTwip = yTwip,
            )
            lokEngineGateway.postImeExtTextInput(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                phase = LokEngineGateway.ImeCompositionPhase.COMPOSING,
                text = normalized,
            )
            lokEngineGateway.postImeExtTextInput(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                phase = LokEngineGateway.ImeCompositionPhase.COMMITTED,
                text = normalized,
            )
            _sideEffects.trySend(EditorSideEffect.ShowDroppedTextToast)
        }
        markModifiedAndScheduleCheckpoint()
    }

    /**
     * Calc: the long press puts the cell cursor down and the drag extends a cell range, exactly like a
     * mouse drag. Text documents: the long press selects the word under the finger and the drag moves
     * the selection's end while its start stays anchored.
     */
    private fun handleLongPressDrag(intent: EditorIntent.SendDocumentLongPressDrag) {
        val session = _uiState.value.session ?: return
        val isCalc = session.family == DocumentFamily.CALC
        val x = intent.xTwip
        val y = intent.yTwip
        when (intent.phase) {
            LongPressDragPhase.START -> {
                longPressDragPoint = x to y
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.DOWN, x, y) }
                } else {
                    enqueuePointer { postClick(session, x, y, clickCount = 2) }
                }
            }
            LongPressDragPhase.MOVE -> {
                if (longPressDragPoint == null) return
                longPressDragPoint = x to y
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.MOVE, x, y) }
                } else {
                    enqueuePointer {
                        lokEngineGateway.setTextSelection(
                            session.sessionId,
                            session.primaryViewId,
                            LokEngineGateway.TextSelectionType.END,
                            x,
                            y,
                        )
                    }
                }
            }
            LongPressDragPhase.END, LongPressDragPhase.CANCEL -> {
                val last = longPressDragPoint ?: return
                longPressDragPoint = null
                // A cancelled gesture still releases the native mouse button, at the last point it reached.
                val (upX, upY) = if (intent.phase == LongPressDragPhase.END) x to y else last
                if (isCalc) {
                    enqueuePointer { postPointer(session, LokEngineGateway.TouchAction.UP, upX, upY) }
                }
            }
        }
    }

    /**
     * Text and cell-range handles move one end of the selection through LOK `setTextSelection`, so the
     * other end stays anchored even when the dragged end crosses it. Shape handles use LOK
     * `setGraphicSelection` (grab on DOWN, drop on UP). The Calc autofill handle is a plain mouse drag.
     */
    private fun dragSelectionHandle(intent: EditorIntent.DragSelectionHandle) {
        val session = _uiState.value.session ?: return
        val handle = intent.handle
        val action = intent.action
        val x = intent.xTwip
        val y = intent.yTwip
        val isGraphicHandle = handle.name.startsWith("GRAPHIC_")
        when {
            handle == SelectionHandleKind.CELL_AUTO_FILL -> {
                enqueuePointer { postPointer(session, action, x, y) }
            }
            isGraphicHandle -> {
                val type = when (action) {
                    LokEngineGateway.TouchAction.DOWN -> LokEngineGateway.GraphicSelectionType.START
                    LokEngineGateway.TouchAction.UP -> LokEngineGateway.GraphicSelectionType.END
                    LokEngineGateway.TouchAction.MOVE -> null
                }
                if (type != null) {
                    enqueuePointer {
                        lokEngineGateway.setGraphicSelection(session.sessionId, session.primaryViewId, type, x, y)
                    }
                }
            }
            action != LokEngineGateway.TouchAction.DOWN -> {
                val type = when (handle) {
                    SelectionHandleKind.START, SelectionHandleKind.CELL_RANGE_TOP_LEFT ->
                        LokEngineGateway.TextSelectionType.START
                    else -> LokEngineGateway.TextSelectionType.END
                }
                enqueuePointer {
                    lokEngineGateway.setTextSelection(session.sessionId, session.primaryViewId, type, x, y)
                }
            }
        }
        if ((handle == SelectionHandleKind.CELL_AUTO_FILL || isGraphicHandle) &&
            action == LokEngineGateway.TouchAction.UP &&
            !session.isReadOnly
        ) {
            markModifiedAndScheduleCheckpoint()
        }
    }

    private suspend fun postPointer(
        session: DocumentSession,
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
    ) {
        lokEngineGateway.postTouchEvent(
            sessionId = session.sessionId,
            viewId = session.primaryViewId,
            action = action,
            xTwip = xTwip,
            yTwip = yTwip,
        )
    }

    private fun insertDroppedImageAt(
        imageUri: DocumentUri,
        xTwip: Twip,
        yTwip: Twip,
        onSourceReleased: () -> Unit,
    ) {
        val releaseSource = onceOnly(onSourceReleased)
        val session = _uiState.value.session
        if (session == null || session.isReadOnly) {
            releaseSource()
            return
        }
        viewModelScope.launch {
            val stagedResult = try {
                workingCopyCoordinator.stageComparisonFile(imageUri)
            } finally {
                // The copy is done (or failed): the source grant is no longer needed.
                releaseSource()
            }
            stagedResult
                .onSuccess { staged ->
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.DOWN,
                        xTwip = xTwip,
                        yTwip = yTwip,
                    )
                    lokEngineGateway.postTouchEvent(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        action = LokEngineGateway.TouchAction.UP,
                        xTwip = xTwip,
                        yTwip = yTwip,
                    )
                    lokEngineGateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.INSERT_GRAPHIC,
                        args = mapOf("FileName" to UnoArgValue.Str("file://${staged.localFilePath}")),
                    )
                    markModifiedAndScheduleCheckpoint()
                    _sideEffects.trySend(EditorSideEffect.ShowDroppedImageToast(staged.displayName))
                }
                .onFailure { err ->
                    _sideEffects.trySend(
                        EditorSideEffect.ShowError(err.message ?: "Failed to insert dropped image"),
                    )
                }
        }.invokeOnCompletion { releaseSource() }
    }

    private fun onceOnly(action: () -> Unit): () -> Unit {
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        return { if (done.compareAndSet(false, true)) action() }
    }

    private fun exitActiveOleObject() {
        _uiState.value.session?.let { session ->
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
                isInPlaceOleActive = false,
                calcState = current.calcState.copy(activeChartEditing = false),
            )
        }
    }

    private data class FreezeUpdate(
        val command: UnoCommand,
        val frozen: Boolean,
        val cols: Int,
        val rows: Int,
    )

    override fun onCleared() {
        idleCheckpointJob?.cancel()
        releaseSessionOnTeardown()
        super.onCleared()
    }

    /**
     * Hands the session to the coordinator's process-scoped release instead of blocking the main
     * thread with `runBlocking` (ANR risk). Unsaved edits keep the journal recoverable.
     */
    internal fun releaseSessionOnTeardown() {
        val session = _uiState.value.session ?: return
        if (sessionReleased) return
        sessionReleased = true
        workingCopyCoordinator.releaseSessionInBackground(
            session = session,
            checkpointPendingEdits = editTracker.hasUncheckpointedEdits,
            hasUnsavedChanges = editTracker.hasUnsavedOriginChanges,
        )
    }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 15_000L
    }
}
