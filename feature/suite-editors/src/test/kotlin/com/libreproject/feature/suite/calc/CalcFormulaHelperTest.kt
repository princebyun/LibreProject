package com.libreproject.feature.suite.calc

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
}
