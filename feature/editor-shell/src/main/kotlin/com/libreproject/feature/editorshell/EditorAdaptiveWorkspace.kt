package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.feature.suite.GraphicSelectionContextualBar
import com.libreproject.feature.suite.InPlaceOleContextualBar
import com.libreproject.feature.suite.InspectorCommonActions
import com.libreproject.feature.suite.InspectorCommonState
import com.libreproject.feature.suite.calc.CalcInspectorDecks
import com.libreproject.feature.suite.draw.ImpressDrawInspectorDecks
import com.libreproject.feature.suite.impress.ImpressSlideSorterPanel
import com.libreproject.feature.suite.writer.ContentControlBar
import com.libreproject.feature.suite.writer.WriterFindReplaceBar
import com.libreproject.feature.suite.writer.WriterInspectorDecks

/**
 * The ready document: read-only notice, the tablet ribbon (Calc toolbar + formula bar / formatting
 * strip; [showRibbon] folds the strips away but keeps the formula bar), the
 * in-place OLE and search bars, then slide sorter, canvas and docked inspector side by side. On
 * narrower windows the inspector opens as a bottom sheet instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EditorAdaptiveWorkspace(
    uiState: EditorUiState,
    session: DocumentSession,
    isCompact: Boolean,
    isExpanded: Boolean,
    onIntent: (EditorIntent) -> Unit,
    onZoomStep: (Int) -> Unit,
    onRequestCompareDocument: () -> Unit,
    onRequestEditAsCopy: () -> Unit,
    onOpenFunctionWizard: (formulaCursor: Int) -> Unit,
    showRibbon: Boolean = true,
    renderPartImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap?,
    canvasSlot: @Composable (DocumentSession) -> Unit,
) {
    val isCalc = session.family == DocumentFamily.CALC
    val isImpressOrDraw = session.family == DocumentFamily.IMPRESS || session.family == DocumentFamily.DRAW
    val isMath = session.family == DocumentFamily.MATH
    val slideAspectRatio = session.documentSizeTwips.let { size ->
        if (size.isEmpty) 16f / 9f else size.width.value.toFloat() / size.height.value.toFloat()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        EditorLayout.readOnlyReason(session, uiState.isOriginWritable, uiState.isViewMode)?.let { reason ->
            ReadOnlyNotice(
                reason = reason,
                engineFailure = uiState.engineFailure,
                isExporting = uiState.isExporting,
                onRequestEditAsCopy = onRequestEditAsCopy,
                onStartEditing = { onIntent(EditorIntent.SetViewMode(enabled = false)) },
            )
        }
        // The desktop menu bar lives in the Scaffold top bar (EditorScreen); below it, on tablets,
        // the family ribbon, which folds away when the window is condensed or the user collapses it.
        if (!isCompact) {
            if (isCalc) {
                // Chart editing swaps the strip for the chart bar, which must stay reachable.
                if (showRibbon || uiState.calcState.activeChartEditing) {
                    CalcToolbarSlot(uiState, session, onIntent)
                    HorizontalDivider()
                }
                CalcFormulaBarSlot(
                    uiState = uiState,
                    session = session,
                    isCompact = false,
                    isExpanded = isExpanded,
                    onIntent = onIntent,
                    onOpenFunctionWizard = onOpenFunctionWizard,
                )
                HorizontalDivider()
            } else if (isImpressOrDraw && showRibbon) {
                DrawToolbarSlot(uiState, session, onIntent)
                HorizontalDivider()
            } else if (!isMath && !session.isReadOnly && showRibbon) {
                WriterToolbarSlot(uiState, session, onIntent)
                HorizontalDivider()
            }
        }

        // These bars come and go with the selection. During a mouse press they stay as they were: one
        // appearing would push the page down under the pointer, which the drag takes for a movement.
        val barsAtPress = remember { arrayOf(uiState) }
        if (!uiState.isMousePressed) barsAtPress[0] = uiState
        val bars = barsAtPress[0]
        val fillableControl = bars.contentControl?.takeUnless { session.isReadOnly }
        if (fillableControl != null) {
            ContentControlBar(
                control = fillableControl,
                onFill = { input -> onIntent(EditorIntent.FillContentControl(fillableControl, input)) },
            )
            HorizontalDivider()
        }

        val showInPlaceOleBar = (!isMath && bars.activeContext == EditingContext.EMBEDDED_MATH) ||
            (!isCalc && bars.activeContext == EditingContext.EMBEDDED_CHART) ||
            // Forms are often laid out in a table: one bar at a time leaves a phone room for the page.
            (fillableControl == null && bars.activeContext == EditingContext.WRITER_TABLE)
        if (showInPlaceOleBar) {
            InPlaceOleContextualBar(
                editingContext = bars.activeContext,
                starMathState = uiState.starMathState,
                isReadOnly = session.isReadOnly,
                onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                onMathMarkupChange = { onIntent(EditorIntent.UpdateStarMathMarkup(it)) },
                onInsertMathSymbol = { onIntent(EditorIntent.InsertStarMathSymbol(it)) },
                onApplyMathMarkup = { onIntent(EditorIntent.CommitStarMathMarkup(it)) },
                onExitOleEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
                onMathCursorChange = { onIntent(EditorIntent.UpdateStarMathCursor(it)) },
            )
            HorizontalDivider()
        }

        val showGraphicRotateBar = !isImpressOrDraw &&
            !isMath &&
            !session.isReadOnly &&
            !showInPlaceOleBar &&
            !bars.isInPlaceOleActive &&
            bars.selectionOverlay.graphicSelection != null
        if (showGraphicRotateBar) {
            GraphicSelectionContextualBar(
                isRotateMode = uiState.isGraphicRotateMode,
                isReadOnly = session.isReadOnly,
                onToggleRotateMode = { onIntent(EditorIntent.ToggleObjectRotateMode) },
            )
            HorizontalDivider()
        }

        uiState.searchBarState?.let { searchState ->
            WriterFindReplaceBar(
                state = searchState,
                isReadOnly = session.isReadOnly,
                onQueryChange = { onIntent(EditorIntent.UpdateSearchQuery(it)) },
                onReplaceQueryChange = { onIntent(EditorIntent.UpdateReplaceQuery(it)) },
                onToggleReplaceExpanded = { onIntent(EditorIntent.ToggleReplaceExpanded) },
                onToggleMatchCase = { onIntent(EditorIntent.ToggleSearchMatchCase) },
                onToggleRegex = { onIntent(EditorIntent.ToggleSearchRegex) },
                onFindPrevious = { onIntent(EditorIntent.ExecuteSearch(backward = true)) },
                onFindNext = { onIntent(EditorIntent.ExecuteSearch(backward = false)) },
                onReplaceCurrent = { onIntent(EditorIntent.ExecuteReplace(replaceAll = false)) },
                onReplaceAll = { onIntent(EditorIntent.ExecuteReplace(replaceAll = true)) },
                onClose = { onIntent(EditorIntent.ToggleSearchBar) },
            )
            HorizontalDivider()
        }

        Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (isImpressOrDraw && !isCompact) {
                // The same Set until the selection or the slides change, so cursor moves skip the sorter.
                val selectedSlideHashes = uiState.impressDrawState.selectedSlideHashes
                val selectedSlideIndices = remember(selectedSlideHashes, session.parts) {
                    uiState.impressDrawState.selectedSlideIndices(session.parts)
                }
                ImpressSlideSorterPanel(
                    family = session.family,
                    parts = session.parts,
                    currentPartIndex = session.currentPartIndex,
                    selectedSlideIndices = selectedSlideIndices,
                    viewMode = uiState.impressDrawState.viewMode,
                    isExpanded = isExpanded,
                    isReadOnly = session.isReadOnly,
                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                    onToggleSelectSlide = { idx -> onIntent(EditorIntent.ToggleSlideSelection(idx)) },
                    onAddSlide = { onIntent(EditorIntent.AddSlide) },
                    onDuplicateSlide = { idx -> onIntent(EditorIntent.DuplicateSlide(idx)) },
                    onDeleteSlide = { idx -> onIntent(EditorIntent.DeleteSlide(idx)) },
                    onMoveSlide = { from, to -> onIntent(EditorIntent.MoveSlide(from, to)) },
                    onToggleHideSlide = { idx -> onIntent(EditorIntent.ToggleHideSlide(idx)) },
                    onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                    onDuplicateSelectedSlides = { onIntent(EditorIntent.DuplicateSelectedSlides) },
                    onToggleHideSelectedSlides = { onIntent(EditorIntent.ToggleHideSelectedSlides) },
                    onDeleteSelectedSlides = { onIntent(EditorIntent.DeleteSelectedSlides) },
                    onClearSlideSelection = { onIntent(EditorIntent.ClearSlideSelection) },
                    slideAspectRatio = slideAspectRatio,
                    loadSlideThumbnail = renderPartImage,
                    thumbnailRevisions = uiState.impressDrawState.thumbnailRevisions,
                )
                VerticalDivider()
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds(),
            ) {
                canvasSlot(session)
            }
            if (isExpanded && uiState.activeInspectorSheet != null) {
                VerticalDivider()
                EditorInspectorDeckContent(
                    activeDeck = uiState.activeInspectorSheet,
                    uiState = uiState,
                    session = session,
                    showZoomControls = false,
                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                    onGoToChange = { id -> onIntent(EditorIntent.GoToTrackedChange(id)) },
                    onGoToHeading = { onIntent(EditorIntent.GoToHeading(it)) },
                    onIntent = onIntent,
                    onZoomStep = onZoomStep,
                    onRequestCompareDocument = onRequestCompareDocument,
                    modifier = Modifier
                        .width(340.dp)
                        .fillMaxHeight(),
                )
            }
        }
    }

    if (!isExpanded && uiState.activeInspectorSheet != null) {
        ModalBottomSheet(
            onDismissRequest = { onIntent(EditorIntent.ToggleInspectorDeck(null)) },
        ) {
            EditorInspectorDeckContent(
                activeDeck = uiState.activeInspectorSheet,
                uiState = uiState,
                session = session,
                showZoomControls = isCompact,
                onSelectPart = { idx ->
                    onIntent(EditorIntent.SelectPart(idx))
                    onIntent(EditorIntent.ToggleInspectorDeck(null))
                },
                // The sheet covers the page the change is on.
                onGoToChange = { id ->
                    onIntent(EditorIntent.GoToTrackedChange(id))
                    onIntent(EditorIntent.ToggleInspectorDeck(null))
                },
                onGoToHeading = { heading ->
                    onIntent(EditorIntent.GoToHeading(heading))
                    onIntent(EditorIntent.ToggleInspectorDeck(null))
                },
                onIntent = onIntent,
                onZoomStep = onZoomStep,
                onRequestCompareDocument = onRequestCompareDocument,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = LibreSpacing.lg),
            )
        }
    }
}

/** The family's inspector decks; [onSelectPart], [onGoToChange] and [onGoToHeading] differ between the docked panel and the sheet. */
@Composable
private fun EditorInspectorDeckContent(
    activeDeck: InspectorDeckType,
    uiState: EditorUiState,
    session: DocumentSession,
    showZoomControls: Boolean,
    onSelectPart: (Int) -> Unit,
    onGoToChange: (Long) -> Unit,
    onGoToHeading: (DocumentHeading) -> Unit,
    onIntent: (EditorIntent) -> Unit,
    onZoomStep: (Int) -> Unit,
    onRequestCompareDocument: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val common = InspectorCommonState(
        activeDeck = activeDeck,
        session = session,
        zoomPercent = uiState.zoomPercent,
        showZoomControls = showZoomControls,
        activeSidebarJsDialog = uiState.activeSidebarJsDialog,
        comments = uiState.comments,
        selectedCommentId = uiState.selectedCommentId,
        styleNames = uiState.styleNames,
    )
    val actions = remember(onIntent, onZoomStep, onSelectPart) {
        InspectorCommonActions(
            onSelectDeck = { onIntent(EditorIntent.SelectInspectorDeck(it)) },
            onZoomStep = onZoomStep,
            onSelectPart = onSelectPart,
            onExecuteUno = { command, args -> onIntent(EditorIntent.ExecuteUno(command, args)) },
            onJsDialogAction = { dialogId, widgetId, widgetType, action, data ->
                onIntent(EditorIntent.DispatchJsDialogEvent(dialogId, widgetId, action, data, widgetType))
            },
            onAddComment = { onIntent(EditorIntent.AddComment(it)) },
            onReplyComment = { parentId, text -> onIntent(EditorIntent.ReplyToComment(parentId, text)) },
            onResolveComment = { onIntent(EditorIntent.ResolveComment(it)) },
            onDeleteComment = { onIntent(EditorIntent.DeleteComment(it)) },
        )
    }
    when (session.family) {
        DocumentFamily.CALC -> CalcInspectorDecks(
            common = common,
            actions = actions,
            calcState = uiState.calcState,
            onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
            modifier = modifier,
        )
        DocumentFamily.IMPRESS, DocumentFamily.DRAW -> ImpressDrawInspectorDecks(
            common = common,
            actions = actions,
            impressDrawState = uiState.impressDrawState,
            onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
            onAddDrawLayer = { onIntent(EditorIntent.AddDrawLayer(it)) },
            onSelectDrawLayer = { onIntent(EditorIntent.SelectDrawLayer(it)) },
            onToggleDrawLayerVisibility = { onIntent(EditorIntent.ToggleDrawLayerVisibility(it)) },
            modifier = modifier,
        )
        else -> WriterInspectorDecks(
            common = common,
            actions = actions,
            trackChangesState = uiState.trackChangesState,
            onSettleChange = { id, accept -> onIntent(EditorIntent.SettleTrackedChange(id, accept)) },
            onGoToChange = onGoToChange,
            outline = uiState.outline,
            onGoToHeading = onGoToHeading,
            onRefreshOutline = { onIntent(EditorIntent.RefreshOutline) },
            onRequestCompareDocument = onRequestCompareDocument,
            modifier = modifier,
        )
    }
}

/**
 * Why the document cannot be edited, with a one-tap Edit-as-Copy CTA when the origin is read-only.
 * An engine that failed to start ([engineFailure]) shows its error on request, to copy and report.
 */
@Composable
private fun ReadOnlyNotice(
    reason: EditorLayout.ReadOnlyReason,
    engineFailure: String?,
    isExporting: Boolean,
    onRequestEditAsCopy: () -> Unit,
    onStartEditing: () -> Unit,
) {
    val shownFailure = engineFailure?.takeIf { reason == EditorLayout.ReadOnlyReason.PREVIEW_ENGINE }
    var showsFailure by rememberSaveable { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = LibreSpacing.md, vertical = LibreSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                Text(
                    text = stringResource(
                        when (reason) {
                            EditorLayout.ReadOnlyReason.VIEW_MODE -> R.string.editor_view_mode_notice
                            EditorLayout.ReadOnlyReason.PREVIEW_ENGINE ->
                                if (shownFailure != null) {
                                    R.string.editor_read_only_engine_failed
                                } else {
                                    R.string.editor_read_only_preview_engine
                                }
                            EditorLayout.ReadOnlyReason.ORIGIN_NOT_WRITABLE -> R.string.editor_read_only_origin
                            EditorLayout.ReadOnlyReason.DOCUMENT_PROTECTED -> R.string.editor_read_only_document
                        },
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.weight(1f),
                )
                if (reason == EditorLayout.ReadOnlyReason.VIEW_MODE) {
                    FilledTonalButton(onClick = onStartEditing) {
                        Text(text = stringResource(R.string.editor_view_mode_edit))
                    }
                } else if (reason != EditorLayout.ReadOnlyReason.PREVIEW_ENGINE) {
                    FilledTonalButton(
                        onClick = onRequestEditAsCopy,
                        enabled = !isExporting,
                    ) {
                        Text(text = stringResource(R.string.editor_read_only_edit_copy))
                    }
                }
                if (shownFailure != null) {
                    TextButton(onClick = { showsFailure = !showsFailure }) {
                        Text(
                            text = stringResource(
                                if (showsFailure) R.string.editor_engine_failure_hide else R.string.editor_engine_failure_show,
                            ),
                        )
                    }
                }
            }
            if (shownFailure != null && showsFailure) {
                SelectionContainer(
                    modifier = Modifier
                        .heightIn(max = ENGINE_FAILURE_MAX_HEIGHT)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = shownFailure,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
        }
    }
}

/** Keeps the document in view while the error is open; a longer one scrolls. */
private val ENGINE_FAILURE_MAX_HEIGHT = 120.dp
