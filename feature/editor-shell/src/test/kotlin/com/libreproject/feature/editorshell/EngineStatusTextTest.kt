package com.libreproject.feature.editorshell

import com.libreproject.core.model.CalcSelectionSummary
import com.libreproject.core.model.LineSpacing
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.WordCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineStatusTextTest {

    @Test
    fun `word count tells the selection from the document`() {
        assertEquals(WordCount(1234, 5678901, false), EngineStatusText.wordCount("1,234 words, 5,678,901 characters"))
        assertEquals(WordCount(1, 1, false), EngineStatusText.wordCount("1 word, 1 character"))
        assertEquals(WordCount(3, 15, true), EngineStatusText.wordCount("Selected: 3 words, 15 characters"))
        assertNull(EngineStatusText.wordCount(""))
    }

    @Test
    fun `cell summary keeps the engine's number format`() {
        assertEquals(CalcSelectionSummary("6", "2"), EngineStatusText.calcSummary("Average: 2; Sum: 6"))
        assertEquals(
            CalcSelectionSummary("₩1,234,500", "₩411,500"),
            EngineStatusText.calcSummary("Average: ₩411,500; Sum: ₩1,234,500"),
        )
        assertEquals(CalcSelectionSummary("27:30:00", "09:10:00"), EngineStatusText.calcSummary("Average: 09:10:00; Sum: 27:30:00"))
        assertEquals("no numbers selected", CalcSelectionSummary("0", null), EngineStatusText.calcSummary("Average: ; Sum: 0"))
        assertNull(EngineStatusText.calcSummary("Error: Division by zero"))
        assertNull(EngineStatusText.calcSummary(""))
    }

    @Test
    fun `reported colors and line spacing reach the toolbar`() {
        fun EditorUiState.on(command: UnoCommand, state: String) = EditorLokEventReducer.applyUnoState(this, command, state)

        val colored = EditorUiState()
            .on(UnoCommand.CHAR_COLOR, "16711680")
            .on(UnoCommand.CHAR_BACK_COLOR, "0")
            .on(UnoCommand.CALC_BACKGROUND_COLOR, "65535")
        assertEquals(0xFF0000, colored.formattingState.fontColorRgb)
        assertEquals("black is a color, not none", 0, colored.formattingState.highlightRgb)
        assertEquals(0x00FFFF, colored.formattingState.cellBackgroundRgb)
        assertNull(colored.on(UnoCommand.CHAR_COLOR, "-1").formattingState.fontColorRgb)

        // Moving from 1.5 to double: the engine may report the new one before the old one's "off".
        val spaced = EditorUiState()
            .on(UnoCommand.SPACE_PARA_15, "true")
            .on(UnoCommand.SPACE_PARA_2, "true")
            .on(UnoCommand.SPACE_PARA_15, "false")
        assertEquals(LineSpacing.DOUBLE, spaced.formattingState.lineSpacing)
        assertNull(spaced.on(UnoCommand.SPACE_PARA_2, "false").formattingState.lineSpacing)
    }
}
