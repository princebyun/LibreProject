package com.libreproject.feature.editorshell

import com.libreproject.core.common.engineFileUrl
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.writer.LokSearchCommand
import com.libreproject.feature.suite.writer.buildExecuteSearchUnoArgs

/** A UNO command together with the arguments it needs. */
internal data class UnoCall(val command: UnoCommand, val args: Map<String, UnoArgValue>)

/**
 * Commands whose arguments differ from what the app holds: the engine counts sheets, rows and
 * columns from 1, measures in 1/100 mm, and expects file URLs or a complete set of arguments. All
 * indices taken here are the app's own, counted from 0.
 *
 * Commands that pass a value on unchanged are sent where they are used (ADR-03). Commands built
 * from the app's own insert dialogs are in `NativeInsertCommands`.
 */
internal object EngineCommands {

    /**
     * The commands that put the cursor on [heading], in order. Where its text alone leads elsewhere,
     * its paragraph is searched for from the start of the document. The search leaves the heading
     * selected, so that typing would replace it: the last command drops the selection.
     */
    fun goToHeading(heading: DocumentHeading): List<UnoCall> {
        // The engine decodes the name like a URL and splits it at the last "|".
        val name = heading.text.replace("%", "%25") + "|outline"
        val jump = UnoCall(UnoCommand.JUMP_TO_MARK, mapOf("Bookmark" to UnoArgValue.Str(name)))
        val sameTextBefore = heading.sameTextBefore ?: return listOf(jump)
        val searchOn = buildExecuteSearchUnoArgs(
            query = "^" + heading.text.replace(REGEX_SPECIAL) { "\\" + it.value } + "$",
            replaceQuery = "",
            command = LokSearchCommand.FIND,
            backward = false,
            matchCase = true,
            useRegex = true,
        )
        // A start point counts only above zero.
        val searchFromStart = searchOn + mapOf(
            "SearchItem.SearchStartPointX" to UnoArgValue.Int32(1),
            "SearchItem.SearchStartPointY" to UnoArgValue.Int32(1),
        )
        return buildList {
            // Also ends a selection: the search would start there instead.
            add(jump)
            add(UnoCall(UnoCommand.EXECUTE_SEARCH, searchFromStart))
            repeat(sameTextBefore) { add(UnoCall(UnoCommand.EXECUTE_SEARCH, searchOn)) }
            add(UnoCall(UnoCommand.ESCAPE, emptyMap()))
        }
    }

    /** Not `<` and `>`: escaped, the engine takes them for the edges of a word. */
    private val REGEX_SPECIAL = Regex("""[\\.\[\]{}()*+\-?^$|]""")

    /** [index] is where the new sheet ends up; the sheet count appends it. */
    fun insertSheet(name: String, index: Int) = UnoCall(
        UnoCommand.CALC_INSERT_SHEET,
        mapOf("Name" to UnoArgValue.Str(name.trim()), "Index" to UnoArgValue.Int32(index + 1)),
    )

    fun renameSheet(index: Int, newName: String) = UnoCall(
        UnoCommand.CALC_RENAME_SHEET,
        mapOf("Name" to UnoArgValue.Str(newName.trim()), "Index" to UnoArgValue.Int32(index + 1)),
    )

    fun deleteSheet(index: Int) = UnoCall(
        UnoCommand.CALC_DELETE_SHEET,
        mapOf("Index" to UnoArgValue.Int32(index + 1)),
    )

    /** Shows the hidden sheet [name]; the engine takes no position here. */
    fun showSheet(name: String) = UnoCall(UnoCommand.CALC_SHOW_SHEET, mapOf("aTableName" to UnoArgValue.Str(name)))

    /** Copies the current sheet, which must be the one at [index], to right behind it. */
    fun duplicateSheet(index: Int) = placeSheetBefore(index + 1, copy = true)

    /** Moves the current sheet, which must be the one at [from], to position [to]. */
    fun moveSheet(from: Int, to: Int) =
        // The moved sheet still occupies its old place while the engine counts, so moving right
        // means "before the sheet after the target".
        placeSheetBefore(if (to > from) to + 1 else to, copy = false)

    /**
     * Puts the current sheet before the one at [beforeIndex] of the same document (past the last
     * sheet appends). Without `UseCurrentDocument` the engine takes an empty `DocName` for "a new
     * document": a move would then remove the sheet from this one.
     */
    private fun placeSheetBefore(beforeIndex: Int, copy: Boolean) = UnoCall(
        UnoCommand.CALC_MOVE_OR_COPY_SHEET,
        mapOf(
            "UseCurrentDocument" to UnoArgValue.Bool(true),
            "Index" to UnoArgValue.Int32(beforeIndex + 1),
            "Copy" to UnoArgValue.Bool(copy),
        ),
    )

    /** Colors the current sheet's tab; `null` or an unreadable [colorHex] removes the color. */
    fun sheetTabColor(colorHex: String?) = UnoCall(
        UnoCommand.CALC_SET_TAB_BG_COLOR,
        mapOf("TabBgColor" to UnoArgValue.Int32(colorHex?.trim()?.removePrefix("#")?.toIntOrNull(16) ?: -1)),
    )

    /** The address of whole columns or rows: `B:D` or `2:4`. */
    fun headerRange(axis: CalcHeaderAxis, indices: IntRange): String {
        fun label(index: Int) =
            if (axis == CalcHeaderAxis.COLUMN) CalcSpreadsheetState.columnIndexToLabel(index) else (index + 1).toString()
        return "${label(indices.first)}:${label(indices.last)}"
    }

    /** Sets the width of column [index] or the height of row [index]. */
    fun resizeHeader(axis: CalcHeaderAxis, index: Int, size: Twip): UnoCall {
        val hundredthsMm = UnoArgValue.UnsignedInt32(CalcSpreadsheetState.twipsToHundredthsMm(size.value))
        val position = UnoArgValue.Int32(index + 1)
        return when (axis) {
            CalcHeaderAxis.COLUMN ->
                UnoCall(UnoCommand.CALC_COLUMN_WIDTH, mapOf("Column" to position, "ColumnWidth" to hundredthsMm))
            CalcHeaderAxis.ROW ->
                UnoCall(UnoCommand.CALC_ROW_HEIGHT, mapOf("Row" to position, "RowHeight" to hundredthsMm))
        }
    }

    /**
     * Fixes the first [columns] and [rows]; 0 and 0 unfreezes. Both are always sent, so the result
     * does not depend on what was frozen before (`.uno:FreezePanes` alone is a toggle).
     */
    fun freezePanes(columns: Int, rows: Int): List<UnoCall> = listOf(
        UnoCall(UnoCommand.CALC_FREEZE_PANES_COLUMN, mapOf("Index" to UnoArgValue.Int32(columns))),
        UnoCall(UnoCommand.CALC_FREEZE_PANES_ROW, mapOf("Index" to UnoArgValue.Int32(rows))),
    )

    fun insertLayer(layer: DrawLayer) = UnoCall(UnoCommand.DRAW_INSERT_LAYER, layerArgs(layer))

    /** Applies [layer] to the engine's current layer tab, renaming it to [DrawLayer.internalName]. */
    fun modifyLayer(layer: DrawLayer) = UnoCall(UnoCommand.DRAW_MODIFY_LAYER, layerArgs(layer))

    /** Both layer commands ignore the call unless all four are there (`drviews2.cxx`). */
    private fun layerArgs(layer: DrawLayer) = mapOf(
        "LayerName" to UnoArgValue.Str(layer.internalName),
        "IsVisible" to UnoArgValue.Bool(layer.isVisible),
        "IsLocked" to UnoArgValue.Bool(layer.isLocked),
        "IsPrintable" to UnoArgValue.Bool(true),
    )

    fun insertGraphic(localPath: String) = UnoCall(
        UnoCommand.INSERT_GRAPHIC,
        mapOf("FileName" to UnoArgValue.Str(engineFileUrl(localPath))),
    )

    /** Writer only: `NoAcceptDialog` keeps the engine from opening its Manage Changes dialog. */
    fun compareWith(localPath: String) = UnoCall(
        UnoCommand.COMPARE_DOCUMENTS,
        mapOf(
            "URL" to UnoArgValue.Str(engineFileUrl(localPath)),
            "NoAcceptDialog" to UnoArgValue.Bool(true),
        ),
    )
}
