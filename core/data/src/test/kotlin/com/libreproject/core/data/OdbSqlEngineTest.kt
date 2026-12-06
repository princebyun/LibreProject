package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OdbSqlEngineTest {

    private val items = OdbTableData(
        name = "ITEMS",
        columns = listOf(
            OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
            OdbColumnSpec("NAME", "TEXT"),
            OdbColumnSpec("QTY", "INTEGER"),
        ),
        rows = listOf(
            listOf("1", "Apple", "5"),
            listOf("2", "Banana", "14"),
            listOf("3", "Cherry", "100"),
            listOf("4", "Rock AND Roll", "0"),
            listOf("5", "O'Brien", "20"),
        ),
    )
    private val tables = listOf(items)

    private fun ids(sql: String): List<String> {
        val (_, result) = OdbSqlEngine.execute(tables, sql)
        assertFalse(result.message, result.isError)
        return result.rows.map { it.first() }
    }

    @Test
    fun `AND narrows numerically instead of matching almost every row`() {
        assertEquals(listOf("2"), ids("SELECT ID FROM ITEMS WHERE QTY > 10 AND QTY < 20"))
    }

    @Test
    fun `DELETE with AND only removes the matching rows`() {
        val (next, result) = OdbSqlEngine.execute(tables, "DELETE FROM ITEMS WHERE ID <> 1 AND QTY = 0")
        assertFalse(result.isError)
        assertEquals(1, result.affectedRows)
        assertEquals(listOf("1", "2", "3", "5"), next.single().rows.map { it.first() })
    }

    @Test
    fun `OR, NOT and parentheses follow SQL precedence`() {
        assertEquals(listOf("1", "3"), ids("SELECT ID FROM ITEMS WHERE QTY < 10 AND ID = 1 OR QTY >= 100"))
        assertEquals(listOf("1", "4"), ids("SELECT ID FROM ITEMS WHERE (QTY < 10 OR QTY >= 100) AND NOT ID = 3"))
        assertEquals(listOf("1", "3", "5"), ids("SELECT ID FROM ITEMS WHERE NAME NOT LIKE '%an%' AND NOT (ID = 4)"))
    }

    @Test
    fun `AND inside a quoted literal is text, and doubled quotes are unescaped`() {
        assertEquals(listOf("4"), ids("SELECT ID FROM ITEMS WHERE NAME = 'rock and roll'"))
        assertEquals(listOf("5"), ids("SELECT ID FROM ITEMS WHERE NAME = 'O''Brien'"))
        assertEquals(listOf("2"), ids("""SELECT ID FROM ITEMS WHERE "QTY" = 14"""))

        val (afterInsert, insert) = OdbSqlEngine.execute(tables, "INSERT INTO ITEMS VALUES ('6', 'D''Arcy', '1')")
        assertFalse(insert.isError)
        assertEquals("D'Arcy", afterInsert.single().rows.last()[1])
        val (afterUpdate, update) = OdbSqlEngine.execute(tables, "UPDATE ITEMS SET NAME = 'It''s' WHERE ID = 1")
        assertFalse(update.isError)
        assertEquals("It's", afterUpdate.single().rows.first()[1])
    }

    @Test
    fun `clauses that are not fully understood fail without changing any row`() {
        val unsafe = listOf(
            "DELETE FROM ITEMS WHERE QTY > 10 AND",
            "DELETE FROM ITEMS WHERE (QTY > 10",
            "DELETE FROM ITEMS WHERE NAME = 'unterminated",
            "DELETE FROM ITEMS WHERE MISSING = 1",
            "DELETE FROM ITEMS WHERE QTY > 10 XOR QTY < 20",
            "DELETE FROM ITEMS WHERE NAME = Apple Pie",
            "UPDATE ITEMS SET QTY = 0 WHERE QTY BETWEEN 1 AND 10",
        )
        for (sql in unsafe) {
            val (next, result) = OdbSqlEngine.execute(tables, sql)
            assertTrue(sql, result.isError)
            assertSame(sql, tables, next)
        }
    }

    @Test
    fun `existing single conditions keep working`() {
        assertEquals(listOf("2", "3", "5"), ids("SELECT ID FROM ITEMS WHERE QTY >= 14"))
        assertEquals(listOf("2"), ids("SELECT ID FROM ITEMS WHERE NAME LIKE 'b%'"))
        assertEquals(listOf("4"), ids("SELECT ID FROM ITEMS WHERE ID = '4'"))
        assertEquals(listOf("1"), ids("SELECT ID FROM ITEMS WHERE NAME = Apple"))
        assertEquals(listOf("4"), ids("SELECT ID FROM ITEMS WHERE QTY = -0"))
    }
}
