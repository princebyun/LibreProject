package com.libreproject.feature.suite

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.LineSpacing
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.testing.UnoContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FormattingColorControlsTest {

    @Test
    fun colorAndSpacingCommandsRunWhereTheirButtonsAre() {
        val textFamilies = listOf(DocumentFamily.WRITER, DocumentFamily.IMPRESS, DocumentFamily.DRAW)
        val color = UnoCommand.CHAR_COLOR
        (textFamilies + DocumentFamily.CALC).forEach { assertNull(UnoContract.violation(it, color, colorArgs(color, 0xFF0000))) }
        textFamilies.forEach { family ->
            assertNull(UnoContract.violation(family, UnoCommand.CHAR_BACK_COLOR, colorArgs(UnoCommand.CHAR_BACK_COLOR, null)))
            LineSpacing.entries.forEach { assertNull(UnoContract.violation(family, it.command)) }
        }
        val cell = UnoCommand.CALC_BACKGROUND_COLOR
        assertNull(UnoContract.violation(DocumentFamily.CALC, cell, colorArgs(cell, 0xFFFF00)))
    }

    @Test
    fun noColorIsSentAsMinusOne() {
        assertEquals(mapOf("Color.Color" to UnoArgValue.Int32(-1)), colorArgs(UnoCommand.CHAR_COLOR, null))
        assertEquals(mapOf("Color.Color" to UnoArgValue.Int32(0)), colorArgs(UnoCommand.CHAR_COLOR, 0))
    }

    @Test
    fun noPaletteOffersAColorTwice() {
        listOf(ColorPalettes.TEXT, ColorPalettes.BACKGROUND, ColorPalettes.SHEET_TAB).forEach { palette ->
            assertEquals(palette.size, palette.map { it.rgb }.toSet().size)
        }
    }
}
