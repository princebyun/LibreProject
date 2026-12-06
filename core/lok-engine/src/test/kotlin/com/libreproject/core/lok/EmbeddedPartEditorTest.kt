package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EmbeddedPartEditorTest {

    private val three = listOf(
        DocumentPart(0, "A", "a"),
        DocumentPart(1, "B", "b"),
        DocumentPart(2, "C", "c"),
    )

    @Test
    fun `inserting a sheet reindexes parts and selects the new one`() {
        val edit = EmbeddedPartEditor.applyCalcSheetCommand(
            three,
            currentPartIndex = 0,
            command = UnoCommand.CALC_INSERT_SHEET,
            args = mapOf("Name" to UnoArgValue.Str(" New "), "Index" to UnoArgValue.Int32(2)),
        )!!
        assertEquals(listOf("A", "New", "B", "C"), edit.parts.map { it.name })
        assertEquals(listOf(0, 1, 2, 3), edit.parts.map { it.index })
        assertEquals(1, edit.currentPartIndex)
    }

    @Test
    fun `the last sheet cannot be deleted and blank renames are ignored`() {
        val single = listOf(DocumentPart(0, "Only", "o"))
        assertNull(EmbeddedPartEditor.applyCalcSheetCommand(single, 0, UnoCommand.CALC_DELETE_SHEET, emptyMap()))
        assertNull(
            EmbeddedPartEditor.applyCalcSheetCommand(
                three,
                0,
                UnoCommand.CALC_RENAME_SHEET,
                mapOf("Name" to UnoArgValue.Str("  ")),
            ),
        )
    }

    @Test
    fun `moving a sheet onto itself still reports an unchanged edit`() {
        val edit = EmbeddedPartEditor.applyCalcSheetCommand(
            three,
            currentPartIndex = 1,
            command = UnoCommand.CALC_MOVE_OR_COPY_SHEET,
            args = mapOf("Index" to UnoArgValue.Int32(2), "Copy" to UnoArgValue.Bool(false)),
        )
        assertNotNull(edit)
        assertEquals(three, edit!!.parts)
        assertEquals(1, edit.currentPartIndex)
    }

    @Test
    fun `tab colour is stored as hex and a negative value clears it`() {
        val colored = EmbeddedPartEditor.applyCalcSheetCommand(
            three,
            0,
            UnoCommand.CALC_SET_TAB_BG_COLOR,
            mapOf("TabBgColor" to UnoArgValue.Int32(0x12AB34)),
        )!!
        assertEquals("#12AB34", colored.parts[0].tabColorHex)
        val cleared = EmbeddedPartEditor.applyCalcSheetCommand(
            colored.parts,
            0,
            UnoCommand.CALC_SET_TAB_BG_COLOR,
            mapOf("TabBgColor" to UnoArgValue.Int32(-1)),
        )!!
        assertNull(cleared.parts[0].tabColorHex)
    }

    @Test
    fun `slides are inserted after the current one with the family label`() {
        val edit = EmbeddedPartEditor.applySlideCommand(DocumentFamily.DRAW, three, 0, UnoCommand.IMPRESS_INSERT_SLIDE, emptyMap())!!
        assertEquals("Page 4", edit.parts[1].name)
        assertEquals(1, edit.currentPartIndex)
    }

    @Test
    fun `hiding and moving slides`() {
        val hidden = EmbeddedPartEditor.applySlideCommand(DocumentFamily.IMPRESS, three, 2, UnoCommand.IMPRESS_HIDE_SLIDE, emptyMap())!!
        assertFalse(hidden.parts[2].isVisible)

        val moved = EmbeddedPartEditor.applySlideCommand(
            DocumentFamily.IMPRESS,
            three,
            0,
            UnoCommand.IMPRESS_MOVE_SLIDE,
            mapOf("TargetIndex" to UnoArgValue.Int32(2)),
        )!!
        assertEquals(listOf("B", "C", "A"), moved.parts.map { it.name })
        assertEquals(2, moved.currentPartIndex)

        assertNull(
            EmbeddedPartEditor.applySlideCommand(
                DocumentFamily.IMPRESS,
                three,
                1,
                UnoCommand.IMPRESS_MOVE_SLIDE,
                mapOf("TargetIndex" to UnoArgValue.Int32(1)),
            ),
        )
    }

    @Test
    fun `unrelated commands are not handled`() {
        assertNull(EmbeddedPartEditor.applyCalcSheetCommand(three, 0, UnoCommand.BOLD, emptyMap()))
        assertNull(EmbeddedPartEditor.applySlideCommand(DocumentFamily.IMPRESS, three, 0, UnoCommand.BOLD, emptyMap()))
    }
}
