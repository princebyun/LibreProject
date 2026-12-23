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
        assertEquals("ZZ", CalcSpreadsheetState.columnIndexToLabel(701))
        assertEquals("AAA", CalcSpreadsheetState.columnIndexToLabel(702))
        assertEquals("XFD", CalcSpreadsheetState.columnIndexToLabel(CalcSpreadsheetState.LAST_COLUMN_INDEX))
    }

    @Test
    fun twipsToHundredthsMm_convertsAndNeverGoesNegative() {
        // 1440 twips = 1 inch = 25.4 mm = 2540 (1/100 mm)
        assertEquals(2540L, CalcSpreadsheetState.twipsToHundredthsMm(1440L))
        assertEquals(0L, CalcSpreadsheetState.twipsToHundredthsMm(-50L))
    }
}
