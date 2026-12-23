package com.libreproject.feature.editorshell

import android.view.KeyEvent
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import com.libreproject.core.canvas.CanvasShortcut
import com.libreproject.core.designsystem.LibreSpacing
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.DocumentFamily
import com.libreproject.feature.suite.impress.SlideshowRemoteAction

/** [keys] are key caps, which read the same in every language; [keysRes] is for those that do not. */
internal data class ShortcutHelpRow(
    @StringRes val labelRes: Int,
    val keys: String = "",
    @StringRes val keysRes: Int? = null,
)

internal data class ShortcutHelpSection(@StringRes val titleRes: Int, val rows: List<ShortcutHelpRow>)

/** The shortcuts that do something in the open document, and only those. */
internal object ShortcutHelpCatalog {

    fun sectionsFor(family: DocumentFamily, isReadOnly: Boolean): List<ShortcutHelpSection> = buildList {
        CanvasShortcut.entries
            .filter { family in it.families && (it.worksReadOnly || !isReadOnly) }
            .groupBy(::sectionOf)
            .forEach { (titleRes, shortcuts) ->
                add(ShortcutHelpSection(titleRes, shortcuts.map { ShortcutHelpRow(labelOf(it), keysOf(it)) }))
            }
        add(WHEEL)
        if (family == DocumentFamily.IMPRESS) add(SLIDESHOW)
    }

    fun keysOf(shortcut: CanvasShortcut): String = listOfNotNull(
        "Ctrl".takeIf { shortcut.ctrl },
        "Shift".takeIf { shortcut.shift },
        "Alt".takeIf { shortcut.alt },
        keyCapOf(shortcut),
    ).joinToString("+")

    private fun keyCapOf(shortcut: CanvasShortcut): String = when (shortcut.keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> ('A' + (shortcut.keyCode - KeyEvent.KEYCODE_A)).toString()
        KeyEvent.KEYCODE_0 -> "0"
        KeyEvent.KEYCODE_PLUS -> "+"
        KeyEvent.KEYCODE_MINUS -> "-"
        KeyEvent.KEYCODE_SLASH -> "/"
        KeyEvent.KEYCODE_F2 -> "F2"
        KeyEvent.KEYCODE_F5 -> "F5"
        KeyEvent.KEYCODE_F11 -> "F11"
        KeyEvent.KEYCODE_ENTER -> "Enter"
        KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        KeyEvent.KEYCODE_MOVE_HOME -> "Home/End"
        KeyEvent.KEYCODE_PAGE_DOWN -> "Page Up/Down"
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (shortcut == CanvasShortcut.MOVE_BY_WORD) "←/→" else "←↑↓→"
        else -> error("No key cap for $shortcut")
    }

    @StringRes
    private fun sectionOf(shortcut: CanvasShortcut): Int = when (shortcut) {
        CanvasShortcut.SAVE,
        CanvasShortcut.SAVE_AS,
        CanvasShortcut.PRINT,
        CanvasShortcut.SHORTCUT_HELP -> R.string.editor_menu_file
        CanvasShortcut.UNDO,
        CanvasShortcut.REDO,
        CanvasShortcut.CUT,
        CanvasShortcut.COPY,
        CanvasShortcut.PASTE,
        CanvasShortcut.PASTE_UNFORMATTED,
        CanvasShortcut.SELECT_ALL,
        CanvasShortcut.FIND,
        CanvasShortcut.REPLACE,
        CanvasShortcut.HYPERLINK,
        CanvasShortcut.COMMENT,
        CanvasShortcut.PAGE_BREAK,
        CanvasShortcut.LINE_BREAK,
        CanvasShortcut.CELL_LINE_BREAK,
        CanvasShortcut.EDIT_CELL,
        CanvasShortcut.CLEAR_CELLS -> R.string.editor_menu_edit
        CanvasShortcut.BOLD,
        CanvasShortcut.ITALIC,
        CanvasShortcut.UNDERLINE,
        CanvasShortcut.ALIGN_LEFT,
        CanvasShortcut.ALIGN_CENTER,
        CanvasShortcut.ALIGN_RIGHT,
        CanvasShortcut.ALIGN_JUSTIFY -> R.string.editor_menu_format
        CanvasShortcut.ZOOM_IN,
        CanvasShortcut.ZOOM_OUT,
        CanvasShortcut.ZOOM_RESET,
        CanvasShortcut.STYLES_PANEL,
        CanvasShortcut.START_SLIDESHOW -> R.string.editor_menu_view
        CanvasShortcut.MOVE_BY_WORD,
        CanvasShortcut.MOVE_TO_DATA_EDGE,
        CanvasShortcut.EXTEND_SELECTION,
        CanvasShortcut.DOCUMENT_EDGE,
        CanvasShortcut.CHANGE_SHEET,
        CanvasShortcut.CHANGE_SLIDE -> R.string.editor_shortcut_section_move
    }

    @StringRes
    private fun labelOf(shortcut: CanvasShortcut): Int = when (shortcut) {
        CanvasShortcut.SAVE -> R.string.editor_shortcut_save
        CanvasShortcut.SAVE_AS -> R.string.editor_shortcut_save_as
        CanvasShortcut.PRINT -> R.string.editor_shortcut_print
        CanvasShortcut.SHORTCUT_HELP -> R.string.editor_shortcut_help
        CanvasShortcut.UNDO -> R.string.editor_shortcut_undo
        CanvasShortcut.REDO -> R.string.editor_shortcut_redo
        CanvasShortcut.CUT -> R.string.editor_shortcut_cut
        CanvasShortcut.COPY -> R.string.editor_shortcut_copy
        CanvasShortcut.PASTE -> R.string.editor_shortcut_paste
        CanvasShortcut.PASTE_UNFORMATTED -> R.string.editor_shortcut_paste_unformatted
        CanvasShortcut.SELECT_ALL -> R.string.editor_shortcut_select_all
        CanvasShortcut.FIND -> R.string.editor_shortcut_find
        CanvasShortcut.REPLACE -> R.string.editor_shortcut_replace
        CanvasShortcut.HYPERLINK -> R.string.editor_shortcut_hyperlink
        CanvasShortcut.COMMENT -> R.string.editor_shortcut_comment
        CanvasShortcut.BOLD -> R.string.editor_shortcut_bold
        CanvasShortcut.ITALIC -> R.string.editor_shortcut_italic
        CanvasShortcut.UNDERLINE -> R.string.editor_shortcut_underline
        CanvasShortcut.ALIGN_LEFT -> R.string.editor_shortcut_align_left
        CanvasShortcut.ALIGN_CENTER -> R.string.editor_shortcut_align_center
        CanvasShortcut.ALIGN_RIGHT -> R.string.editor_shortcut_align_right
        CanvasShortcut.ALIGN_JUSTIFY -> R.string.editor_shortcut_align_justify
        CanvasShortcut.ZOOM_IN -> R.string.editor_shortcut_zoom_in
        CanvasShortcut.ZOOM_OUT -> R.string.editor_shortcut_zoom_out
        CanvasShortcut.ZOOM_RESET -> R.string.editor_shortcut_zoom_reset
        CanvasShortcut.STYLES_PANEL -> R.string.editor_shortcut_styles_panel
        CanvasShortcut.START_SLIDESHOW -> R.string.editor_shortcut_start_slideshow
        CanvasShortcut.MOVE_BY_WORD -> R.string.editor_shortcut_move_word
        CanvasShortcut.MOVE_TO_DATA_EDGE -> R.string.editor_shortcut_data_edge
        CanvasShortcut.EXTEND_SELECTION -> R.string.editor_shortcut_extend_selection
        CanvasShortcut.DOCUMENT_EDGE -> R.string.editor_shortcut_document_edge
        CanvasShortcut.CHANGE_SHEET -> R.string.editor_shortcut_change_sheet
        CanvasShortcut.CHANGE_SLIDE -> R.string.editor_shortcut_change_slide
        CanvasShortcut.PAGE_BREAK -> R.string.editor_shortcut_page_break
        CanvasShortcut.LINE_BREAK -> R.string.editor_shortcut_line_break
        CanvasShortcut.CELL_LINE_BREAK -> R.string.editor_shortcut_cell_line_break
        CanvasShortcut.EDIT_CELL -> R.string.editor_shortcut_edit_cell
        CanvasShortcut.CLEAR_CELLS -> R.string.editor_shortcut_clear_cells
    }

    private val WHEEL = ShortcutHelpSection(
        R.string.editor_shortcut_section_wheel,
        listOf(
            ShortcutHelpRow(R.string.editor_shortcut_wheel_scroll, keysRes = R.string.editor_shortcut_keys_wheel),
            ShortcutHelpRow(R.string.editor_shortcut_wheel_sideways, keysRes = R.string.editor_shortcut_keys_wheel_shift),
            ShortcutHelpRow(R.string.editor_shortcut_wheel_zoom, keysRes = R.string.editor_shortcut_keys_wheel_ctrl),
        ),
    )

    private val SLIDESHOW = ShortcutHelpSection(
        R.string.editor_shortcut_section_slideshow,
        SlideshowRemoteAction.entries.map { action ->
            when (action) {
                SlideshowRemoteAction.NEXT_SLIDE ->
                    ShortcutHelpRow(R.string.editor_shortcut_show_next, "→, ↓, Space, Enter, Page Down")
                SlideshowRemoteAction.PREVIOUS_SLIDE ->
                    ShortcutHelpRow(R.string.editor_shortcut_show_previous, "←, ↑, Backspace, Page Up")
                SlideshowRemoteAction.TOGGLE_COVER -> ShortcutHelpRow(R.string.editor_shortcut_show_cover, "B, .")
                SlideshowRemoteAction.EXIT_SLIDESHOW -> ShortcutHelpRow(R.string.editor_shortcut_show_exit, "Esc")
            }
        },
    )
}

/** Lists the keyboard shortcuts of the open document. */
@Composable
internal fun ShortcutHelpDialog(family: DocumentFamily, isReadOnly: Boolean, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.editor_shortcut_help_title)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(LibreSpacing.sm),
            ) {
                Text(stringResource(R.string.editor_shortcut_help_note), style = MaterialTheme.typography.bodySmall)
                ShortcutHelpCatalog.sectionsFor(family, isReadOnly).forEach { section ->
                    Text(
                        text = stringResource(section.titleRes),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = LibreSpacing.sm)
                            .semantics { heading() },
                    )
                    section.rows.forEach { row -> ShortcutRow(row) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_dialog_cancel)) }
        },
    )
}

@Composable
private fun ShortcutRow(row: ShortcutHelpRow) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.md),
    ) {
        Text(
            text = stringResource(row.labelRes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = row.keysRes?.let { stringResource(it) } ?: row.keys,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun ShortcutHelpDialogPreview() {
    LibreTheme {
        ShortcutHelpDialog(family = DocumentFamily.IMPRESS, isReadOnly = false, onDismiss = {})
    }
}
