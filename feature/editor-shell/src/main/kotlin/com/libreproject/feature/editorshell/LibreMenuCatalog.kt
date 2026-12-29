package com.libreproject.feature.editorshell

import androidx.annotation.StringRes
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.feature.suite.NativeInsertCommands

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
    data object OpenRenameDialog : LibreMenuAction
    data object OpenSaveAsTemplateDialog : LibreMenuAction
    data class QuickExport(val format: ExportFormat) : LibreMenuAction
    data object ShareDocument : LibreMenuAction
    data object OpenSharePdfDialog : LibreMenuAction
    data object Print : LibreMenuAction
    data object OpenEncryptDialog : LibreMenuAction
    data object OpenRemovePasswordDialog : LibreMenuAction
    data object OpenSignatureSheet : LibreMenuAction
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
    data class SlideView(val mode: SlideViewMode) : LibreMenuAction
    data object ToggleBezierMode : LibreMenuAction
    data object ToggleObjectRotateMode : LibreMenuAction
    data object StartSlideshow : LibreMenuAction

    // Native Compose replacements for desktop dialogs the bundled engine has no layout for.
    data object OpenInsertTableDialog : LibreMenuAction
    data object OpenHyperlinkDialog : LibreMenuAction
    data object OpenSpecialCharacterDialog : LibreMenuAction
    data object OpenBookmarkDialog : LibreMenuAction
    data object UnprotectCurrentSheet : LibreMenuAction
    data object OpenCalcSortDialog : LibreMenuAction
    data object OpenPageSetupDialog : LibreMenuAction
    data object OpenShortcutHelp : LibreMenuAction
    data object OpenReadingView : LibreMenuAction
    data object StartViewMode : LibreMenuAction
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
 * Format, Table/Data/Slide/Shape, Tools) to UNO commands that run directly and to native
 * mobile/tablet shell actions for each [DocumentFamily].
 *
 * The bundled engine ships no `.ui` layouts for desktop dialogs or sidebar decks
 * ([com.libreproject.core.model.UnoCommandPolicy]), so no item may send a dialog command: those
 * features are either served by a native Compose dialog (table, hyperlink, special character,
 * bookmark) or left out. `LibreMenuCatalogTest` enforces this for every family.
 */
internal object LibreMenuCatalog {

    fun sectionsFor(
        family: DocumentFamily,
        isPasswordEncrypted: Boolean = false,
    ): List<LibreMenuSection> = buildList {
        add(fileSection(family, isPasswordEncrypted))
        add(editSection(family))
        add(viewSection(family))
        add(insertSection(family))
        add(formatSection(family))
        domainSection(family)?.let { add(it) }
        add(toolsSection(family))
    }.filter { it.items.isNotEmpty() }

    private fun fileSection(family: DocumentFamily, isPasswordEncrypted: Boolean): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.FILE,
        titleRes = R.string.editor_menu_file,
        items = listOfNotNull(
            LibreMenuItem(R.string.editor_menu_item_save, LibreMenuAction.Save, requiresWritable = true),
            LibreMenuItem(R.string.editor_menu_item_save_as, LibreMenuAction.OpenSaveAsSheet),
            LibreMenuItem(R.string.editor_menu_item_rename, LibreMenuAction.OpenRenameDialog),
            LibreMenuItem(R.string.editor_menu_item_save_as_template, LibreMenuAction.OpenSaveAsTemplateDialog)
                .takeIf { family.templateExtension != null },
            LibreMenuItem(R.string.editor_menu_item_export_pdf, LibreMenuAction.QuickExport(ExportFormat.PDF)),
            LibreMenuItem(R.string.editor_menu_item_share_document, LibreMenuAction.ShareDocument, dividerBefore = true),
            LibreMenuItem(R.string.editor_menu_item_share_pdf, LibreMenuAction.OpenSharePdfDialog),
            LibreMenuItem(R.string.editor_action_print, LibreMenuAction.Print, dividerBefore = true),
            LibreMenuItem(
                if (isPasswordEncrypted) R.string.editor_action_change_password else R.string.editor_action_encrypt,
                LibreMenuAction.OpenEncryptDialog,
                requiresWritable = true,
                dividerBefore = true,
            ),
            LibreMenuItem(
                R.string.editor_action_remove_password,
                LibreMenuAction.OpenRemovePasswordDialog,
                requiresWritable = true,
            ).takeIf { isPasswordEncrypted },
            LibreMenuItem(R.string.editor_action_signature, LibreMenuAction.OpenSignatureSheet),
        ),
    )

    private fun editSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.EDIT,
        titleRes = R.string.editor_menu_edit,
        items = buildList {
            // A formula is edited in the text field of its panel, which has its own clipboard menu.
            if (family == DocumentFamily.MATH) return@buildList
            add(LibreMenuItem(R.string.editor_menu_item_undo, LibreMenuAction.Uno(UnoCommand.UNDO), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_redo, LibreMenuAction.Uno(UnoCommand.REDO), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_cut, LibreMenuAction.Uno(UnoCommand.CUT), requiresWritable = true, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_context_copy, LibreMenuAction.Uno(UnoCommand.COPY)))
            add(LibreMenuItem(R.string.editor_context_paste, LibreMenuAction.Uno(UnoCommand.PASTE), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_paste_unformatted, LibreMenuAction.Uno(UnoCommand.PASTE_UNFORMATTED), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_context_select_all, LibreMenuAction.Uno(UnoCommand.SELECT_ALL), dividerBefore = true))
            add(LibreMenuItem(R.string.editor_context_find, LibreMenuAction.ToggleSearchBar))
            if (family.supportsTrackedChanges) {
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_record, LibreMenuAction.Uno(UnoCommand.TRACK_CHANGES), requiresWritable = true, dividerBefore = true))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_show, LibreMenuAction.Uno(UnoCommand.SHOW_TRACKED_CHANGES)))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_accept_all, LibreMenuAction.Uno(UnoCommand.ACCEPT_ALL_TRACKED_CHANGES), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_track_changes_reject_all, LibreMenuAction.Uno(UnoCommand.REJECT_ALL_TRACKED_CHANGES), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_compare_docs, LibreMenuAction.CompareDocument, requiresWritable = true))
            }
        },
    )

    private fun viewSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.VIEW,
        titleRes = R.string.editor_menu_view,
        items = buildList {
            add(LibreMenuItem(R.string.editor_menu_item_view_mode, LibreMenuAction.StartViewMode, requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_zoom_in, LibreMenuAction.ZoomDelta(200)))
            add(LibreMenuItem(R.string.editor_menu_item_zoom_out, LibreMenuAction.ZoomDelta(-200)))
            add(LibreMenuItem(R.string.editor_menu_item_zoom_100, LibreMenuAction.ZoomReset))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_navigator, LibreMenuAction.OpenInspector(InspectorDeckType.NAVIGATOR), dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_properties, LibreMenuAction.OpenInspector(InspectorDeckType.PROPERTIES)))
            if (family.hasStylesPanel) {
                add(LibreMenuItem(R.string.editor_menu_item_sidebar_styles, LibreMenuAction.OpenInspector(InspectorDeckType.STYLES)))
            }
            add(LibreMenuItem(R.string.editor_menu_item_sidebar_comments, LibreMenuAction.OpenInspector(InspectorDeckType.COMMENTS)))
            when (family) {
                DocumentFamily.WRITER -> {
                    add(LibreMenuItem(R.string.editor_menu_item_control_codes, LibreMenuAction.Uno(UnoCommand.CONTROL_CODES), dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_ruler, LibreMenuAction.Uno(UnoCommand.RULER)))
                    add(LibreMenuItem(R.string.editor_menu_item_reading_view, LibreMenuAction.OpenReadingView, dividerBefore = true))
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
                    add(LibreMenuItem(R.string.editor_menu_item_slides_view, LibreMenuAction.SlideView(SlideViewMode.NORMAL)))
                    add(LibreMenuItem(R.string.editor_menu_item_master_view, LibreMenuAction.SlideView(SlideViewMode.MASTER)))
                    add(LibreMenuItem(R.string.editor_menu_item_notes_view, LibreMenuAction.SlideView(SlideViewMode.NOTES)))
                }
                DocumentFamily.DRAW -> {
                    add(LibreMenuItem(R.string.editor_menu_item_slides_view, LibreMenuAction.SlideView(SlideViewMode.NORMAL), dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_master_view, LibreMenuAction.SlideView(SlideViewMode.MASTER)))
                }
                else -> Unit
            }
            add(LibreMenuItem(R.string.editor_menu_item_shortcut_help, LibreMenuAction.OpenShortcutHelp, dividerBefore = true))
        },
    )

    private fun insertSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.INSERT,
        titleRes = R.string.editor_menu_insert,
        items = buildList {
            if (family != DocumentFamily.MATH) {
                add(LibreMenuItem(R.string.editor_menu_item_insert_image, LibreMenuAction.PickImageToInsert, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_context_hyperlink, LibreMenuAction.OpenHyperlinkDialog, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_context_insert_comment, LibreMenuAction.OpenInspector(InspectorDeckType.COMMENTS), requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_symbol, LibreMenuAction.OpenSpecialCharacterDialog, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_chart, LibreMenuAction.Uno(UnoCommand.INSERT_OBJECT_CHART), requiresWritable = true, dividerBefore = true))
                add(LibreMenuItem(R.string.editor_menu_item_insert_math, LibreMenuAction.Uno(insertMathCommand(family)), requiresWritable = true))
            }
            when (family) {
                DocumentFamily.WRITER -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_table, LibreMenuAction.OpenInsertTableDialog, requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_page_break, LibreMenuAction.Uno(UnoCommand.INSERT_PAGEBREAK), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_header, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_HEADER), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_footer, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_FOOTER), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_page_number, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_NUMBER_FIELD), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_footnote, LibreMenuAction.Uno(UnoCommand.INSERT_FOOTNOTE), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_endnote, LibreMenuAction.Uno(UnoCommand.INSERT_ENDNOTE), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_insert_bookmark, LibreMenuAction.OpenBookmarkDialog, requiresWritable = true))
                }
                DocumentFamily.CALC -> {
                    add(LibreMenuItem(R.string.editor_menu_item_insert_function, LibreMenuAction.OpenCalcFunctionWizard, requiresWritable = true, dividerBefore = true))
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
                    add(LibreMenuItem(R.string.editor_menu_item_insert_table, LibreMenuAction.OpenInsertTableDialog, requiresWritable = true, dividerBefore = true))
                    if (family == DocumentFamily.IMPRESS) {
                        add(LibreMenuItem(R.string.editor_menu_item_insert_slide_number, LibreMenuAction.Uno(UnoCommand.INSERT_PAGE_FIELD), requiresWritable = true))
                    }
                }
                // Math symbols come from the StarMath panel's own symbol palette.
                else -> Unit
            }
        },
    )

    private fun formatSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.FORMAT,
        titleRes = R.string.editor_menu_format,
        items = buildList {
            // StarMath font/size/spacing dialogs have no bundled layout: Math has no Format menu.
            if (family == DocumentFamily.MATH) return@buildList
            add(LibreMenuItem(R.string.editor_menu_item_format_clear, LibreMenuAction.Uno(clearFormattingCommand(family)), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_bold, LibreMenuAction.Uno(UnoCommand.BOLD), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_italic, LibreMenuAction.Uno(UnoCommand.ITALIC), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_underline, LibreMenuAction.Uno(UnoCommand.UNDERLINE), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_superscript, LibreMenuAction.Uno(UnoCommand.SUPER_SCRIPT), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_subscript, LibreMenuAction.Uno(UnoCommand.SUB_SCRIPT), requiresWritable = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_indent_inc, LibreMenuAction.Uno(UnoCommand.INCREMENT_INDENT), requiresWritable = true, dividerBefore = true))
            add(LibreMenuItem(R.string.editor_menu_item_format_indent_dec, LibreMenuAction.Uno(UnoCommand.DECREMENT_INDENT), requiresWritable = true))
            when (family) {
                DocumentFamily.WRITER ->
                    add(LibreMenuItem(R.string.editor_menu_item_page_setup, LibreMenuAction.OpenPageSetupDialog, requiresWritable = true, dividerBefore = true))
                DocumentFamily.CALC -> {
                    add(LibreMenuItem(R.string.editor_menu_item_format_wrap, LibreMenuAction.Uno(UnoCommand.CALC_WRAP_TEXT), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_merge_cells, LibreMenuAction.Uno(UnoCommand.CALC_TOGGLE_MERGE_CELLS), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_optimal_col, LibreMenuAction.Uno(UnoCommand.CALC_OPTIMAL_COLUMN_WIDTH), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_format_optimal_row, LibreMenuAction.Uno(UnoCommand.CALC_OPTIMAL_ROW_HEIGHT), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_hide_columns, LibreMenuAction.Uno(UnoCommand.CALC_HIDE_COLUMNS), requiresWritable = true, dividerBefore = true))
                    add(LibreMenuItem(R.string.editor_menu_item_show_columns, LibreMenuAction.Uno(UnoCommand.CALC_SHOW_COLUMNS), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_hide_rows, LibreMenuAction.Uno(UnoCommand.CALC_HIDE_ROWS), requiresWritable = true))
                    add(LibreMenuItem(R.string.editor_menu_item_show_rows, LibreMenuAction.Uno(UnoCommand.CALC_SHOW_ROWS), requiresWritable = true))
                }
                else -> Unit
            }
        },
    )

    private fun insertMathCommand(family: DocumentFamily): UnoCommand = when (family) {
        DocumentFamily.IMPRESS, DocumentFamily.DRAW -> UnoCommand.IMPRESS_INSERT_MATH
        else -> UnoCommand.INSERT_OBJECT_STAR_MATH
    }

    private fun clearFormattingCommand(family: DocumentFamily): UnoCommand = when (family) {
        DocumentFamily.IMPRESS, DocumentFamily.DRAW -> UnoCommand.IMPRESS_RESET_ATTRIBUTES
        else -> UnoCommand.RESET_ATTRIBUTES
    }

    private fun domainSection(family: DocumentFamily): LibreMenuSection? = when (family) {
        DocumentFamily.WRITER -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_table,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_insert_table, LibreMenuAction.OpenInsertTableDialog, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_insert_row, LibreMenuAction.Uno(UnoCommand.WRITER_INSERT_ROWS_AFTER), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_table_insert_col, LibreMenuAction.Uno(UnoCommand.WRITER_INSERT_COLUMNS_AFTER), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete_row, LibreMenuAction.Uno(UnoCommand.CALC_DELETE_ROWS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete_col, LibreMenuAction.Uno(UnoCommand.CALC_DELETE_COLUMNS), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_table_merge, LibreMenuAction.Uno(UnoCommand.MERGE_CELLS), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_table_delete, LibreMenuAction.Uno(UnoCommand.WRITER_DELETE_TABLE), requiresWritable = true, dividerBefore = true),
            ),
        )
        DocumentFamily.CALC -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_data,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_data_sort_asc, LibreMenuAction.Uno(UnoCommand.CALC_SORT_ASCENDING), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_sort_desc, LibreMenuAction.Uno(UnoCommand.CALC_SORT_DESCENDING), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_sort_custom, LibreMenuAction.OpenCalcSortDialog, requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_data_autofilter, LibreMenuAction.Uno(UnoCommand.CALC_AUTO_FILTER), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_data_pivot_refresh, LibreMenuAction.Uno(UnoCommand.CALC_PIVOT_TABLE_RECALC), requiresWritable = true, dividerBefore = true),
            ),
        )
        DocumentFamily.IMPRESS -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_slide,
            items = buildList {
                add(LibreMenuItem(R.string.editor_menu_item_slide_new, LibreMenuAction.AddSlide, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_slide_duplicate, LibreMenuAction.DuplicateCurrentSlide, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_slide_delete, LibreMenuAction.DeleteCurrentSlide, requiresWritable = true))
                add(LibreMenuItem(R.string.editor_menu_item_slide_hide, LibreMenuAction.ToggleHideCurrentSlide, requiresWritable = true))
                // Layouts sent directly with `WhatLayout` (the layouts sidebar deck has no bundled layout).
                NativeInsertCommands.SLIDE_LAYOUTS.forEachIndexed { index, (labelRes, layoutId) ->
                    add(
                        LibreMenuItem(
                            labelRes,
                            LibreMenuAction.Uno(UnoCommand.IMPRESS_ASSIGN_LAYOUT, NativeInsertCommands.slideLayoutArgs(layoutId)),
                            requiresWritable = true,
                            dividerBefore = index == 0,
                        ),
                    )
                }
                add(LibreMenuItem(R.string.editor_menu_item_start_slideshow, LibreMenuAction.StartSlideshow, dividerBefore = true))
            },
        )
        DocumentFamily.DRAW -> LibreMenuSection(
            category = LibreMenuCategory.DOMAIN,
            titleRes = R.string.editor_menu_shape,
            items = listOf(
                LibreMenuItem(R.string.editor_menu_item_shape_group, LibreMenuAction.Uno(UnoCommand.DRAW_GROUP), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_ungroup, LibreMenuAction.Uno(UnoCommand.DRAW_UNGROUP), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_front, LibreMenuAction.Uno(UnoCommand.DRAW_BRING_TO_FRONT), requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_shape_back, LibreMenuAction.Uno(UnoCommand.DRAW_SEND_TO_BACK), requiresWritable = true),
                LibreMenuItem(R.string.editor_menu_item_shape_rotate, LibreMenuAction.ToggleObjectRotateMode, requiresWritable = true, dividerBefore = true),
                LibreMenuItem(R.string.editor_menu_item_shape_bezier, LibreMenuAction.ToggleBezierMode, requiresWritable = true),
            ),
        )
        else -> null
    }

    private fun toolsSection(family: DocumentFamily): LibreMenuSection = LibreMenuSection(
        category = LibreMenuCategory.TOOLS,
        titleRes = R.string.editor_menu_tools,
        items = buildList {
            if (family == DocumentFamily.CALC) {
                add(LibreMenuItem(R.string.editor_menu_item_tools_unprotect_sheet, LibreMenuAction.UnprotectCurrentSheet, requiresWritable = true))
            }
        },
    )
}
