package com.libreproject.feature.editorshell

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.data.CustomFontCatalog
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.UnoCommand
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Editor screen state holder. It owns [uiState] and routes every [EditorIntent]: the shell-level
 * ones (open, save, Back, inspector, JSDialog, shortcuts) are handled here, the rest by the domain
 * handler of their [EditorIntent] group. All collaborators share [EditorHost] and run on
 * [viewModelScope].
 */
@HiltViewModel
class EditorViewModel @Inject constructor(
    workingCopyCoordinator: WorkingCopyCoordinator,
    val lokEngineGateway: LokEngineGateway,
    securityInspector: DocumentSecurityInspector,
    private val customFontCatalog: CustomFontCatalog = CustomFontCatalog.NONE,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _sideEffects = Channel<EditorSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<EditorSideEffect> = _sideEffects.receiveAsFlow()

    private val host = EditorHost(viewModelScope, lokEngineGateway, _uiState, _sideEffects)

    private val persistence = EditorPersistence(host, workingCopyCoordinator, securityInspector)
    private val sessionController =
        EditorSessionController(host, persistence, workingCopyCoordinator, securityInspector)

    private val markModified: () -> Unit = persistence::markModifiedAndScheduleCheckpoint
    private val canvas = EditorCanvasInputHandler(host, markModified)
    private val writer = EditorWriterHandler(host, markModified, workingCopyCoordinator)
    private val calc = EditorCalcHandler(host, markModified)
    private val presentation = EditorPresentationHandler(host, markModified)
    private val services = EditorDocumentServicesHandler(
        host = host,
        persistence = persistence,
        workingCopyCoordinator = workingCopyCoordinator,
        compareWithDocument = writer::compareWithSecondaryDocument,
    )

    init {
        viewModelScope.launch {
            val families = runCatching { customFontCatalog.familyNames() }.getOrDefault(emptyList())
            _uiState.update { it.copy(customFontFamilies = families) }
        }
    }

    /** The whole slide/page [partIndex] as an image about [widthPx] wide (slideshow); null if unavailable. */
    suspend fun renderPartImage(partIndex: Int, widthPx: Int): ImageBitmap? {
        val session = _uiState.value.session ?: return null
        return try {
            PartImageRenderer.render(lokEngineGateway, session, partIndex, widthPx)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun onIntent(intent: EditorIntent) {
        if (_uiState.value.isClosing && intent !is EditorIntent.OpenDocument) {
            return
        }
        when (intent) {
            is EditorIntent.Canvas -> canvas.handle(intent)
            is EditorIntent.Writer -> writer.handle(intent)
            is EditorIntent.Calc -> calc.handle(intent)
            is EditorIntent.Presentation -> presentation.handle(intent)
            is EditorIntent.DocumentServices -> services.handle(intent)
            is EditorIntent.OpenDocument -> sessionController.openDocument(intent.uri)
            EditorIntent.RetryOpen -> sessionController.retryOpen()
            is EditorIntent.SubmitPassword -> sessionController.submitPassword(intent.password)
            is EditorIntent.ExecuteUno -> executeUno(intent)
            is EditorIntent.SelectPart -> {
                val session = _uiState.value.session ?: return
                viewModelScope.launch {
                    lokEngineGateway.selectPart(session.sessionId, intent.partIndex)
                }
            }
            is EditorIntent.UpdateZoomMilli -> {
                _uiState.update { it.copy(zoomPercent = (intent.zoomMilli / 10).coerceIn(25, 400)) }
            }
            EditorIntent.MarkDocumentModified -> persistence.markModifiedAndScheduleCheckpoint()
            EditorIntent.SaveToOrigin -> persistence.saveToOrigin()
            is EditorIntent.ExportDocument -> persistence.export(intent.format, intent.targetUri)
            EditorIntent.OnAppBackgrounded -> persistence.checkpointNow()
            is EditorIntent.ToggleInspectorDeck -> {
                _uiState.update { current ->
                    val next = if (current.activeInspectorSheet == intent.deck) null else intent.deck
                    current.copy(activeInspectorSheet = next)
                }
            }
            is EditorIntent.SelectInspectorDeck -> {
                _uiState.update { it.copy(activeInspectorSheet = intent.deck) }
            }
            EditorIntent.ExitInPlaceOle -> exitActiveOleObject()
            is EditorIntent.HandleDesktopShortcut -> handleDesktopShortcut(intent.command)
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
            is EditorIntent.DismissJsDialog -> dismissJsDialog(intent.dialogId)
            EditorIntent.RequestNavigateBack -> handleBackPriorityChain()
        }
    }

    private fun executeUno(intent: EditorIntent.ExecuteUno) {
        if (intent.command == UnoCommand.SAVE) {
            persistence.saveToOrigin()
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
            persistence.markModifiedAndScheduleCheckpoint()
        }
    }

    private fun dismissJsDialog(dialogId: String) {
        val session = _uiState.value.session
        if (session != null) {
            viewModelScope.launch {
                lokEngineGateway.sendJsDialogAction(
                    sessionId = session.sessionId,
                    viewId = session.primaryViewId,
                    dialogId = dialogId,
                    widgetId = "cancel",
                    action = "close",
                )
            }
        }
        _uiState.update { it.copy(activeModalJsDialog = null) }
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
                dismissJsDialog(state.activeModalJsDialog.dialogId)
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
                calc.cancelFormulaEdit()
            }
            state.isInPlaceOleActive -> {
                exitActiveOleObject()
            }
            state.selectionOverlay.textSelectionRects.isNotEmpty() ||
                state.selectionOverlay.cellSelectionArea != null ||
                state.selectionOverlay.graphicSelection != null -> {
                state.session?.let { session ->
                    viewModelScope.launch { lokEngineGateway.pressEscape(session) }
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
            else -> persistence.closeDocumentFromBack()
        }
    }

    private fun handleDesktopShortcut(command: UnoCommand) {
        val session = _uiState.value.session ?: return
        when (command) {
            UnoCommand.SAVE -> persistence.saveToOrigin()
            UnoCommand.PRINT_DEFAULT -> services.prepareAndLaunchPrintJob()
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

    private fun exitActiveOleObject() {
        _uiState.value.session?.let { session ->
            viewModelScope.launch { lokEngineGateway.pressEscape(session) }
        }
        _uiState.update { current ->
            current.copy(
                isInPlaceOleActive = false,
                calcState = current.calcState.copy(activeChartEditing = false),
            )
        }
    }

    override fun onCleared() {
        persistence.cancelIdleCheckpoint()
        releaseSessionOnTeardown()
        super.onCleared()
    }

    /**
     * Hands the session to the coordinator's process-scoped release instead of blocking the main
     * thread with `runBlocking` (ANR risk). Unsaved edits keep the journal recoverable.
     */
    internal fun releaseSessionOnTeardown() {
        persistence.releaseSessionOnTeardown()
    }

    companion object {
        const val AUTO_CHECKPOINT_IDLE_DELAY_MS: Long = 15_000L

        /** Commands that only read, navigate or open a dialog: running them does not modify the document. */
        private val NON_MUTATING_UNO_COMMANDS: Set<String> = setOf(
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
            ".uno:Zoom100Percent",
        )

        private fun isMutatingUnoCommand(command: UnoCommand): Boolean =
            command.command !in NON_MUTATING_UNO_COMMANDS
    }
}
