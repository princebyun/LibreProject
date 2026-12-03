package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class CalcSpreadsheetStateTest {

    @Test
    fun columnIndexToLabel_handlesSingleDoubleAndBoundaryIndices() {
        assertEquals("", CalcSpreadsheetState.columnIndexToLabel(-1))
        assertEquals("A", CalcSpreadsheetState.columnIndexToLabel(0))
        assertEquals("Z", CalcSpreadsheetState.columnIndexToLabel(25))
        assertEquals("AA", CalcSpreadsheetState.columnIndexToLabel(26))
        assertEquals("AZ", CalcSpreadsheetState.columnIndexToLabel(51))
        assertEquals("BA", CalcSpreadsheetState.columnIndexToLabel(52))
    }

    @Test
    fun twipsToHundredthsMm_andCustomHeaderOverrides_computeAccurately() {
        // 1440 twips = 1 inch = 25.4 mm = 2540 (1/100 mm)
        assertEquals(2540L, CalcSpreadsheetState.twipsToHundredthsMm(1440L))
        assertEquals(0L, CalcSpreadsheetState.twipsToHundredthsMm(-50L))

        val state = CalcSpreadsheetState(
            columnWidthsTwips = mapOf(2 to 2400L),
            rowHeightsTwips = mapOf(5 to 600L),
        )
        assertEquals(CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS, state.columnWidthTwips(0))
        assertEquals(2400L, state.columnWidthTwips(2))
        assertEquals(CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS, state.rowHeightTwips(0))
        assertEquals(600L, state.rowHeightTwips(5))
    }
}
