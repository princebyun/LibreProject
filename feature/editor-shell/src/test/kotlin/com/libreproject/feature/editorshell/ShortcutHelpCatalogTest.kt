package com.libreproject.feature.editorshell

import android.view.KeyEvent
import com.libreproject.core.canvas.CanvasShortcut
import com.libreproject.core.model.DocumentFamily
import com.libreproject.feature.suite.impress.SlideGestureMath
import com.libreproject.feature.suite.impress.SlideshowRemoteAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutHelpCatalogTest {

    private val editors = DocumentFamily.entries - DocumentFamily.BASE

    private fun labels(family: DocumentFamily, isReadOnly: Boolean = false): List<Int> =
        ShortcutHelpCatalog.sectionsFor(family, isReadOnly).flatMap { it.rows }.map { it.labelRes }

    @Test
    fun everyDocument_getsFilledSectionsWithoutAKeyListedTwice() {
        for (family in editors) {
            for (isReadOnly in listOf(false, true)) {
                val sections = ShortcutHelpCatalog.sectionsFor(family, isReadOnly)
                assertTrue("$family", sections.isNotEmpty() && sections.all { it.rows.isNotEmpty() })
                assertEquals("$family", sections.size, sections.distinctBy { it.titleRes }.size)
                val keys = sections.filter { it.titleRes != R.string.editor_shortcut_section_slideshow }
                    .flatMap { it.rows }
                    .map { it.keysRes ?: it.keys }
                assertEquals("$family", keys.distinct(), keys)
            }
        }
    }

    @Test
    fun keysWithoutAnEffect_areNotListed() {
        assertEquals(listOf(DocumentFamily.IMPRESS), editors.filter { R.string.editor_shortcut_start_slideshow in labels(it) })
        assertEquals(
            listOf(DocumentFamily.WRITER, DocumentFamily.CALC),
            editors.filter { R.string.editor_shortcut_styles_panel in labels(it) },
        )

        assertEquals(
            "a cell has no paragraph to align",
            editors - DocumentFamily.CALC - DocumentFamily.MATH,
            editors.filter { R.string.editor_shortcut_align_center in labels(it) },
        )

        val readOnly = labels(DocumentFamily.WRITER, isReadOnly = true)
        assertFalse(R.string.editor_shortcut_save in readOnly)
        assertFalse(R.string.editor_shortcut_bold in readOnly)
        assertTrue(R.string.editor_shortcut_copy in readOnly)
        assertTrue(R.string.editor_shortcut_find in readOnly)

        assertFalse("a formula is not edited on the canvas", R.string.editor_shortcut_copy in labels(DocumentFamily.MATH))
    }

    @Test
    fun keys_areWrittenWithTheirModifiers() {
        assertEquals("Ctrl+S", ShortcutHelpCatalog.keysOf(CanvasShortcut.SAVE))
        assertEquals("Ctrl+Shift+V", ShortcutHelpCatalog.keysOf(CanvasShortcut.PASTE_UNFORMATTED))
        assertEquals("Ctrl+Alt+M", ShortcutHelpCatalog.keysOf(CanvasShortcut.COMMENT))
        assertEquals("Ctrl+/", ShortcutHelpCatalog.keysOf(CanvasShortcut.SHORTCUT_HELP))
        assertEquals("Ctrl+←/→", ShortcutHelpCatalog.keysOf(CanvasShortcut.MOVE_BY_WORD))
        assertEquals("F5", ShortcutHelpCatalog.keysOf(CanvasShortcut.START_SLIDESHOW))
    }

    @Test
    fun slideshowKeys_doWhatTheListSays() {
        val keyCodes = mapOf(
            "→" to KeyEvent.KEYCODE_DPAD_RIGHT, "↓" to KeyEvent.KEYCODE_DPAD_DOWN,
            "←" to KeyEvent.KEYCODE_DPAD_LEFT, "↑" to KeyEvent.KEYCODE_DPAD_UP,
            "Space" to KeyEvent.KEYCODE_SPACE, "Enter" to KeyEvent.KEYCODE_ENTER,
            "Backspace" to KeyEvent.KEYCODE_DEL,
            "Page Down" to KeyEvent.KEYCODE_PAGE_DOWN, "Page Up" to KeyEvent.KEYCODE_PAGE_UP,
            "B" to KeyEvent.KEYCODE_B, "." to KeyEvent.KEYCODE_PERIOD, "Esc" to KeyEvent.KEYCODE_ESCAPE,
        )
        val actions = mapOf(
            R.string.editor_shortcut_show_next to SlideshowRemoteAction.NEXT_SLIDE,
            R.string.editor_shortcut_show_previous to SlideshowRemoteAction.PREVIOUS_SLIDE,
            R.string.editor_shortcut_show_cover to SlideshowRemoteAction.TOGGLE_COVER,
            R.string.editor_shortcut_show_exit to SlideshowRemoteAction.EXIT_SLIDESHOW,
        )
        val rows = ShortcutHelpCatalog.sectionsFor(DocumentFamily.IMPRESS, isReadOnly = false)
            .single { it.titleRes == R.string.editor_shortcut_section_slideshow }.rows
        assertEquals(actions.keys, rows.map { it.labelRes }.toSet())
        for (row in rows) {
            for (key in row.keys.split(", ")) {
                assertEquals(
                    key,
                    actions.getValue(row.labelRes),
                    SlideGestureMath.remoteKeyAction(keyCodes.getValue(key), isTextFieldFocused = false),
                )
            }
        }
    }
}
