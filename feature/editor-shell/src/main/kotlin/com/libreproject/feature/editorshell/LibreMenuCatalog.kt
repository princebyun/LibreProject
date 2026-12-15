package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand

internal enum class LibreMenuCategory {
    FILE,
    EDIT,
    VIEW,
    INSERT,
    FORMAT,
    DOMAIN,
    TOOLS,
}

internal sealed interface LibreMenuAction {
    data class Uno(
        val command: UnoCommand,
        val args: Map<String, UnoArgValue> = emptyMap(),
    ) : LibreMenuAction

    data object Save : LibreMenuAction
    data object OpenSaveAsSheet : LibreMenuAction
    data class QuickExport(val format: ExportFormat) : LibreMenuAction
    data object Print : LibreMenuAction
    data object OpenEncryptDialog : LibreMenuAction
    data object OpenSignatureSheet : LibreMenuAction
    data object OpenMacroSheet : LibreMenuAction
    data object ToggleSearchBar : LibreMenuAction
    data object CompareDocument : LibreMenuAction
    data object PickImageToInsert : LibreMenuAction
    data class ZoomDelta(val deltaMilli: Int) : LibreMenuAction
    data object ZoomReset : LibreMenuAction
    data class OpenInspector(val deck: InspectorDeckType) : LibreMenuAction
    data class CalcFreeze(val mode: CalcFreezeMode) : LibreMenuAction
    data object OpenCalcFunctionWizard : LibreMenuAction
    data object AddCalcSheet : LibreMenuAction
    data object AddSlide : LibreMenuAction
    data object DuplicateCurrentSlide : LibreMenuAction
    data object DeleteCurrentSlide : LibreMenuAction
    data object ToggleHideCurrentSlide : LibreMenuAction
    data object ToggleMasterView : LibreMenuAction
    data object ToggleBezierMode : LibreMenuAction
    data object StartSlideshow : LibreMenuAction
}

internal data class LibreMenuItem(
    @StringRes val labelRes: Int,
    val action: LibreMenuAction,
    val requiresWritable: Boolean = false,
    val dividerBefore: Boolean = false,
)

internal data class LibreMenuSection(
    val category: LibreMenuCategory,
    @StringRes val titleRes: Int,
    val items: List<LibreMenuItem>,
)

/**
 * Pure catalog mapping upstream desktop LibreOffice's top-level menus (File, Edit, View, Insert,
 * Format, Table/Data/Slide/Shape, Tools) to real UNO commands, JSDialog launchers, and native
 * mobile/tablet shell actions for each [DocumentFamily].
 */
internal object LibreMenuCatalog {

    fun sectionsFor(family: DocumentFamily): List<LibreMenuSection> = buildList {
        add(fileSection())
        add(editSection(family))
        add(viewSection(family))
        add(insertSection(family))
        add(formatSection(family))
        domainSection(family)?.let { add(it) }
        add(toolsSection(family))
    }

    private fun fileSection(): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.FILE,
        titleRes = R.string.editor_menu_file,
        items = listOf(
            LibreMenuItem(R.string.editor_menu_item_save, LibreMenuAction.Save, requiresWritable = true),
            LibreMenuItem(R.string.editor_menu_item_save_as, LibreMenuAction.OpenSaveAsSheet),
            LibreMenuItem(R.string.editor_menu_item_export_pdf, LibreMenuAction.QuickExport(ExportFormat.PDF)),
            LibreMenuItem(R.string.editor_action_print, LibreMenuAction.Print, dividerBefore = true),
            LibreMenuItem(R.string.editor_menu_item_doc_properties, LibreMenuAction.Uno(UnoCommand.SET_DOCUMENT_PROPERTIES)),
            LibreMenuItem(R.string.editor_action_encrypt, LibreMenuAction.OpenEncryptDialog, requiresWritable = true, dividerBefore = true),
            LibreMenuItem(R.string.editor_action_signature, LibreMenuAction.OpenSignatureSheet),
        ),
    )

    private fun editSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.EDIT,
        titleRes = R.string.editor_menu_edit,
        items = buildList {
            add(LibreMenuItem(R.string.editor_menu_item_undo, LibreMenuAction.Uno(UnoCommand.UNDO), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_redo, LibreMenuAction.Uno(UnoCommand.REDO), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_cut, LibreMenuAction.Uno(UnoCommand.CUT), requiresWritable = true, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_context_copy, LibreMenuAction.Uno(UnoCommand.COPY)))
            add(LibreMenuItem(R.string.editor_context_paste, LibreMenuAction.Uno(UnoCommand.PASTE), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_paste_unformatted, LibreMenuAction.Uno(UnoCommand.PASTE_UNFORMATTED), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_select_all, LibreMenuAction.Uno(UnoCommand.SELECT_ALL), dividerBefore = true))
            add(LibreMenuItem(R.string.editor_context_find, LibreMenuAction.ToggleSearchBar))
            if (family == DocumentFamily.WRITER || family == DocumentFamily.CALC) {
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_record, LibreMenuAction.Uno(UnoCommand.TRACK_CHANGES), requiresWritable = true, dividerBefore = true))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_show, LibreMenuAction.Uno(UnoCommand.SHOW_TRACKED_CHANGES)))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_accept_all, LibreMenuAction.Uno(UnoCommand.ACCEPT_ALL_TRACKED_CHANGES), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_reject_all, LibreMenuAction.Uno(UnoCommand.REJECT_ALL_TRACKED_CHANGES), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_compare_docs, LibreMenuAction.CompareDocument))
            }
        },
    )

    private fun viewSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.VIEW,
        titleRes = R.string.editor_menu_view,
        items = buildList {
            add(LibreMenuItem(R.string.editor_menu_item_zoom_in, LibreMenuAction.ZoomDelta(200)))
            add(LibreMenuItem(R.string.editor_menu_item_zoom_out, LibreMenuAction.ZoomDelta(-200)))
            add(LibreMenuItem(R.string.editor_menu_item_zoom_100, LibreMenuAction.ZoomReset))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_navigator, LibreMenuAction.OpenInspector(InspectorDeckType.NAVIGATOR), dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_properties, LibreMenuAction.OpenInspector(InspectorDeckType.PROPERTIES)))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_styles, LibreMenuAction.OpenInspector(InspectorDeckType.STYLES)))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_comments, LibreMenuAction.OpenInspector(InspectorDeckType.COMMENTS)))
            when (family) {
                DocumentFamily.WRITER -> {
                    add(LibreMenuItem(R.string.editor_menu_item_control_codes, LibreMenuAction.Uno(UnoCommand.CONTROL_CODES), dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_ruler, LibreMenuAction.Uno(UnoCommand.RULER)))
                }
                DocumentFamily.CALC -> {
                    add(LibreMenuItem(R.string.editor_menu_item_sheet_grid, LibreMenuAction.Uno(UnoCommand.CALC_TOGGLE_SHEET_GRID), dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_freeze_cursor, LibreMenuAction.CalcFreeze(CalcFreezeMode.AT_CURSOR)))
                    add(LibreMenuItem(R.string.editor_menu_item_freeze_first_row, LibreMenuAction.CalcFreeze(CalcFreezeMode.FIRST_ROW)))
                    add(LibreMenuItem(R.string.editor_menu_item_freeze_first_col, LibreMenuAction.CalcFreeze(CalcFreezeMode.FIRST_COLUMN)))
                    add(LibreMenuItem(R.string.editor_menu_item_unfreeze, LibreMenuAction.CalcFreeze(CalcFreezeMode.UNFREEZE)))
                }
                DocumentFamily.IMPRESS -> {
                    add(LibreMenuItem(R.string.editor_menu_item_start_slideshow, LibreMenuAction.StartSlideshow, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_master_view, LibreMenuAction.ToggleMasterView))
                    add(LibreMenuItem(R.string.editor_menu_item_notes_view, LibreMenuAction.Uno(UnoCommand.IMPRESS_NOTES_MODE)))
                }
                DocumentFamily.DRAW -> {
                    add(LibreMenuItem(R.string.editor_menu_item_master_view, LibreMenuAction.ToggleMasterView, dividerBefore = true))
                }
                else -> Unit
            }
        },
    )

    private fun insertSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.INSERT,
        titleRes = R.string.editor_menu_insert,
        items = buildList {
            if (family != DocumentFamily.MATH) {
                add(LibreMenuItem(R.string.editor_menu_item_insert_image, LibreMenuAction.PickImageToInsert, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_context_hyperlink, LibreMenuAction.Uno(UnoCommand.HYPERLINK_DIALOG), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_context_insert_comment, LibreMenuAction.OpenInspector(InspectorDeckType.COMMENTS), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_symbol, LibreMenuAction.Uno(UnoCommand.INSERT_SYMBOL), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_chart, LibreMenuAction.Uno(UnoCommand.INSERT_OBJECT_CHART), requiresWritable = true, dividerBefore = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_math, LibreMenuAction.Uno(UnoCommand.INSERT_OBJECT_STAR_MATH), requiresWritable = true))
            }
            when (family) {
                DocumentFamily.WRITER -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_table, LibreMenuAction.Uno(UnoCommand.INSERT_TABLE), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_page_break, LibreMenuAction.Uno(UnoCommand.INSERT_PAGEBREAK), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_header, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_HEADER), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_footer, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_FOOTER), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_page_number, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_NUMBER_FIELD), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_footnote, LibreMenuAction.Uno(UnoCommand.INSERT_FOOTNOTE), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_endnote, LibreMenuAction.Uno(UnoCommand.INSERT_ENDNOTE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_toc, LibreMenuAction.Uno(UnoCommand.INSERT_MULTI_INDEX), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_bookmark, LibreMenuAction.Uno(UnoCommand.INSERT_BOOKMARK), requiresWritable = true))
                }
                DocumentFamily.CALC -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_function, LibreMenuAction.OpenCalcFunctionWizard, requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_pivot, LibreMenuAction.Uno(UnoCommand.CALC_PIVOT_TABLE_RUN), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_sheet, LibreMenuAction.AddCalcSheet, requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_row, LibreMenuAction.Uno(UnoCommand.CALC_INSERT_ROWS_BEFORE), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_col, LibreMenuAction.Uno(UnoCommand.CALC_INSERT_COLUMNS_BEFORE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_date, LibreMenuAction.Uno(UnoCommand.CALC_INSERT_CURRENT_DATE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_time, LibreMenuAction.Uno(UnoCommand.CALC_INSERT_CURRENT_TIME), requiresWritable = true))
                }
                DocumentFamily.IMPRESS, DocumentFamily.DRAW -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_textbox, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_TEXT_BOX), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_rect, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_RECT), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_ellipse, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_ELLIPSE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_line, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_LINE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_arrow, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_ARROW), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_connector, LibreMenuAction.Uno(UnoCommand.DRAW_INSERT_CONNECTOR), requiresWritable = true))
                    if (family == DocumentFamily.IMPRESS) {
                        add(LibreMenuItem(R.string.editor_menu_item_insert_slide_number, LibreMenuAction.Uno(UnoCommand.IMPRESS_INSERT_PAGE_NUMBER), requiresWritable = true, dividerBefore = true))
                    }
                }
                DocumentFamily.MATH -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_symbol, LibreMenuAction.Uno(UnoCommand.INSERT_SYMBOL), requiresWritable = true))
                }
                else -> Unit
            }
        },
    )

    private fun formatSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.FORMAT,
        titleRes = R.string.editor_menu_format,
        items = buildList {
            if (family == DocumentFamily.MATH) {
                add(LibreMenuItem(R.string.editor_menu_item_format_font, LibreMenuAction.Uno(UnoCommand.MATH_CHANGE_FONT), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_format_paragraph, LibreMenuAction.Uno(UnoCommand.MATH_CHANGE_DISTANCE), requiresWritable = true))
                return@buildList
            }
            add(LibreMenuItem(R.string.editor_menu_item_format_font, LibreMenuAction.Uno(UnoCommand.FONT_DIALOG), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_paragraph, LibreMenuAction.Uno(UnoCommand.PARAGRAPH_DIALOG), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_page, LibreMenuAction.Uno(UnoCommand.PAGE_DIALOG), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_clear, LibreMenuAction.Uno(UnoCommand.RESET_ATTRIBUTES), requiresWritable = true, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_bold, LibreMenuAction.Uno(UnoCommand.BOLD), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_italic, LibreMenuAction.Uno(UnoCommand.ITALIC), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_underline, LibreMenuAction.Uno(UnoCommand.UNDERLINE), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_superscript, LibreMenuAction.Uno(UnoCommand.SUPER_SCRIPT), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_subscript, LibreMenuAction.Uno(UnoCommand.SUB_SCRIPT), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_indent_inc, LibreMenuAction.Uno(UnoCommand.INCREMENT_INDENT), requiresWritable = true, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_indent_dec, LibreMenuAction.Uno(UnoCommand.DECREMENT_INDENT), requiresWritable = true))
            when (family) {
                DocumentFamily.CALC -> {
                    add(LibreMenuItem(R.string.editor_menu_item_format_cells, LibreMenuAction.Uno(UnoCommand.CALC_FORMAT_CELL_DIALOG), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_wrap, LibreMenuAction.Uno(UnoCommand.CALC_WRAP_TEXT), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_merge_cells, LibreMenuAction.Uno(UnoCommand.CALC_TOGGLE_MERGE_CELLS), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_conditional, LibreMenuAction.Uno(UnoCommand.CALC_CONDITIONAL_FORMAT_DIALOG), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_optimal_col, LibreMenuAction.Uno(UnoCommand.CALC_OPTIMAL_COLUMN_WIDTH), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_optimal_row, LibreMenuAction.Uno(UnoCommand.CALC_OPTIMAL_ROW_HEIGHT), requiresWritable = true))
                }
                DocumentFamily.IMPRESS, DocumentFamily.DRAW -> {
                    add(LibreMenuItem(R.string.editor_menu_item_format_transform, LibreMenuAction.Uno(UnoCommand.DRAW_TRANSFORM_DIALOG), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_line, LibreMenuAction.Uno(UnoCommand.DRAW_FORMAT_LINE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_area, LibreMenuAction.Uno(UnoCommand.DRAW_FORMAT_AREA), requiresWritable = true))
                }
                else -> Unit
            }
        },
    )

    private fun domainSection(family: DocumentFamily): LibreMenuSection? = when (family) {
        DocumentFamily.WRITER -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_table,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_insert_table, LibreMenuAction.Uno(UnoCommand.INSERT_TABLE), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_insert_row, LibreMenuAction.Uno(UnoCommand.WRITER_INSERT_ROWS_AFTER), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_table_insert_col, LibreMenuAction.Uno(UnoCommand.WRITER_INSERT_COLUMNS_AFTER), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete_row, LibreMenuAction.Uno(UnoCommand.CALC_DELETE_ROWS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete_col, LibreMenuAction.Uno(UnoCommand.CALC_DELETE_COLUMNS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_merge, LibreMenuAction.Uno(UnoCommand.MERGE_CELLS), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_table_split, LibreMenuAction.Uno(UnoCommand.SPLIT_CELL), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_properties, LibreMenuAction.Uno(UnoCommand.TABLE_DIALOG), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete, LibreMenuAction.Uno(UnoCommand.WRITER_DELETE_TABLE), requiresWritable = true),
            ),
        )
        DocumentFamily.CALC -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_data,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_data_sort_asc, LibreMenuAction.Uno(UnoCommand.CALC_SORT_ASCENDING), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_sort_desc, LibreMenuAction.Uno(UnoCommand.CALC_SORT_DESCENDING), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_sort_dialog, LibreMenuAction.Uno(UnoCommand.CALC_DATA_SORT), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_autofilter, LibreMenuAction.Uno(UnoCommand.CALC_AUTO_FILTER), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_data_stdfilter, LibreMenuAction.Uno(UnoCommand.CALC_STANDARD_FILTER), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_validation, LibreMenuAction.Uno(UnoCommand.CALC_VALIDATION_DIALOG), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_data_text_to_cols, LibreMenuAction.Uno(UnoCommand.CALC_TEXT_TO_COLUMNS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_subtotals, LibreMenuAction.Uno(UnoCommand.CALC_DATA_SUBTOTALS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_insert_pivot, LibreMenuAction.Uno(UnoCommand.CALC_PIVOT_TABLE_RUN), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_data_pivot_refresh, LibreMenuAction.Uno(UnoCommand.CALC_PIVOT_TABLE_RECALC), requiresWritable = true),
            ),
        )
        DocumentFamily.IMPRESS -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_slide,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_slide_new, LibreMenuAction.AddSlide, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_slide_duplicate, LibreMenuAction.DuplicateCurrentSlide, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_slide_delete, LibreMenuAction.DeleteCurrentSlide, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_slide_hide, LibreMenuAction.ToggleHideCurrentSlide, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_slide_layout, LibreMenuAction.Uno(UnoCommand.IMPRESS_ASSIGN_LAYOUT), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_slide_transition, LibreMenuAction.Uno(UnoCommand.IMPRESS_SLIDE_TRANSITION), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_slide_animation, LibreMenuAction.Uno(UnoCommand.IMPRESS_CUSTOM_ANIMATION), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_start_slideshow, LibreMenuAction.StartSlideshow, dividerBefore = true),
            ),
        )
        DocumentFamily.DRAW -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_shape,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_shape_group, LibreMenuAction.Uno(UnoCommand.DRAW_GROUP), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_ungroup, LibreMenuAction.Uno(UnoCommand.DRAW_UNGROUP), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_front, LibreMenuAction.Uno(UnoCommand.DRAW_BRING_TO_FRONT), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_shape_back, LibreMenuAction.Uno(UnoCommand.DRAW_SEND_TO_BACK), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_bezier, LibreMenuAction.ToggleBezierMode, requiresWritable = true, dividerBefore = true),
            ),
        )
        else -> null
    }

    private fun toolsSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.TOOLS,
        titleRes = R.string.editor_menu_tools,
        items = buildList {
            if (family != DocumentFamily.MATH) {
                add(LibreMenuItem(R.string.editor_menu_item_tools_spell, LibreMenuAction.Uno(UnoCommand.SPELL_DIALOG), requiresWritable = true))
            }
            if (family == DocumentFamily.WRITER) {
                add(LibreMenuItem(R.string.editor_menu_item_tools_word_count, LibreMenuAction.Uno(UnoCommand.WORD_COUNT_DIALOG)))
                add(LibreMenuItem(R.string.editor_menu_item_tools_autocorrect, LibreMenuAction.Uno(UnoCommand.AUTO_CORRECT_DLG), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_tools_mail_merge, LibreMenuAction.Uno(UnoCommand.MAIL_MERGE_WIZARD), requiresWritable = true))
            }
            if (family == DocumentFamily.CALC) {
                add(LibreMenuItem(R.string.editor_menu_item_tools_protect_sheet, LibreMenuAction.Uno(UnoCommand.CALC_PROTECT_SHEET), requiresWritable = true))
            }
            add(LibreMenuItem(R.string.editor_menu_item_tools_macro_sandbox, LibreMenuAction.OpenMacroSheet, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_tools_macro_dialog, LibreMenuAction.Uno(UnoCommand.MACRO_DIALOG)))
        },
    )
}
