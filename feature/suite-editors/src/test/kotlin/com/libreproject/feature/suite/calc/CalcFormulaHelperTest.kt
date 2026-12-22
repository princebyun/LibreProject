package com.libreproject.feature.suite.calc

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Test

class CalcFormulaHelperTest {

    @Test
    fun insertFunctionIntoFormula_handlesBlankActiveFormulaAndPlainValue() {
        assertEquals("=SUM(", insertFunctionIntoFormula("", "sum"))
        assertEquals("=A1+AVERAGE(", insertFunctionIntoFormula("=A1+", "AVERAGE"))
        assertEquals("=A1+SUM(", insertFunctionIntoFormula("=A1", "SUM"))
        assertEquals("=SUM(A1:A5)+AVERAGE(", insertFunctionIntoFormula("=SUM(A1:A5)", "average"))
        assertEquals("=IF(A1>0;SUM(", insertFunctionIntoFormula("=IF(A1>0;", "SUM"))
        assertEquals("=IF(A1>0; SUM(", insertFunctionIntoFormula("=IF(A1>0; ", "SUM"))
        assertEquals("=ROUND(42.5)", insertFunctionIntoFormula("42.5", "ROUND"))
        assertEquals("=A1", insertFunctionIntoFormula("=A1", "   "))
    }

    @Test
    fun reconcileFormulaFieldValue_movesCaretToEndOnExternalInsertAndPreservesLocalCursor() {
        // Inserting "=SUM(" from the Function Wizard moves stale caret (0) to index 5 (after '(').
        val initial = TextFieldValue(text = "", selection = TextRange(0))
        val afterWizard = reconcileFormulaFieldValue(initial, "=SUM(")
        assertEquals("=SUM(", afterWizard.text)
        assertEquals(TextRange(5), afterWizard.selection)

        // While user is moving the cursor manually within identical text, selection is preserved.
        val userPositioned = TextFieldValue(text = "=SUM(A1:A5)", selection = TextRange(5))
        val preserved = reconcileFormulaFieldValue(userPositioned, "=SUM(A1:A5)")
        assertEquals(TextRange(5), preserved.selection)

        // A function inserted in the middle leaves the caret right behind it, before the rest.
        val middle = TextFieldValue(text = "=A1+B1", selection = TextRange(4))
        assertEquals(TextRange(8), reconcileFormulaFieldValue(middle, "=A1+SUM(B1").selection)
        // Another cell's formula is no insertion.
        assertEquals(TextRange(6), reconcileFormulaFieldValue(middle, "=C1+D1").selection)
    }

    @Test
    fun insertFunctionIntoFormula_insertsAtTheCursor() {
        assertEquals("=A1+SUM(B1", insertFunctionIntoFormula("=A1+B1", "SUM", cursor = 4))
        assertEquals("=A1+SUM(+B1", insertFunctionIntoFormula("=A1+B1", "SUM", cursor = 3))
        assertEquals("=SUM(A1", insertFunctionIntoFormula("=A1", "SUM", cursor = 0))
        assertEquals("=A1+SUM(", insertFunctionIntoFormula("=A1", "SUM", cursor = 99))
    }
}
