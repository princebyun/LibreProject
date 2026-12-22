package com.libreproject.feature.suite.calc

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcFunctionSuggestionsTest {

    private fun names(text: String, caret: Int = text.length) =
        CalcFunctionSuggestions.forField(TextFieldValue(text, TextRange(caret))).map { it.name }

    @Test
    fun forField_completesTheNameBeforeTheCaret() {
        assertEquals(listOf("SUM", "SUMIF", "SUMIFS"), names("=su"))
        assertEquals(listOf("SUMIF", "SUMIFS"), names("=IF(A1>0; sumi"))
        assertEquals(listOf("COUNT", "COUNTA", "COUNTIF"), names("=1+COUN+B2", caret = 7))
    }

    @Test
    fun forField_staysQuietWhereNoFunctionIsTyped() {
        for (text in listOf("su", "=", "=1", "=\$A", "=Sheet1.A", "=\"su", "=SUM(A1", "=B12")) {
            assertTrue(text, names(text).isEmpty())
        }
        assertTrue(names("=SUM(A1)", caret = 4).isEmpty())
        assertTrue(names("=SUM", caret = 2).isEmpty())
    }

    @Test
    fun complete_putsTheCaretInsideTheBracket() {
        val sum = CALC_FUNCTION_CATALOG.first { it.name == "SUM" }
        val completed = CalcFunctionSuggestions.complete(TextFieldValue("=1+su+B2", TextRange(5)), sum)
        assertEquals("=1+SUM(+B2", completed.text)
        assertEquals(TextRange(7), completed.selection)
    }
}
