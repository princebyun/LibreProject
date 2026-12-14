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
    }
}
