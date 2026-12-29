package com.libreproject.feature.editorshell

import androidx.compose.runtime.Composable
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.WriterFormattingBar
import com.libreproject.feature.suite.calc.CalcFormulaBar
import com.libreproject.feature.suite.calc.CalcToolbarStrip
import com.libreproject.feature.suite.draw.DrawShapeToolbarStrip

/*
 * The toolbars of each document family, wired to the editor. Tablets show them above the canvas
 * (EditorAdaptiveWorkspace), phones on the keyboard (EditorBottomChrome); when each one shows is
 * decided there, because the two differ on purpose.
 */

@Composable
internal fun WriterToolbarSlot(uiState: EditorUiState, session: DocumentSession, onIntent: (EditorIntent) -> Unit) {
    WriterFormattingBar(
        formattingState = uiState.formattingState,
        hasTextSelection = uiState.selectionOverlay.hasTextSelection,
        isReadOnly = session.isReadOnly,
        onExecuteUno = { command, args -> onIntent(EditorIntent.ExecuteUno(command, args)) },
        customFontFamilies = uiState.customFontFamilies,
    )
}

@Composable
internal fun CalcToolbarSlot(uiState: EditorUiState, session: DocumentSession, onIntent: (EditorIntent) -> Unit) {
    CalcToolbarStrip(
        formattingState = uiState.formattingState,
        calcState = uiState.calcState,
        isReadOnly = session.isReadOnly,
        onExecuteUno = { command, args -> onIntent(EditorIntent.ExecuteUno(command, args)) },
        onSelectFreezeMode = { onIntent(EditorIntent.ToggleCalcFreezePanes(it)) },
        onExitChartEditing = { onIntent(EditorIntent.ExitInPlaceOle) },
        customFontFamilies = uiState.customFontFamilies,
    )
}

@Composable
internal fun CalcFormulaBarSlot(
    uiState: EditorUiState,
    session: DocumentSession,
    isCompact: Boolean,
    isExpanded: Boolean,
    onIntent: (EditorIntent) -> Unit,
    onOpenFunctionWizard: (formulaCursor: Int) -> Unit,
) {
    CalcFormulaBar(
        calcState = uiState.calcState,
        isCompact = isCompact,
        isExpanded = isExpanded,
        isReadOnly = session.isReadOnly,
        onFormulaInputChange = { text, cursor -> onIntent(EditorIntent.UpdateFormulaInput(text, cursor)) },
        onFormulaCursorChange = { onIntent(EditorIntent.MoveFormulaCursor(it)) },
        onCommitFormula = { onIntent(EditorIntent.CommitFormulaBarText(it)) },
        onCancelFormula = { onIntent(EditorIntent.CancelFormulaEdit) },
        onNavigateAddress = { onIntent(EditorIntent.NavigateToCellAddress(it)) },
        onOpenFunctionWizard = onOpenFunctionWizard,
        onAutoSum = { onIntent(EditorIntent.ExecuteUno(UnoCommand.CALC_AUTO_SUM)) },
    )
}

@Composable
internal fun DrawToolbarSlot(uiState: EditorUiState, session: DocumentSession, onIntent: (EditorIntent) -> Unit) {
    DrawShapeToolbarStrip(
        family = session.family,
        formattingState = uiState.formattingState,
        impressDrawState = uiState.impressDrawState,
        isReadOnly = session.isReadOnly,
        onExecuteUno = { command, args -> onIntent(EditorIntent.ExecuteUno(command, args)) },
        onToggleBezierMode = { onIntent(EditorIntent.ToggleBezierMode) },
        onToggleMasterView = { onIntent(EditorIntent.ToggleMasterView) },
        onStartSlideshow = { onIntent(EditorIntent.StartSlideshow) },
        isGraphicRotateMode = uiState.isGraphicRotateMode,
        canFormatText = uiState.selectionOverlay.hasTextFormatTarget,
        onToggleRotateMode = { onIntent(EditorIntent.ToggleObjectRotateMode) },
    )
}
