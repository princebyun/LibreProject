package com.libreproject.feature.editorshell

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.FormulaEditTarget
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.calc.insertFunctionIntoFormula
import kotlinx.coroutines.flow.update

/** Calc formula bar and name box, row/column headers, freeze panes and the sheet tab bar. */
internal class EditorCalcHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    /** The working copy is where the tab colors are read from. */
    private val checkpointSoon: () -> Unit,
) : EditorDomainHandler(host, markModified) {

    private val typingTracker = CellTypingTracker()

    /** The user typed on the canvas, which in Calc edits the current cell inside the engine. */
    fun onCanvasTyped() = typingTracker.onTyped()

    /** The engine reported the current cell's address or text, also after every typed character. */
    fun onCurrentCellReported() {
        val state = uiState.value
        val session = editableSession()?.takeIf { it.family == DocumentFamily.CALC } ?: return
        val address = state.calcState.activeAddressLabel
        val needsTextFormat = typingTracker.needsTextFormat(
            cell = Triple(session.sessionId, session.currentPartIndex, address),
            text = state.calcState.engineFormulaText,
            isCaretVisible = state.selectionOverlay.isCaretVisible,
        )
        if (needsTextFormat && CellTextEntry.isSingleCell(address)) {
            postUno(session, UnoCommand.CALC_NUMBER_FORMAT_VALUE, CellTextEntry.TEXT_FORMAT_ARGS)
        }
    }

    fun handle(intent: EditorIntent.Calc) {
        when (intent) {
            is EditorIntent.UpdateFormulaInput -> {
                val session = editableSession() ?: return
                updateCalc { beginFormulaEdit(it, session).copy(formulaInputText = intent.text) }
            }
            is EditorIntent.CommitFormulaBarText -> commitFormula(intent.formula)
            EditorIntent.CancelFormulaEdit -> cancelFormulaEdit()
            is EditorIntent.NavigateToCellAddress -> navigateToCellAddress(intent.address)
            is EditorIntent.InsertCalcFunctionTemplate -> {
                val session = editableSession() ?: return
                updateCalc { calc ->
                    beginFormulaEdit(calc, session).copy(
                        formulaInputText = insertFunctionIntoFormula(
                            currentFormula = calc.formulaInputText,
                            functionName = intent.functionName,
                            cursor = intent.cursor ?: calc.formulaInputText.length,
                        ),
                    )
                }
            }
            // The engine reports the sizes it settled on; the headers follow those.
            is EditorIntent.ResizeCalcHeader ->
                editUno(EngineCommands.resizeHeader(intent.axis, intent.index, intent.newSizeTwips))
            is EditorIntent.SelectCalcHeader ->
                goToCellAddress(EngineCommands.headerRange(intent.axis, intent.index..intent.index))
            is EditorIntent.RevealHiddenCalcHeaders -> {
                if (editableSession() == null) return
                // The engine shows what is selected.
                goToCellAddress(EngineCommands.headerRange(intent.axis, intent.hidden))
                editUno(if (intent.axis == CalcHeaderAxis.COLUMN) UnoCommand.CALC_SHOW_COLUMNS else UnoCommand.CALC_SHOW_ROWS)
            }
            EditorIntent.SelectAllCalcCells -> {
                val session = uiState.value.session ?: return
                postUno(session, UnoCommand.SELECT_ALL)
            }
            is EditorIntent.ToggleCalcFreezePanes -> freezePanes(intent.mode)
            is EditorIntent.AddCalcSheet -> {
                val session = editableSession() ?: return
                if (intent.name.isBlank()) return
                editUno(EngineCommands.insertSheet(intent.name, index = session.parts.size))
            }
            is EditorIntent.RenameCalcSheet -> {
                if (intent.newName.isBlank()) return
                val oldName = editableSession()?.parts?.getOrNull(intent.partIndex)?.name
                if (editUno(EngineCommands.renameSheet(intent.partIndex, intent.newName))) {
                    // Under both names until the file is read again: the tab changes its name in between.
                    updateCalc { calc ->
                        val color = calc.sheetTabColors[oldName] ?: return@updateCalc calc
                        calc.copy(sheetTabColors = calc.sheetTabColors + (intent.newName.trim() to color))
                    }
                    checkpointSoon()
                }
            }
            is EditorIntent.DuplicateCalcSheet -> {
                // The copy has the color of its sheet.
                if (editUnoOnPart(intent.partIndex, EngineCommands.duplicateSheet(intent.partIndex)) &&
                    uiState.value.calcState.sheetTabColors.isNotEmpty()
                ) {
                    checkpointSoon()
                }
            }
            is EditorIntent.MoveCalcSheet -> {
                if (intent.fromIndex == intent.toIndex) return
                editUnoOnPart(intent.fromIndex, EngineCommands.moveSheet(from = intent.fromIndex, to = intent.toIndex))
            }
            is EditorIntent.SetCalcSheetTabColor -> {
                if (editUnoOnPart(intent.partIndex, EngineCommands.sheetTabColor(intent.colorHex))) checkpointSoon()
            }
            is EditorIntent.UnprotectCalcSheet -> unprotectSheet(intent.partIndex)
            is EditorIntent.DeleteCalcSheet -> {
                val session = editableSession() ?: return
                if (session.parts.size <= 1) return
                editUno(EngineCommands.deleteSheet(intent.partIndex))
            }
        }
    }

    private inline fun updateCalc(crossinline transform: (CalcSpreadsheetState) -> CalcSpreadsheetState) {
        uiState.update { current -> current.copy(calcState = transform(current.calcState)) }
    }

    /** The first keystroke of an edit pins the cell it belongs to. */
    private fun beginFormulaEdit(calc: CalcSpreadsheetState, session: DocumentSession): CalcSpreadsheetState =
        calc.copy(
            isFormulaEditing = true,
            formulaEditTarget = calc.formulaEditTarget.takeIf { calc.isFormulaEditing }
                ?: FormulaEditTarget(session.currentPartIndex, calc.activeAddressLabel),
        )

    /**
     * Writes [formula] into the cell the edit started on. A tap on the grid moves the cursor without
     * ending the edit, and `.uno:EnterString` writes to the cursor cell: go back to the pinned cell first.
     */
    private fun commitFormula(formula: String) {
        val session = editableSession() ?: return
        val calc = uiState.value.calcState
        val target = calc.formulaEditTarget?.takeIf { calc.isFormulaEditing }
        launchEngine {
            if (target != null) {
                val otherSheet = target.partIndex != (host.currentPartIndex() ?: session.currentPartIndex)
                if (otherSheet) host.selectPart(session.sessionId, target.partIndex)
                if (otherSheet || target.addressLabel != calc.activeAddressLabel) {
                    val cell = mapOf("ToPoint" to UnoArgValue.Str(target.addressLabel))
                    gateway.postUnoCall(session, UnoCommand.CALC_GO_TO_CELL, cell)
                }
            }
            val address = target?.addressLabel ?: calc.activeAddressLabel
            if (CellTextEntry.isTextWhenComplete(formula) && CellTextEntry.isSingleCell(address)) {
                gateway.postUnoCall(session, UnoCommand.CALC_NUMBER_FORMAT_VALUE, CellTextEntry.TEXT_FORMAT_ARGS)
            }
            gateway.postUnoCall(session, UnoCommand.CALC_ENTER_STRING, mapOf("StringName" to UnoArgValue.Str(formula)))
        }
        markModified()
        updateCalc {
            it.copy(
                formulaInputText = formula,
                engineFormulaText = formula,
                isFormulaEditing = false,
                formulaEditTarget = null,
            )
        }
    }

    /** Called by Back too: drops the typed text and shows the engine's formula again. */
    fun cancelFormulaEdit() {
        uiState.value.session?.let { session -> postUno(session, UnoCommand.CANCEL) }
        updateCalc { it.copy(formulaInputText = it.engineFormulaText, isFormulaEditing = false, formulaEditTarget = null) }
    }

    /** Jumps to [address] (a cell, range or name) and remembers it in the name box history. */
    private fun navigateToCellAddress(address: String) {
        val target = goToCellAddress(address) ?: return
        updateCalc { calc ->
            if (target in calc.namedRanges) {
                calc
            } else {
                calc.copy(namedRanges = (listOf(target) + calc.namedRanges).take(12))
            }
        }
    }

    /** Selects [address] and returns it trimmed, or `null` when there is nothing to go to. */
    private fun goToCellAddress(address: String): String? {
        val session = uiState.value.session ?: return null
        val target = address.trim().ifEmpty { return null }
        postUno(session, UnoCommand.CALC_GO_TO_CELL, mapOf("ToPoint" to UnoArgValue.Str(target)))
        updateCalc { it.copy(activeAddressLabel = target) }
        return target
    }

    /**
     * Lifts the protection of a sheet that has no password. With one the engine would open its
     * password dialog, so the working copy is asked first; a sheet it does not name (added or
     * renamed since the last checkpoint) only passes when no sheet has a password.
     */
    private fun unprotectSheet(partIndex: Int) {
        val session = editableSession() ?: return
        val sheet = session.parts.getOrNull(partIndex) ?: return
        if (!sheet.isProtected) {
            emitError(R.string.editor_error_sheet_not_protected)
            return
        }
        launchEngine {
            val passwords = workingCopyCoordinator.readSheetPasswords(session.workingFilePath)
            if (passwords == null || (true in passwords.values && passwords[sheet.name] != false)) {
                emitError(R.string.editor_error_sheet_password)
                return@launchEngine
            }
            val current = editableSession()?.takeIf { it.sessionId == session.sessionId } ?: return@launchEngine
            if (current.parts.getOrNull(partIndex)?.name != sheet.name) return@launchEngine
            editUnoOnPart(partIndex, UnoCommand.CALC_PROTECT_SHEET, mapOf("Protect" to UnoArgValue.Bool(false)))
        }
    }

    private fun freezePanes(mode: CalcFreezeMode) {
        val session = uiState.value.session ?: return
        val cursor = uiState.value.selectionOverlay.cellCursor
        val (columns, rows) = when (mode) {
            CalcFreezeMode.AT_CURSOR -> (cursor?.column ?: 0) to (cursor?.row ?: 0)
            CalcFreezeMode.FIRST_ROW -> 0 to 1
            CalcFreezeMode.FIRST_COLUMN -> 1 to 0
            CalcFreezeMode.UNFREEZE -> 0 to 0
        }
        // Nothing lies above or left of A1: there is nothing to freeze there.
        if (mode == CalcFreezeMode.AT_CURSOR && columns == 0 && rows == 0) return

        launchEngine {
            // What is frozen now comes back as `.uno:FreezePanesColumn`/`Row` states.
            for (call in EngineCommands.freezePanes(columns, rows)) gateway.postUnoCall(session, call)
        }
    }
}
