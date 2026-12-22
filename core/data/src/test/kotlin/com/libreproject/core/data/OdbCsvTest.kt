package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.StringReader
import java.io.StringWriter

class OdbCsvTest {

    private fun parse(text: String, separator: Char = ',') = OdbCsv.parse(StringReader(text), separator)

    @Test
    fun parse_readsQuotesLineEndsAndEmptyFields() {
        assertEquals(listOf(listOf("a", "b"), listOf("1", "")), parse("a,b\r\n1,\r\n"))
        assertEquals(listOf(listOf("x\ny", "say \"hi\"", "")), parse("\"x\ny\",\"say \"\"hi\"\"\",\"\""))
        assertEquals(listOf(listOf("a"), listOf("b")), parse("a\r\rb\n\n"))
        assertEquals(listOf(listOf("5\" pipe", "ok")), parse("5\" pipe;ok", separator = ';'))
        assertEquals(listOf(listOf("")), parse("\"\"\n"))
        assertEquals(emptyList<List<String>>(), parse(""))
    }

    @Test
    fun write_guardsFormulasButNotNumbers_andReadsBackTheSame() {
        val values = listOf(
            "=SUM(A1)", "+82-10-1234", "@cmd", "-2+3", "\t=1", "＝1", "'=x", "''+y",
            "-5", "+1.5", "-1,234.50", "-.5", "-3%", "-", "=", "plain", "'quoted'", "", "a,b", "1-2",
        )
        val table = OdbTableData("T", listOf(OdbColumnSpec("V")), values.map { listOf(it) })
        val out = StringWriter()
        assertEquals(8, OdbCsv.write(table, out))
        val lines = out.toString().split("\r\n")
        assertEquals("'=SUM(A1)", lines[1])
        assertEquals("-5", lines[9])
        assertEquals("\"-1,234.50\"", lines[11])
        assertEquals(listOf(listOf("V")) + table.rows, parse(out.toString()))
    }
}
