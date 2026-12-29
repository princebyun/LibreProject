package com.libreproject.feature.editorshell

import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.libreproject.core.common.launchReporting
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.CustomFontCatalog
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.UnoCommandPolicy
import com.libreproject.core.model.UnoEffect
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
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
    private val appSettings: AppSettingsSource = AppSettingsSource.DEFAULTS,
    templateStore: TemplateStore = TemplateStore.NONE,
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val _sideEffects = Channel<EditorSideEffect>(Channel.BUFFERED)
    val sideEffects: Flow<EditorSideEffect> = _sideEffects.receiveAsFlow()

    private val host = EditorHost(viewModelScope, lokEngineGateway, _uiState, _sideEffects)

    private val persistence: EditorPersistence = EditorPersistence(
        host = host,
        workingCopyCoordinator = workingCopyCoordinator,
        securityInspector = securityInspector,
        templateStore = templateStore,
        commitPendingFormula = { calc.commitPendingFormulaEdit() },
    )
    private val sessionController = EditorSessionController(
        host = host,
        persistence = persistence,
        workingCopyCoordinator = workingCopyCoordinator,
        securityInspector = securityInspector,
        onCurrentCellReported = { calc.onCurrentCellReported() },
        onSearchFinished = { success -> writer.onSearchFinished(success) },
        onDocumentOpened = ::runAwaitingPickerResults,
        // Unreadable settings must not keep a document from opening.
        prefersViewMode = { suspendRunCatching { appSettings.settings.first().openInReadOnlyMode }.getOrDefault(false) },
        customFontFamilies = { customFontCatalog.familyNames() },
    )

    private val awaitingPickerResults = ArrayDeque<EditorIntent.PickerResult>()

    private val markModified: () -> Unit = persistence::markModifiedAndScheduleCheckpoint
    private val canvas = EditorCanvasInputHandler(
        host = host,
        markModified = markModified,
        commitPendingFormula = { calc.commitPendingFormulaEdit() },
    )
    private val writer = EditorWriterHandler(host, markModified, workingCopyCoordinator)
    private val calc: EditorCalcHandler = EditorCalcHandler(
        host = host,
        markModified = markModified,
        workingCopyCoordinator = workingCopyCoordinator,
        checkpointSoon = { persistence.checkpointSoon() },
        onFormulaDraftChanged = { persistence.onFormulaDraftChanged(it) },
    )
    private val presentation = EditorPresentationHandler(host, markModified)
    private val slideshow = EditorSlideshowHandler(
        host = host,
        markModified = markModified,
        workingCopyCoordinator = workingCopyCoordinator,
        checkpointEdits = persistence::checkpointIfNeeded,
    )
    private val formula = EditorMathHandler(host, markModified)
    private val services = EditorDocumentServicesHandler(
        host = host,
        persistence = persistence,
        workingCopyCoordinator = workingCopyCoordinator,
        compareWithDocument = writer::compareWithSecondaryDocument,
        reloadOriginDocument = sessionController::reloadDocument,
        commitPendingFormula = { calc.commitPendingFormulaEdit() },
    )

    init {
        // Without them the font picker still offers the built-in fonts.
        viewModelScope.launchReporting(onFailure = {}) {
            val families = customFontCatalog.familyNames()
            _uiState.update { it.copy(customFontFamilies = families) }
        }
        viewModelScope.launchReporting(host::reportEngineError) { writer.keepTrackedChangesCurrent() }
        viewModelScope.launchReporting(host::reportEngineError) { writer.readOutlineWhenShown() }
        viewModelScope.launchReporting(host::reportEngineError) { host.readStyleNamesWhenShown() }
        viewModelScope.launchReporting(onFailure = {}) {
            lokEngineGateway.watchdogStalls.collect { stall ->
                _uiState.update { it.copy(isEngineStalled = !stall.recovered) }
            }
        }
        // Without them the defaults stay.
        viewModelScope.launchReporting(onFailure = {}) {
            appSettings.settings.collect { settings ->
                persistence.autoSaveDelayMillis = settings.autoSaveSeconds * 1_000L
                _uiState.update { it.copy(openZoomMilli = settings.openZoomMilli) }
            }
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
        if (state.loadingPhase == EditorUiState.LoadingPhase.Closed &&
            intent !is EditorIntent.OpenDocument
        ) {
            return
        }
        if (state.isClosing && intent !is EditorIntent.OpenDocument && intent != EditorIntent.KeepWaitingForEngine) {
            // Keep tracking edits already in flight so Save As re-exports if any landed mid-export.
            if (intent == EditorIntent.MarkDocumentModified) persistence.recordEditDuringClose()
            return
        }
        if (intent is EditorIntent.PickerResult && state.session == null) {
            awaitingPickerResults += intent
            return
        }
        when (intent) {
            is EditorIntent.Canvas -> {
                // A press beside the open formula closes it, and what was not applied is gone.
                if (state.hasUnappliedEmbeddedFormula) {
                    _uiState.update { it.copy(showPendingFormulaDiscardDialog = true) }
                    return
                }
                canvas.handle(intent)
                persistence.onUnrecordedInput()
            }
            is EditorIntent.Writer -> writer.handle(intent)
            is EditorIntent.Calc -> calc.handle(intent)
            is EditorIntent.Presentation -> presentation.handle(intent)
            is EditorIntent.Slideshow -> slideshow.handle(intent)
            is EditorIntent.Formula -> formula.handle(intent)
            is EditorIntent.DocumentServices -> services.handle(intent)
            is EditorIntent.OpenDocument -> sessionController.openDocument(intent.uri, intent.startsEditing)
            is EditorIntent.SetViewMode -> persistence.setViewMode(intent.enabled)
            EditorIntent.KeepWaitingForEngine -> _uiState.update { it.copy(isEngineStalled = false) }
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
                    if (session.family == DocumentFamily.CALC &&
                        _uiState.value.calcState.isFormulaEditing &&
                        // Going to another sheet for the address the formula waits for.
                        !_uiState.value.calcState.canPickReference &&
                        !calc.commitPendingFormulaEdit()
                    ) {
                        return@launchEngine
                    }
                    host.selectPart(session.sessionId, intent.partIndex)
                    // The pages of a text are one canvas: choosing one only moves the cursor to it.
                    if (session.family == DocumentFamily.WRITER) host.revealCaret()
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
            is EditorIntent.RenameDocument -> persistence.renameDocument(intent.newBaseName, sessionController::onOriginRenamed)
            is EditorIntent.SaveAsDocument -> {
                persistence.saveAs(intent.format, intent.targetUri, sessionController::reloadDocument)
            }
            is EditorIntent.ExportDocument -> persistence.copies.export(intent.format, intent.targetUri)
            is EditorIntent.ChoosePdfOptions -> persistence.copies.choosePdfOptions(intent.options)
            is EditorIntent.ChooseCsvOptions -> persistence.copies.chooseCsvOptions(intent.options)
            is EditorIntent.SaveAsTemplate -> persistence.copies.saveAsTemplate(intent.name)
            is EditorIntent.SharePdf -> persistence.copies.sharePdf(intent.options)
            EditorIntent.ShareDocument -> persistence.copies.shareDocument()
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
            EditorIntent.ExitInPlaceOle -> requestExitActiveOleObject()
            EditorIntent.ConfirmApplyAndExitFormula -> {
                val markup = _uiState.value.starMathState.markupText
                _uiState.update { it.copy(showPendingFormulaDiscardDialog = false) }
                if (markup.isNotBlank()) formula.handle(EditorIntent.CommitStarMathMarkup(markup))
                exitActiveOleObject()
            }
            EditorIntent.DiscardAndExitFormula -> {
                _uiState.update {
                    it.copy(
                        showPendingFormulaDiscardDialog = false,
                        starMathState = it.starMathState.copy(isDirty = false),
                    )
                }
                exitActiveOleObject()
            }
            EditorIntent.DismissFormulaExitDialog -> {
                _uiState.update { it.copy(showPendingFormulaDiscardDialog = false) }
            }
            EditorIntent.ToggleObjectRotateMode -> toggleObjectRotateMode()
            is EditorIntent.HandleDesktopShortcut -> handleDesktopShortcut(intent.command)
            is EditorIntent.DispatchJsDialogEvent -> {
                dispatchJsDialogEvent(intent)
                persistence.onUnrecordedInput()
            }
            is EditorIntent.DismissJsDialog -> dismissJsDialog(intent.dialogId)
            EditorIntent.RequestNavigateBack -> handleBackPriorityChain()
        }
    }

    private fun runAwaitingPickerResults() {
        while (awaitingPickerResults.isNotEmpty()) onIntent(awaitingPickerResults.removeFirst())
    }

    private fun executeUno(intent: EditorIntent.ExecuteUno) {
        if (intent.command == UnoCommand.SAVE) {
            persistence.saveToOrigin()
            return
        }
        val session = _uiState.value.session ?: return
        val rule = UnoCommandPolicy.ruleOf(intent.command)
        if (session.isReadOnly && !rule.allowedReadOnly) {
            return
        }
        // The bundled engine has no layout for desktop dialogs / sidebar decks (UnoCommandPolicy):
        // say so instead of sending a command that cannot work.
        if (UnoCommandPolicy.opensUnbundledDialog(intent.command, intent.args)) {
            _sideEffects.trySend(EditorSideEffect.ShowError(R.string.editor_error_dialog_unavailable))
            return
        }
        host.launchEngine {
            lokEngineGateway.postUnoCall(session, intent.command, intent.args)
        }
        if (rule.effect == UnoEffect.UNDO_REDO) persistence.onUndoOrRedo()
        if (!session.isReadOnly && rule.effect != UnoEffect.NONE) {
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
        val isOffered = when (deck) {
            InspectorDeckType.TRACK_CHANGES -> family?.supportsTrackedChanges != false
            InspectorDeckType.STYLES -> family?.hasStylesPanel != false
            else -> true
        }
        return if (isOffered) deck else InspectorDeckType.PROPERTIES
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
                val pickingSlide = state.impressDrawState.slideshow.isSlidePickerOpen
                onIntent(if (pickingSlide) EditorIntent.ToggleSlideshowPicker else EditorIntent.StopSlideshow)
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
            state.showPendingFormulaDiscardDialog -> {
                _uiState.update { it.copy(showPendingFormulaDiscardDialog = false) }
            }
            state.calcState.isFormulaEditing -> {
                if (state.calcState.formulaInputText != state.calcState.engineFormulaText) {
                    host.launchEngine { calc.commitPendingFormulaEdit() }
                } else {
                    calc.cancelFormulaEdit()
                }
            }
            state.isInPlaceOleActive -> {
                requestExitActiveOleObject()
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
            UnoCommand.DESIGNER_DIALOG -> if (session.family.hasStylesPanel) {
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
            lokEngineGateway.postUnoCall(session, UnoCommand.TOGGLE_OBJECT_ROTATE_MODE)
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

    private val EditorUiState.hasUnappliedEmbeddedFormula: Boolean
        get() = isInPlaceOleActive &&
            activeContext == EditingContext.EMBEDDED_MATH &&
            session?.family != DocumentFamily.MATH &&
            session?.isReadOnly == false &&
            starMathState.isDirty &&
            starMathState.markupText.isNotBlank()

    private fun requestExitActiveOleObject() {
        if (_uiState.value.hasUnappliedEmbeddedFormula) {
            _uiState.update { it.copy(showPendingFormulaDiscardDialog = true) }
        } else {
            exitActiveOleObject()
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
    }
}
