package com.libreproject.feature.editorshell

import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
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
                updateCalc { it.copy(formulaInputText = intent.text, isFormulaEditing = true) }
            }
            is EditorIntent.CommitFormulaBarText -> commitFormula(intent.formula)
            EditorIntent.CancelFormulaEdit -> cancelFormulaEdit()
            is EditorIntent.NavigateToCellAddress -> navigateToCellAddress(intent.address)
            is EditorIntent.InsertCalcFunctionTemplate -> {
                updateCalc { calc ->
                    calc.copy(
                        formulaInputText = insertFunctionIntoFormula(
                            currentFormula = calc.formulaInputText,
                            functionName = intent.functionName,
                        ),
                        isFormulaEditing = true,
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
                val session = uiState.value.session ?: return
                if (session.isReadOnly || intent.name.isBlank()) return
                postUno(
                    session,
                    UnoCommand.CALC_INSERT_SHEET,
                    mapOf(
                        "Name" to UnoArgValue.Str(intent.name.trim()),
                        "Index" to UnoArgValue.Int32(session.parts.size + 1),
                    ),
                )
                markModified()
            }
            is EditorIntent.RenameCalcSheet -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly || intent.newName.isBlank()) return
                postUno(
                    session,
                    UnoCommand.CALC_RENAME_SHEET,
                    mapOf(
                        "Name" to UnoArgValue.Str(intent.newName.trim()),
                        "Index" to UnoArgValue.Int32(intent.partIndex + 1),
                    ),
                )
                markModified()
            }
            is EditorIntent.DuplicateCalcSheet -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly) return
                postUnoOnPart(
                    session,
                    intent.partIndex,
                    UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                    mapOf(
                        "DocName" to UnoArgValue.Str(""),
                        "Index" to UnoArgValue.Int32(intent.partIndex + 2),
                        "Copy" to UnoArgValue.Bool(true),
                    ),
                )
                markModified()
            }
            is EditorIntent.MoveCalcSheet -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly || intent.fromIndex == intent.toIndex) return
                postUnoOnPart(
                    session,
                    intent.fromIndex,
                    UnoCommand.CALC_MOVE_OR_COPY_SHEET,
                    mapOf(
                        "DocName" to UnoArgValue.Str(""),
                        "Index" to UnoArgValue.Int32(intent.toIndex + 1),
                        "Copy" to UnoArgValue.Bool(false),
                    ),
                )
                markModified()
            }
            is EditorIntent.SetCalcSheetTabColor -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly) return
                val rgbInt = intent.colorHex?.trim()?.removePrefix("#")?.toIntOrNull(16) ?: -1
                postUnoOnPart(
                    session,
                    intent.partIndex,
                    UnoCommand.CALC_SET_TAB_BG_COLOR,
                    mapOf("TabBgColor" to UnoArgValue.Int32(rgbInt)),
                )
                markModified()
            }
            is EditorIntent.ToggleCalcSheetProtection -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly) return
                val targetPart = session.parts.getOrNull(intent.partIndex) ?: return
                postUnoOnPart(
                    session,
                    intent.partIndex,
                    UnoCommand.CALC_PROTECT_SHEET,
                    mapOf("Protect" to UnoArgValue.Bool(!targetPart.isProtected)),
                )
                markModified()
            }
            is EditorIntent.DeleteCalcSheet -> {
                val session = uiState.value.session ?: return
                if (session.isReadOnly || session.parts.size <= 1) return
                postUno(
                    session,
                    UnoCommand.CALC_DELETE_SHEET,
                    mapOf("Index" to UnoArgValue.Int32(intent.partIndex + 1)),
                )
                markModified()
            }
        }
    }

    private inline fun updateCalc(crossinline transform: (CalcSpreadsheetState) -> CalcSpreadsheetState) {
        uiState.update { current -> current.copy(calcState = transform(current.calcState)) }
    }

    private fun commitFormula(formula: String) {
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
        postUno(session, UnoCommand.CALC_ENTER_STRING, mapOf("StringName" to UnoArgValue.Str(formula)))
        updateCalc {
            it.copy(
                formulaInputText = formula,
                engineFormulaText = formula,
                isFormulaEditing = false,
            )
        }
        markModified()
    }

    /** Called by Back too: drops the typed text and shows the engine's formula again. */
    fun cancelFormulaEdit() {
        uiState.value.session?.let { session -> postUno(session, UnoCommand.CANCEL) }
        updateCalc { it.copy(formulaInputText = it.engineFormulaText, isFormulaEditing = false) }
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
        val session = uiState.value.session ?: return
        if (session.isReadOnly) return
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
        val cursor = uiState.value.selectionOverlay.cellCursor
        val update = when (mode) {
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
        postUno(session, update.command)
        updateCalc {
            it.copy(
                isFrozenPanes = update.frozen,
                frozenColumnCount = update.cols,
                frozenRowCount = update.rows,
            )
        }
    }

    private data class FreezeUpdate(
        val command: UnoCommand,
        val frozen: Boolean,
        val cols: Int,
        val rows: Int,
    )
}
