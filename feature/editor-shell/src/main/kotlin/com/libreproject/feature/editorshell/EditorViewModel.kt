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
import com.libreproject.core.model.UnoDialogPolicy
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
    private val sessionController = EditorSessionController(
        host = host,
        persistence = persistence,
        workingCopyCoordinator = workingCopyCoordinator,
        securityInspector = securityInspector,
        onCurrentCellReported = { calc.onCurrentCellReported() },
    )

    private val markModified: () -> Unit = persistence::markModifiedAndScheduleCheckpoint
    private val canvas = EditorCanvasInputHandler(host, markModified)
    private val writer = EditorWriterHandler(host, markModified, workingCopyCoordinator)
    private val calc = EditorCalcHandler(host, markModified)
    private val presentation = EditorPresentationHandler(host, markModified, workingCopyCoordinator)
    private val services = EditorDocumentServicesHandler(
        host = host,
        persistence = persistence,
        workingCopyCoordinator = workingCopyCoordinator,
        compareWithDocument = writer::compareWithSecondaryDocument,
        reloadOriginDocument = sessionController::reloadDocument,
    )

    init {
        viewModelScope.launch {
            val families = runCatching { customFontCatalog.familyNames() }.getOrDefault(emptyList())
            _uiState.update { it.copy(customFontFamilies = families) }
        }
    }

    /**
     * The whole slide/page [partIndex] as an image about [widthPx] wide; null if unavailable.
     * [purpose] sets its engine priority: slideshow stage ahead of thumbnails.
     */
    internal suspend fun renderPartImage(
        partIndex: Int,
        widthPx: Int,
        purpose: PartImageRenderer.Purpose = PartImageRenderer.Purpose.SLIDESHOW,
    ): ImageBitmap? {
        val session = _uiState.value.session ?: return null
        return try {
            PartImageRenderer.render(lokEngineGateway, session, partIndex, widthPx, purpose)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    fun onIntent(intent: EditorIntent) {
        val state = _uiState.value
        if ((state.isClosing || state.loadingPhase == EditorUiState.LoadingPhase.Closed) &&
            intent !is EditorIntent.OpenDocument
        ) {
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
            EditorIntent.OpenReadOnlyWithoutModifyPassword -> sessionController.openReadOnlyWithoutModifyPassword()
            is EditorIntent.SaveEditableCopyAndOpen -> {
                persistence.saveEditableCopyAndOpen(intent.format, intent.targetUri, sessionController::reloadDocument)
            }
            is EditorIntent.ExecuteUno -> executeUno(intent)
            is EditorIntent.SelectPart -> {
                val session = _uiState.value.session ?: return
                host.launchEngine {
                    lokEngineGateway.selectPart(session.sessionId, intent.partIndex).getOrThrow()
                }
            }
            is EditorIntent.UpdateZoomMilli -> {
                _uiState.update { it.copy(zoomPercent = (intent.zoomMilli / 10).coerceIn(25, 400)) }
            }
            EditorIntent.MarkDocumentModified -> {
                calc.onCanvasTyped()
                persistence.markModifiedAndScheduleCheckpoint()
            }
            EditorIntent.SaveToOrigin -> persistence.saveToOrigin()
            is EditorIntent.SaveAsDocument -> {
                persistence.saveAs(intent.format, intent.targetUri, sessionController::reloadDocument)
            }
            is EditorIntent.ExportDocument -> persistence.export(intent.format, intent.targetUri)
            EditorIntent.OnAppBackgrounded -> persistence.checkpointNow()
            is EditorIntent.ToggleInspectorDeck -> {
                _uiState.update { current ->
                    val requested = normalizeInspectorDeck(intent.deck, current.session?.family)
                    val next = if (current.activeInspectorSheet == requested) null else requested
                    current.copy(activeInspectorSheet = next)
                }
            }
            is EditorIntent.SelectInspectorDeck -> {
                _uiState.update { current ->
                    current.copy(activeInspectorSheet = normalizeInspectorDeck(intent.deck, current.session?.family))
                }
            }
            EditorIntent.ExitInPlaceOle -> exitActiveOleObject()
            EditorIntent.ToggleObjectRotateMode -> toggleObjectRotateMode()
            is EditorIntent.HandleDesktopShortcut -> handleDesktopShortcut(intent.command)
            is EditorIntent.DispatchJsDialogEvent -> dispatchJsDialogEvent(intent)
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
        if (session.isReadOnly && !isReadOnlyAllowedUnoCommand(intent.command)) {
            return
        }
        // The bundled engine has no layout for desktop dialogs / sidebar decks (UnoDialogPolicy):
        // say so instead of sending a command that cannot work.
        if (UnoDialogPolicy.opensUnbundledDialog(intent.command, intent.args)) {
            _sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_dialog_unavailable))
            return
        }
        host.launchEngine {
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

    private fun dispatchJsDialogEvent(intent: EditorIntent.DispatchJsDialogEvent) {
        val session = _uiState.value.session ?: return
        val isCloseAction = intent.action.equals("close", ignoreCase = true) ||
            intent.widgetId.equals("cancel", ignoreCase = true) ||
            intent.widgetId.equals("close", ignoreCase = true)
        if (session.isReadOnly && !isCloseAction) {
            return
        }
        host.launchEngine {
            lokEngineGateway.sendJsDialogAction(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                dialogId = intent.dialogId,
                widgetId = intent.widgetId,
                action = intent.action,
                data = intent.data,
                widgetType = intent.widgetType,
            )
        }
    }

    private fun dismissJsDialog(dialogId: String) {
        val session = _uiState.value.session
        if (session != null) {
            host.launchEngine {
                lokEngineGateway.sendJsDialogAction(
                    sessionId = session.sessionId,
                    viewId = session.primaryViewId,
                    dialogId = dialogId,
                    widgetId = "cancel",
                    action = "close",
                    widgetType = "dialog",
                )
            }
        }
        _uiState.update { current ->
            current.copy(
                activePopupJsDialog = current.activePopupJsDialog?.takeUnless { it.dialogId == dialogId },
                activeModalJsDialog = current.activeModalJsDialog?.takeUnless { it.dialogId == dialogId },
            )
        }
    }

    private fun normalizeInspectorDeck(
        deck: InspectorDeckType?,
        family: DocumentFamily?,
    ): InspectorDeckType? {
        return if (deck == InspectorDeckType.TRACK_CHANGES && family?.supportsTrackedChanges == false) {
            InspectorDeckType.PROPERTIES
        } else {
            deck
        }
    }

    /**
     * ARCHITECTURE.md Section 6.3 deterministic BackHandler priority chain:
     * 1. Slideshow -> 2. Popup/Modal JSDialog -> 3. Inspector Sheet -> 4. Search Bar -> 5. In-place OLE
     * -> 6. Active text/graphic selection -> 7. Close Session.
     */
    private fun handleBackPriorityChain() {
        val state = _uiState.value
        when {
            state.impressDrawState.slideshow.isActive -> {
                onIntent(EditorIntent.StopSlideshow)
            }
            state.activePopupJsDialog != null -> {
                dismissJsDialog(state.activePopupJsDialog.dialogId)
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
                    host.launchEngine { lokEngineGateway.pressEscape(session) }
                }
                _uiState.update { current ->
                    current.copy(
                        isGraphicRotateMode = false,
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
            else -> {
                sessionController.cancelPendingOpen()
                persistence.closeDocumentFromBack()
            }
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

    private fun toggleObjectRotateMode() {
        val session = _uiState.value.session ?: return
        if (session.isReadOnly) return
        val nextRotate = !_uiState.value.isGraphicRotateMode
        host.launchEngine {
            lokEngineGateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = UnoCommand.TOGGLE_OBJECT_ROTATE_MODE,
            )
        }
        _uiState.update { current ->
            val graphic = current.selectionOverlay.graphicSelection
            current.copy(
                isGraphicRotateMode = nextRotate,
                selectionOverlay = if (graphic != null) {
                    current.selectionOverlay.copy(
                        graphicSelection = graphic.copy(isRotateMode = nextRotate),
                    )
                } else {
                    current.selectionOverlay
                },
            )
        }
    }

    private fun exitActiveOleObject() {
        _uiState.value.session?.let { session ->
            host.launchEngine { lokEngineGateway.pressEscape(session) }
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

        /** Pure viewing, copying, navigation and search commands allowed on read-only sessions. */
        private val READ_ONLY_ALLOWED_UNO_COMMANDS: Set<String> = setOf(
            ".uno:Copy",
            ".uno:SelectAll",
            ".uno:PageUp",
            ".uno:PageDown",
            ".uno:ExecuteSearch",
            ".uno:ShowTrackedChanges",
            ".uno:NextTrackedChange",
            ".uno:PreviousTrackedChange",
            ".uno:GoToCell",
            ".uno:Cancel",
            ".uno:FreezePanesColumn",
            ".uno:FreezePanesRow",
            ".uno:SlideMasterPage",
            ".uno:NormalMultiPaneGUI",
            ".uno:NotesMode",
            ".uno:Presentation",
            ".uno:PrintDefault",
            ".uno:ZoomPlus",
            ".uno:ZoomMinus",
            ".uno:Zoom100Percent",
            ".uno:ControlCodes",
            ".uno:Ruler",
            ".uno:ToggleSheetGrid",
        )

        /**
         * Commands that only read, navigate or toggle a view mode: running them does not modify the
         * document. (Dialog commands never get this far: `executeUno` refuses them.)
         */
        private val NON_MUTATING_UNO_COMMANDS: Set<String> = READ_ONLY_ALLOWED_UNO_COMMANDS + setOf(
            ".uno:Save",
            ".uno:ToggleObjectBezierMode",
            ".uno:ToggleObjectRotateMode",
        )

        private fun isReadOnlyAllowedUnoCommand(command: UnoCommand): Boolean =
            command.command in READ_ONLY_ALLOWED_UNO_COMMANDS

        private fun isMutatingUnoCommand(command: UnoCommand): Boolean =
            command.command !in NON_MUTATING_UNO_COMMANDS
    }
}
