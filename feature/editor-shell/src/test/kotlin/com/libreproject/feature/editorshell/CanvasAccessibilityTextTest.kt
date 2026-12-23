package com.libreproject.feature.editorshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CanvasAccessibilityTextTest {

    @Test
    fun cellText_isOneLineOfLimitedLengthAndNothingForAnEmptyCell() {
        assertNull(spokenCellText(""))
        assertNull(spokenCellText(" \n\t"))
        assertEquals("=SUM(A1:A3)", spokenCellText("=SUM(A1:A3)"))
        assertEquals("first second", spokenCellText("first\nsecond "))
        assertEquals("a".repeat(MAX_SPOKEN_CELL_CHARS), spokenCellText("a".repeat(MAX_SPOKEN_CELL_CHARS)))
        assertEquals("a".repeat(MAX_SPOKEN_CELL_CHARS) + "…", spokenCellText("a".repeat(MAX_SPOKEN_CELL_CHARS + 1)))
    }
}
