package com.libreproject.feature.editorshell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CellReferenceTest {

    @Test
    fun isCellReference_takesOnlyCellsEverySheetHas() {
        for (cell in listOf("A1", "b12", "\$C\$3", "A1:D9", "XFD1048576")) assertTrue(cell, CellTextEntry.isCellReference(cell))
        for (other in listOf("", "Budget", "XFE1", "A0", "A1048577", "Sheet2.A1", "A1:", "A1:B2:C3")) {
            assertFalse(other, CellTextEntry.isCellReference(other))
        }
    }
}
