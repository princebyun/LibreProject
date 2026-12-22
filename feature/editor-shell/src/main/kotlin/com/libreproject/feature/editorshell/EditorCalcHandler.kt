package com.libreproject.feature.editorshell

import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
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
) : EditorDomainHandler(host, markModified) {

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
                        ),
                    )
                }
            }
            is EditorIntent.ResizeCalcHeader -> resizeHeader(intent)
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
                navigateToCellAddress(rangeAddress)
            }
            EditorIntent.SelectAllCalcCells -> {
                val session = uiState.value.session ?: return
                postUno(session, UnoCommand.SELECT_ALL)
            }
            is EditorIntent.ToggleCalcFreezePanes -> toggleFreezePanes(intent.mode)
            is EditorIntent.AddCalcSheet -> {
                val session = editableSession() ?: return
                if (intent.name.isBlank()) return
                editUno(
                    UnoCommand.CALC_INSERT_SHEET,
                    mapOf(
                        "Name" to UnoArgValue.Str(intent.name.trim()),
                        "Index" to UnoArgValue.Int32(session.parts.size + 1),
                    ),
                )
            }
            is EditorIntent.RenameCalcSheet -> {
                if (intent.newName.isBlank()) return
                editUno(
                    UnoCommand.CALC_RENAME_SHEET,
                    mapOf(
                        "Name" to UnoArgValue.Str(intent.newName.trim()),
                        "Index" to UnoArgValue.Int32(intent.partIndex + 1),
                    ),
                )
            }
            is EditorIntent.DuplicateCalcSheet -> {
                editUnoOnPart(
                    intent.partIndex,
                    UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                    placeSheetBeforeArgs(beforeIndex = intent.partIndex + 1, copy = true),
                )
            }
            is EditorIntent.MoveCalcSheet -> {
                if (intent.fromIndex == intent.toIndex) return
                editUnoOnPart(
                    intent.fromIndex,
                    UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                    // The moved sheet still occupies its old place while the engine counts, so
                    // moving right means "before the sheet after the target".
                    placeSheetBeforeArgs(
                        beforeIndex = if (intent.toIndex > intent.fromIndex) intent.toIndex + 1 else intent.toIndex,
                        copy = false,
                    ),
                )
            }
            is EditorIntent.SetCalcSheetTabColor -> {
                val rgbInt = intent.colorHex?.trim()?.removePrefix("#")?.toIntOrNull(16) ?: -1
                editUnoOnPart(
                    intent.partIndex,
                    UnoCommand.CALC_SET_TAB_BG_COLOR,
                    mapOf("TabBgColor" to UnoArgValue.Int32(rgbInt)),
                )
            }
            is EditorIntent.ToggleCalcSheetProtection -> {
                val session = editableSession() ?: return
                val targetPart = session.parts.getOrNull(intent.partIndex) ?: return
                editUnoOnPart(
                    intent.partIndex,
                    UnoCommand.CALC_PROTECT_SHEET,
                    mapOf("Protect" to UnoArgValue.Bool(!targetPart.isProtected)),
                )
            }
            is EditorIntent.DeleteCalcSheet -> {
                val session = editableSession() ?: return
                if (session.parts.size <= 1) return
                editUno(
                    UnoCommand.CALC_DELETE_SHEET,
                    mapOf("Index" to UnoArgValue.Int32(intent.partIndex + 1)),
                )
            }
        }
    }

    private inline fun updateCalc(crossinline transform: (CalcSpreadsheetState) -> CalcSpreadsheetState) {
        uiState.update { current -> current.copy(calcState = transform(current.calcState)) }
    }

    /** The first keystroke of an edit pins the cell it belongs to. */
    /**
     * `.uno:Move` arguments that put the current sheet before the 0-based [beforeIndex] of the same
     * document (past the last sheet appends). Without `UseCurrentDocument` the engine takes an empty
     * `DocName` for "a new document": a move would then remove the sheet from this one.
     */
    private fun placeSheetBeforeArgs(beforeIndex: Int, copy: Boolean): Map<String, UnoArgValue> = mapOf(
        "UseCurrentDocument" to UnoArgValue.Bool(true),
        "Index" to UnoArgValue.Int32(beforeIndex + 1),
        "Copy" to UnoArgValue.Bool(copy),
    )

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
                val otherSheet = target.partIndex != session.currentPartIndex
                if (otherSheet) gateway.selectPart(session.sessionId, target.partIndex).getOrThrow()
                if (otherSheet || target.addressLabel != calc.activeAddressLabel) {
                    gateway.postUnoCommand(
                        sessionId = session.sessionId,
                        viewId = session.primaryViewId,
                        command = UnoCommand.CALC_GO_TO_CELL,
                        args = mapOf("ToPoint" to UnoArgValue.Str(target.addressLabel)),
                    )
                }
            }
            gateway.postUnoCommand(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                command = UnoCommand.CALC_ENTER_STRING,
                args = mapOf("StringName" to UnoArgValue.Str(formula)),
            )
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
        val session = uiState.value.session ?: return
        val target = address.trim()
        if (target.isEmpty()) return
        postUno(session, UnoCommand.CALC_GO_TO_CELL, mapOf("ToPoint" to UnoArgValue.Str(target)))
        updateCalc { calc ->
            val updatedNamed = if (target in calc.namedRanges) {
                calc.namedRanges
            } else {
                (listOf(target) + calc.namedRanges).take(12)
            }
            calc.copy(activeAddressLabel = target, namedRanges = updatedNamed)
        }
    }

    private fun resizeHeader(intent: EditorIntent.ResizeCalcHeader) {
        val session = editableSession() ?: return
        val sizeTwips = intent.newSizeTwips.value
        val hundredthsMm = CalcSpreadsheetState.twipsToHundredthsMm(sizeTwips)
        updateCalc { calc ->
            when (intent.axis) {
                CalcHeaderAxis.COLUMN -> calc.copy(columnWidthsTwips = calc.columnWidthsTwips + (intent.index to sizeTwips))
                CalcHeaderAxis.ROW -> calc.copy(rowHeightsTwips = calc.rowHeightsTwips + (intent.index to sizeTwips))
            }
        }
        val (command, args) = when (intent.axis) {
            CalcHeaderAxis.COLUMN -> UnoCommand.CALC_COLUMN_WIDTH to mapOf(
                "Column" to UnoArgValue.Int32(intent.index + 1),
                "Width" to UnoArgValue.UnsignedInt32(hundredthsMm),
            )
            CalcHeaderAxis.ROW -> UnoCommand.CALC_ROW_HEIGHT to mapOf(
                "Row" to UnoArgValue.Int32(intent.index + 1),
                "RowHeight" to UnoArgValue.UnsignedInt32(hundredthsMm),
            )
        }
        postUno(session, command, args)
        markModified()
    }

    private fun toggleFreezePanes(mode: CalcFreezeMode) {
        val session = uiState.value.session ?: return
        val wasFrozen = uiState.value.calcState.isFrozenPanes
        val cursor = uiState.value.selectionOverlay.cellCursor

        // `.uno:FreezePanes` is a toggle in LibreOffice Calc: sending it while unfrozen would
        // turn freeze ON, and sending it once while already frozen would unfreeze instead of moving.
        if (mode == CalcFreezeMode.UNFREEZE) {
            if (!wasFrozen) return
            postUno(session, UnoCommand.CALC_FREEZE_PANES)
            updateCalc { it.copy(isFrozenPanes = false, frozenColumnCount = 0, frozenRowCount = 0) }
            return
        }

        val (commands, cols, rows) = when (mode) {
            CalcFreezeMode.AT_CURSOR -> Triple(
                if (wasFrozen) {
                    listOf(UnoCommand.CALC_FREEZE_PANES, UnoCommand.CALC_FREEZE_PANES)
                } else {
                    listOf(UnoCommand.CALC_FREEZE_PANES)
                },
                (cursor?.column ?: 0).coerceAtLeast(0),
                (cursor?.row ?: 1).coerceAtLeast(1),
            )
            CalcFreezeMode.FIRST_ROW -> Triple(
                listOf(UnoCommand.CALC_FREEZE_PANES_FIRST_ROW),
                0,
                1,
            )
            CalcFreezeMode.FIRST_COLUMN -> Triple(
                listOf(UnoCommand.CALC_FREEZE_PANES_FIRST_COLUMN),
                1,
                0,
            )
            CalcFreezeMode.UNFREEZE -> return
        }

        launchEngine {
            for (command in commands) {
                gateway.postUnoCommand(
                    sessionId = session.sessionId,
                    viewId = session.primaryViewId,
                    command = command,
                )
            }
        }
        updateCalc {
            it.copy(
                isFrozenPanes = true,
                frozenColumnCount = cols,
                frozenRowCount = rows,
            )
        }
    }
}
