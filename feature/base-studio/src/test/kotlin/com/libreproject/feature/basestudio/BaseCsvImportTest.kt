package com.libreproject.feature.basestudio

import com.libreproject.core.data.CsvContent
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BaseCsvImportTest {

    private fun csv(vararg records: List<String>) = CsvContent("file", records.toList())

    @Test
    fun newTable_getsUsableColumnNames_andRowsOfOneLength() {
        val content = csv(listOf("이름", "", "이름", "a b"), listOf("1"), listOf("2", "x", "y", "z", "extra"))
        val table = csvAsNewTable(content, hasHeader = true, name = "T")
        assertEquals(listOf("이름", "COL2", "이름_2", "a_b", "COL5"), table.columns.map { it.name })
        assertEquals(listOf(listOf("1", "", "", "", ""), listOf("2", "x", "y", "z", "extra")), table.rows)
        assertTrue(table.columns.first().isPrimaryKey)

        val withoutHeader = csvAsNewTable(csv(listOf("1", "a"), listOf("1", "b")), hasHeader = false, name = "T")
        assertEquals(listOf("COL1", "COL2"), withoutHeader.columns.map { it.name })
        assertEquals(2, withoutHeader.rows.size)
        // A repeated value cannot identify a row.
        assertFalse(withoutHeader.columns.first().isPrimaryKey)
    }

    @Test
    fun appending_matchesColumnsByName_elseByPosition() {
        val table = OdbTableData("T", listOf(OdbColumnSpec("ID"), OdbColumnSpec("NAME")), listOf(listOf("1", "a")))

        val named = csv(listOf("name", "color", "id"), listOf("b", "red", "2"))
        assertEquals(listOf("2", "b"), csvAppendedTo(table, named, hasHeader = true).rows.last())
        assertEquals(1, csvIgnoredColumnCount(named, hasHeader = true, table = table))

        val otherNames = csv(listOf("번호", "이름"), listOf("3", "c"))
        assertEquals(listOf("3", "c"), csvAppendedTo(table, otherNames, hasHeader = true).rows.last())
        assertEquals(0, csvIgnoredColumnCount(otherNames, hasHeader = true, table = table))

        val short = csv(listOf("4"))
        assertEquals(listOf("4", ""), csvAppendedTo(table, short, hasHeader = false).rows.last())
    }
}
