package com.libreproject.feature.editorshell

import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.FormulaEditTarget
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.calc.CalcReferencePicking
import com.libreproject.feature.suite.calc.insertFunctionIntoFormula
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** How long the engine may take to go to a named range. */
private const val GO_TO_NAME_TIMEOUT_MILLIS = 1_500L

/** Calc formula bar and name box, row/column headers, freeze panes and the sheet tab bar. */
internal class EditorCalcHandler(
    host: EditorHost,
    markModified: () -> Unit,
    private val workingCopyCoordinator: WorkingCopyCoordinator,
    /** The working copy is where the tab colors are read from. */
    private val checkpointSoon: () -> Unit,
    /** Reflects uncommitted formula-bar edits in the Modified badge and idle autosave timer. */
    private val onFormulaDraftChanged: (Boolean) -> Unit = {},
) : EditorDomainHandler(host, markModified) {

    private val typingTracker = CellTypingTracker()
    private val formulaCommitMutex = Mutex()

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
                updateCalc {
                    beginFormulaEdit(it, session).copy(
                        formulaInputText = intent.text,
                        formulaCursor = intent.cursor,
                        pickedReferenceStart = null,
                    )
                }
                onFormulaDraftChanged(intent.text != uiState.value.calcState.engineFormulaText)
            }
            is EditorIntent.MoveFormulaCursor -> updateCalc {
                if (it.formulaCursor == intent.cursor) it else it.copy(formulaCursor = intent.cursor, pickedReferenceStart = null)
            }
            is EditorIntent.PickFormulaReference -> pickReference(intent.cell)
            is EditorIntent.CommitFormulaBarText -> launchEngine {
                commitPendingFormulaEdit(overrideFormula = intent.formula)
            }
            EditorIntent.CancelFormulaEdit -> cancelFormulaEdit()
            is EditorIntent.NavigateToCellAddress -> navigateToCellAddress(intent.address)
            is EditorIntent.InsertCalcFunctionTemplate -> {
                val session = editableSession() ?: return
                var updatedText = ""
                updateCalc { calc ->
                    val inserted = insertFunctionIntoFormula(
                        currentFormula = calc.formulaInputText,
                        functionName = intent.functionName,
                        cursor = intent.cursor ?: calc.formulaInputText.length,
                    )
                    updatedText = inserted
                    val cursor = intent.cursor?.takeIf { calc.formulaInputText.startsWith('=') }
                    beginFormulaEdit(calc, session).copy(
                        formulaInputText = inserted,
                        // Behind the bracket, where the first argument goes.
                        formulaCursor = cursor?.let { inserted.length - (calc.formulaInputText.length - it).coerceAtLeast(0) }
                            ?.coerceIn(0, inserted.length) ?: inserted.length,
                        pickedReferenceStart = null,
                    )
                }
                onFormulaDraftChanged(updatedText != uiState.value.calcState.engineFormulaText)
            }
            // The engine reports the sizes it settled on; the headers follow those.
            is EditorIntent.ResizeCalcHeader ->
                editUno(EngineCommands.resizeHeader(intent.axis, intent.index, intent.newSizeTwips))
            is EditorIntent.SelectCalcHeader ->
                selectHeaders(EngineCommands.headerRange(intent.axis, intent.index..intent.index))
            is EditorIntent.RevealHiddenCalcHeaders -> {
                if (editableSession() == null) return
                // The engine shows what is selected.
                selectHeaders(EngineCommands.headerRange(intent.axis, intent.hidden))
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
                if (session.isDelimitedText) {
                    emitError(R.string.editor_error_csv_single_sheet)
                    return
                }
                runAfterFormulaCommit {
                    editUno(EngineCommands.insertSheet(intent.name, index = (editableSession() ?: session).parts.size))
                }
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
                val session = editableSession() ?: return
                if (session.isDelimitedText) {
                    emitError(R.string.editor_error_csv_single_sheet)
                    return
                }
                runAfterFormulaCommit {
                    // The copy has the color of its sheet.
                    if (editUnoOnPart(intent.partIndex, EngineCommands.duplicateSheet(intent.partIndex)) &&
                        uiState.value.calcState.sheetTabColors.isNotEmpty()
                    ) {
                        checkpointSoon()
                    }
                }
            }
            is EditorIntent.MoveCalcSheet -> {
                if (intent.fromIndex == intent.toIndex) return
                runAfterFormulaCommit {
                    editUnoOnPart(intent.fromIndex, EngineCommands.moveSheet(from = intent.fromIndex, to = intent.toIndex))
                }
            }
            is EditorIntent.SetCalcSheetTabColor -> {
                if (editUnoOnPart(intent.partIndex, EngineCommands.sheetTabColor(intent.colorHex))) checkpointSoon()
            }
            is EditorIntent.UnprotectCalcSheet -> unprotectSheet(intent.partIndex)
            is EditorIntent.HideCalcSheet -> runAfterFormulaCommit {
                val session = editableSession() ?: return@runAfterFormulaCommit
                // One sheet has to stay.
                if (session.parts.count { it.isVisible } > 1) editUnoOnPart(intent.partIndex, UnoCommand.CALC_HIDE_SHEET)
            }
            is EditorIntent.ShowCalcSheet -> runAfterFormulaCommit {
                val sheet = editableSession()?.parts?.getOrNull(intent.partIndex) ?: return@runAfterFormulaCommit
                if (!sheet.isVisible) editUno(EngineCommands.showSheet(sheet.name))
            }
            is EditorIntent.DeleteCalcSheet -> {
                val session = editableSession() ?: return
                if (session.parts.size <= 1) return
                runAfterFormulaCommit {
                    val active = editableSession() ?: return@runAfterFormulaCommit
                    if (active.parts.size <= 1) return@runAfterFormulaCommit
                    editUno(EngineCommands.deleteSheet(intent.partIndex))
                }
            }
        }
    }

    private fun runAfterFormulaCommit(action: () -> Unit) {
        if (!uiState.value.calcState.isFormulaEditing) {
            action()
            return
        }
        launchEngine {
            if (!commitPendingFormulaEdit()) return@launchEngine
            action()
        }
    }

    private inline fun updateCalc(crossinline transform: (CalcSpreadsheetState) -> CalcSpreadsheetState) {
        uiState.update { current -> current.copy(calcState = transform(current.calcState)) }
    }

    private fun pickReference(cell: CalcCell) {
        val session = editableSession() ?: return
        val calc = uiState.value.calcState
        if (!calc.canPickReference) return
        val target = calc.formulaEditTarget ?: return
        val sheet = session.parts.getOrNull(session.currentPartIndex)
        val isOtherSheet = if (target.partHash.isNotEmpty()) {
            sheet?.hash != target.partHash
        } else {
            session.currentPartIndex != target.partIndex
        }
        val picked = CalcReferencePicking.pick(
            formula = calc.formulaInputText,
            cursor = calc.formulaCursor,
            pickedStart = calc.pickedReferenceStart,
            address = CalcSpreadsheetState.columnIndexToLabel(cell.column) + (cell.row + 1),
            sheetName = sheet?.name?.takeIf { isOtherSheet },
        )
        updateCalc {
            it.copy(
                formulaInputText = picked.formula,
                formulaCursor = picked.cursor,
                pickedReferenceStart = picked.pickedStart,
            )
        }
        onFormulaDraftChanged(picked.formula != calc.engineFormulaText)
    }

    /** The first keystroke of an edit pins the cell and sheet hash it belongs to. */
    private fun beginFormulaEdit(calc: CalcSpreadsheetState, session: DocumentSession): CalcSpreadsheetState =
        calc.copy(
            isFormulaEditing = true,
            formulaEditTarget = calc.formulaEditTarget.takeIf { calc.isFormulaEditing }
                ?: FormulaEditTarget(
                    partIndex = session.currentPartIndex,
                    addressLabel = calc.activeAddressLabel,
                    partHash = session.parts.getOrNull(session.currentPartIndex)?.hash.orEmpty(),
                ),
        )

    /**
     * Commits any pending formula-bar edit to its pinned cell and waits until the engine call completes.
     * Returns `true` when nothing needed writing or the commit succeeded; returns `false` (after showing
     * an error) if the target sheet disappeared or the engine write failed so saves stop cleanly.
     */
    suspend fun commitPendingFormulaEdit(overrideFormula: String? = null): Boolean = formulaCommitMutex.withLock {
        val session = editableSession() ?: return@withLock true
        if (session.family != DocumentFamily.CALC) return@withLock true
        val calc = uiState.value.calcState
        if (overrideFormula == null && !calc.isFormulaEditing) return@withLock true

        val formula = overrideFormula ?: calc.formulaInputText
        // On another cell by now, the text the engine reports is that cell's.
        val isOnTarget = calc.formulaEditTarget?.takeIf { calc.isFormulaEditing }
            ?.let { it.partIndex == session.currentPartIndex && it.addressLabel == calc.activeAddressLabel } ?: true
        if (isOnTarget && formula == calc.engineFormulaText) {
            updateCalc { it.copy(isFormulaEditing = false, formulaEditTarget = null) }
            onFormulaDraftChanged(false)
            return@withLock true
        }

        val target = calc.formulaEditTarget?.takeIf { calc.isFormulaEditing }
        val resolvedPartIndex = when {
            target == null -> null
            target.partHash.isNotEmpty() -> session.parts.firstOrNull { it.hash == target.partHash }?.index
            else -> target.partIndex.takeIf { it in session.parts.indices }
        }
        if (target != null && resolvedPartIndex == null) {
            updateCalc {
                it.copy(
                    formulaInputText = it.engineFormulaText,
                    isFormulaEditing = false,
                    formulaEditTarget = null,
                )
            }
            onFormulaDraftChanged(false)
            emitError(R.string.editor_error_formula_sheet_missing)
            return@withLock false
        }

        val result = suspendRunCatching {
            if (target != null && resolvedPartIndex != null) {
                val otherSheet = resolvedPartIndex != (host.currentPartIndex() ?: session.currentPartIndex)
                if (otherSheet) host.selectPart(session.sessionId, resolvedPartIndex)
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
        result.onFailure { err ->
            emitError(R.string.editor_error_formula_commit, err)
            return@withLock false
        }

        updateCalc {
            if (it.isFormulaEditing && it.formulaInputText != calc.formulaInputText) {
                // Typed on while the engine took the text: that is the draft now.
                it.copy(engineFormulaText = formula)
            } else {
                it.copy(
                    formulaInputText = formula,
                    engineFormulaText = formula,
                    isFormulaEditing = false,
                    formulaEditTarget = null,
                )
            }
        }
        markModified()
        true
    }

    /** Called by Cancel (and Back when nothing changed): drops typed text and restores engine state. */
    fun cancelFormulaEdit() {
        uiState.value.session?.let { session -> postUno(session, UnoCommand.CANCEL) }
        updateCalc { it.copy(formulaInputText = it.engineFormulaText, isFormulaEditing = false, formulaEditTarget = null) }
        onFormulaDraftChanged(false)
    }

    /** Jumps to [address] (a cell, range or name) and remembers it in the name box history. */
    private fun navigateToCellAddress(address: String) {
        val target = address.trim()
        if (CellTextEntry.isCellReference(target)) {
            if (goToCellAddress(target) != null) rememberAddress(target)
            return
        }
        // Whether a name exists only shows by where the engine goes.
        val session = uiState.value.session ?: return
        if (target.isEmpty()) return
        val before = placeOf(uiState.value)
        launchEngine {
            gateway.postUnoCall(session, UnoCommand.CALC_GO_TO_CELL, mapOf("ToPoint" to UnoArgValue.Str(target)))
            val arrived = withTimeoutOrNull(GO_TO_NAME_TIMEOUT_MILLIS) { uiState.first { placeOf(it) != before } }
            if (arrived != null) rememberAddress(target) else emitError(R.string.editor_error_go_to_name)
        }
    }

    /** Whole columns or rows, which exist for certain: shown at once, for the engine may name only the cursor's cell. */
    private fun selectHeaders(range: String) {
        val target = goToCellAddress(range) ?: return
        updateCalc { it.copy(activeAddressLabel = target) }
    }

    private fun placeOf(state: EditorUiState) =
        Triple(state.session?.sessionId, state.session?.currentPartIndex, state.calcState.activeAddressLabel)

    private fun rememberAddress(target: String) = updateCalc { calc ->
        if (target in calc.namedRanges) calc else calc.copy(namedRanges = (listOf(target) + calc.namedRanges).take(12))
    }

    /**
     * Selects [address] and returns it trimmed, or `null` when there is nothing to go to. The name box
     * shows it once the engine reports it, so a refused address never looks like the current one.
     */
    private fun goToCellAddress(address: String): String? {
        val session = uiState.value.session ?: return null
        val target = address.trim().ifEmpty { return null }
        postUno(session, UnoCommand.CALC_GO_TO_CELL, mapOf("ToPoint" to UnoArgValue.Str(target)))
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

/** The formula being typed has a place for an address where its caret is. */
internal val CalcSpreadsheetState.canPickReference: Boolean
    get() = isFormulaEditing && CalcReferencePicking.canPick(formulaInputText, formulaCursor, pickedReferenceStart)
