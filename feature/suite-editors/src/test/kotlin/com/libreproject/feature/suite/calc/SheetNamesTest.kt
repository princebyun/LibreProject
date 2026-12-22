package com.libreproject.feature.suite.calc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SheetNamesTest {

    @Test
    fun nextSheetName_skipsNamesLeftByDeletedSheets() {
        assertEquals("Sheet3", nextSheetName(listOf("Sheet1", "Sheet2")))
        assertEquals("Sheet4", nextSheetName(listOf("Sheet1", "sheet3")))
        assertEquals("Sheet1", nextSheetName(emptyList()))
    }

    @Test
    fun sheetNameProblem_namesWhatCalcRefuses() {
        assertEquals(SheetNameProblem.TAKEN, sheetNameProblem(" summary ", listOf("Summary")))
        assertEquals(SheetNameProblem.FORBIDDEN_CHARACTER, sheetNameProblem("Q1/Q2", emptyList()))
        assertEquals(SheetNameProblem.FORBIDDEN_CHARACTER, sheetNameProblem("'Q1", emptyList()))
        assertNull(sheetNameProblem("Q1's", listOf("Summary")))
        assertNull(sheetNameProblem("", listOf("Summary")))
    }
}
