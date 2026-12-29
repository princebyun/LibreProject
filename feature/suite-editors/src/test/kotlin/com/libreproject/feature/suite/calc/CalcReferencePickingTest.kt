package com.libreproject.feature.suite.calc

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcReferencePickingTest {

    private fun canPick(formula: String, cursor: Int = formula.length, pickedStart: Int? = null) =
        CalcReferencePicking.canPick(formula, cursor, pickedStart)

    @Test
    fun addressesGoOnlyWhereTheFormulaHasAPlaceForThem() {
        listOf("=", "=A1+", "=SUM(", "=SUM(A1; ", "=A1:").forEach { assertTrue(it, canPick(it)) }
        listOf("", "12", "SUM(", "=A1", "=SUM(A1)", "=\"a+").forEach { assertFalse(it, canPick(it)) }
        assertTrue(canPick("=SUM()", cursor = 5))
        assertFalse("would run into B1", canPick("=A1+B1", cursor = 4))
        assertFalse("before the =", canPick("=A1", cursor = 0))
        assertTrue("just picked", canPick("=A1", pickedStart = 1))
    }

    @Test
    fun pickedAddressIsReplacedByTheNextOne() {
        val first = CalcReferencePicking.pick("=SUM()", cursor = 5, pickedStart = null, address = "B2", sheetName = null)
        assertEquals(CalcReferencePicking.Picked("=SUM(B2)", cursor = 7, pickedStart = 5), first)
        val second = CalcReferencePicking.pick(first.formula, first.cursor, first.pickedStart, "C10", sheetName = null)
        assertEquals("=SUM(C10)", second.formula)
        assertEquals(8, second.cursor)
    }

    @Test
    fun otherSheetsAreNamed_exceptAtTheEndOfARange() {
        fun pick(formula: String) =
            CalcReferencePicking.pick(formula, formula.length, pickedStart = null, address = "B2", sheetName = "Kim's").formula
        assertEquals("=\$'Kim''s'.B2", pick("="))
        assertEquals("=\$'Kim''s'.A1:B2", pick("=\$'Kim''s'.A1:"))
    }

    @Test
    fun caretStaysBehindAReplacedAddress() {
        val field = TextFieldValue("=SUM(B2)+1", TextRange(7))
        assertEquals(TextRange(8), reconcileFormulaFieldValue(field, "=SUM(C10)+1", pickedEnd = 8).selection)
    }
}
