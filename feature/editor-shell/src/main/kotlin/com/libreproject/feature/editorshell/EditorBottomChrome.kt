package com.libreproject.feature.editorshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.SuiteContextualBottomBar
import com.libreproject.feature.suite.WriterFormattingBar
import com.libreproject.feature.suite.calc.CalcFormulaBar
import com.libreproject.feature.suite.calc.CalcSheetTabBar
import com.libreproject.feature.suite.calc.CalcToolbarStrip
import com.libreproject.feature.suite.draw.DrawShapeToolbarStrip
import com.libreproject.feature.suite.impress.ImpressCompactSlidePillBar
import com.libreproject.feature.suite.math.StarMathEditorPanel

/**
 * Everything under the canvas: on phones the formula bar and the family's formatting strip (they sit
 * on the keyboard), the StarMath panel, then the sheet tabs, slide pills or page bar.
 */
@Composable
internal fun EditorBottomChrome(
    uiState: EditorUiState,
    session: DocumentSession,
    isCompact: Boolean,
    onIntent: (EditorIntent) -> Unit,
    onOpenFunctionWizard: (formulaCursor: Int) -> Unit,
    renderPartImage: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap? = { _, _ -> null },
    /** Phones drop the Calc toolbar strip when the keyboard leaves little room; the formula bar stays. */
    showCalcToolbar: Boolean = true,
) {
    val readySession = session.takeIf { uiState.loadingPhase == EditorUiState.LoadingPhase.Ready }
    val isCalc = session.family == DocumentFamily.CALC
    val isImpressOrDraw = session.family == DocumentFamily.IMPRESS || session.family == DocumentFamily.DRAW
    val isMath = session.family == DocumentFamily.MATH
    val slideAspectRatio = session.documentSizeTwips.let { size ->
        if (size.isEmpty) 16f / 9f else size.width.value.toFloat() / size.height.value.toFloat()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            // Above the keyboard when it is open, above the navigation bar otherwise;
            // sideways clear of a landscape navigation bar / cutout.
            .windowInsetsPadding(
                WindowInsets.ime.union(WindowInsets.navigationBars).union(WindowInsets.displayCutout)
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            ),
    ) {
        if (isCompact && readySession != null) {
            if (isCalc) {
                HorizontalDivider()
                CalcFormulaBar(
                    calcState = uiState.calcState,
                    isCompact = true,
                    isExpanded = false,
                    isReadOnly = readySession.isReadOnly,
                    onFormulaInputChange = { onIntent(EditorIntent.UpdateFormulaInput(it)) },
                    onCommitFormula = { onIntent(EditorIntent.CommitFormulaBarText(it)) },
                    onCancelFormula = { onIntent(EditorIntent.CancelFormulaEdit) },
                    onNavigateAddress = { onIntent(EditorIntent.NavigateToCellAddress(it)) },
                    onOpenFunctionWizard = onOpenFunctionWizard,
                    onAutoSum = { onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_AUTO_SUM)) },
                )
                // Chart editing swaps the strip for the chart bar, which must stay reachable.
                if (showCalcToolbar || uiState.calcState.activeChartEditing) {
                    HorizontalDivider()
                    CalcToolbarStrip(
                        formattingState = uiState.formattingState,
                        calcState = uiState.calcState,
                        isReadOnly = readySession.isReadOnly,
                        onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                        onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
                        onExitChartEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
                        customFontFamilies = uiState.customFontFamilies,
                    )
                }
            } else if (isImpressOrDraw && !readySession.isReadOnly) {
                HorizontalDivider()
                DrawShapeToolbarStrip(
                    family = readySession.family,
                    formattingState = uiState.formattingState,
                    impressDrawState = uiState.impressDrawState,
                    isReadOnly = readySession.isReadOnly,
                    onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                    onToggleBezierMode = { onIntent(EditorIntent.ToggleBezierMode) },
                    onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
                    onStartSlideshow = { onIntent(EditorIntent.StartSlideshow) },
                    isGraphicRotateMode = uiState.isGraphicRotateMode,
                    canFormatText = uiState.selectionOverlay.hasTextFormatTarget,
                    onToggleRotateMode = { onIntent(EditorIntent.ToggleObjectRotateMode) },
                )
            } else if (!isMath && !readySession.isReadOnly) {
                HorizontalDivider()
                WriterFormattingBar(
                    formattingState = uiState.formattingState,
                    hasTextSelection = uiState.selectionOverlay.hasTextSelection,
                    isReadOnly = readySession.isReadOnly,
                    onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                    customFontFamilies = uiState.customFontFamilies,
                )
            }
        }
        if (isMath && readySession != null) {
            HorizontalDivider()
            StarMathEditorPanel(
                state = uiState.starMathState,
                isReadOnly = readySession.isReadOnly,
                compactInline = false,
                onMarkupChange = { onIntent(EditorIntent.UpdateStarMathMarkup(it)) },
                onInsertSymbol = { onIntent(EditorIntent.InsertStarMathSymbol(it)) },
                onApplyMarkup = { onIntent(EditorIntent.CommitStarMathMarkup(it)) },
                onExecuteUno = { cmd, args -> onIntent(EditorIntent.ExecuteUno(cmd, args)) },
                onCursorChange = { onIntent(EditorIntent.UpdateStarMathCursor(it)) },
            )
        }
        HorizontalDivider()
        when {
            isCalc -> {
                CalcSheetTabBar(
                    parts = session.parts,
                    currentPartIndex = session.currentPartIndex,
                    isReadOnly = session.isReadOnly,
                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                    onAddSheet = { name -> onIntent(EditorIntent.AddCalcSheet(name)) },
                    onRenameSheet = { idx, newName -> onIntent(EditorIntent.RenameCalcSheet(idx, newName)) },
                    onDuplicateSheet = { idx -> onIntent(EditorIntent.DuplicateCalcSheet(idx)) },
                    onMoveSheet = { from, to -> onIntent(EditorIntent.MoveCalcSheet(from, to)) },
                    onSetTabColor = { idx, hex -> onIntent(EditorIntent.SetCalcSheetTabColor(idx, hex)) },
                    onUnprotectSheet = { idx -> onIntent(EditorIntent.UnprotectCalcSheet(idx)) },
                    onDeleteSheet = { idx -> onIntent(EditorIntent.DeleteCalcSheet(idx)) },
                    // A single cell already shows its value in the formula bar.
                    selectionSummary = uiState.calcState.selectionSummary
                        ?.takeIf { uiState.selectionOverlay.cellSelectionArea != null },
                )
            }
            isImpressOrDraw && isCompact -> {
                val selectedSlideHashes = uiState.impressDrawState.selectedSlideHashes
                val selectedSlideIndices = remember(selectedSlideHashes, session.parts) {
                    uiState.impressDrawState.selectedSlideIndices(session.parts)
                }
                ImpressCompactSlidePillBar(
                    family = session.family,
                    parts = session.parts,
                    currentPartIndex = session.currentPartIndex,
                    selectedSlideIndices = selectedSlideIndices,
                    viewMode = uiState.impressDrawState.viewMode,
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
            }
            else -> {
                SuiteContextualBottomBar(
                    family = session.family,
                    editingContext = uiState.activeContext,
                    parts = session.parts,
                    currentPartIndex = session.currentPartIndex,
                    onSelectPart = { idx -> onIntent(EditorIntent.SelectPart(idx)) },
                    wordCount = uiState.wordCount,
                )
            }
        }
    }
}
