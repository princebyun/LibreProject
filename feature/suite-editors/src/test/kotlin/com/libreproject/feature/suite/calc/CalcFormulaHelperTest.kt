package com.libreproject.feature.suite.calc

import org.junit.Assert.assertEquals
import org.junit.Test

class CalcFormulaHelperTest {

    @Test
    fun insertFunctionIntoFormula_handlesBlankActiveFormulaAndPlainValue() {
        assertEquals("=SUM(", insertFunctionIntoFormula("", "sum"))
        assertEquals("=A1+AVERAGE(", insertFunctionIntoFormula("=A1+", "AVERAGE"))
        assertEquals("=ROUND(42.5)", insertFunctionIntoFormula("42.5", "ROUND"))
        assertEquals("=A1", insertFunctionIntoFormula("=A1", "   "))
    }
}
