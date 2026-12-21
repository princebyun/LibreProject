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
    fun `clause keywords inside a quoted literal never split the statement`() {
        // No real WHERE: every row gets the text, none is filtered by the quoted "WHERE ID = 3".
        val (updated, update) = OdbSqlEngine.execute(tables, "UPDATE ITEMS SET NAME = 'see WHERE ID = 3'")
        assertFalse(update.message, update.isError)
        assertEquals(tables.single().rows.size, update.affectedRows)
        assertTrue(updated.single().rows.all { it[1] == "see WHERE ID = 3" })

        val (_, select) = OdbSqlEngine.execute(tables, "SELECT ID FROM ITEMS WHERE NAME = 'x ORDER BY ID' LIMIT 3")
        assertFalse(select.message, select.isError)
        assertTrue(select.rows.isEmpty())

        val (_, delete) = OdbSqlEngine.execute(tables, "DELETE FROM ITEMS WHERE NAME = 'it''s WHERE' OR ID = 2")
        assertFalse(delete.message, delete.isError)
        assertEquals(1, delete.affectedRows)

        val (inserted, insert) = OdbSqlEngine.execute(tables, "INSERT INTO ITEMS VALUES ('7', 'a) VALUES (b', '1')")
        assertFalse(insert.message, insert.isError)
        assertEquals("a) VALUES (b", inserted.single().rows.last()[1])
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

    @Test
    fun `unicode Hangul table and column identifiers work across DDL and DML`() {
        val (created, createRes) = OdbSqlEngine.execute(
            emptyList(),
            "CREATE TABLE 재고_목록 (번호 INTEGER PRIMARY KEY, 상품명 TEXT, 수량 INTEGER)",
        )
        assertFalse(createRes.message, createRes.isError)
        assertEquals("재고_목록", created.single().name)

        val (inserted, insertRes) = OdbSqlEngine.execute(
            created,
            "INSERT INTO 재고_목록 (번호, 상품명, 수량) VALUES ('1', '노트북', '15')",
        )
        assertFalse(insertRes.message, insertRes.isError)

        val (updated, updateRes) = OdbSqlEngine.execute(
            inserted,
            "UPDATE 재고_목록 SET 수량 = '22' WHERE 상품명 = '노트북'",
        )
        assertFalse(updateRes.message, updateRes.isError)
        assertEquals(1, updateRes.affectedRows)

        val (_, selectRes) = OdbSqlEngine.execute(
            updated,
            "SELECT 상품명, 수량 FROM 재고_목록 WHERE 수량 >= 20 ORDER BY 수량 DESC",
        )
        assertFalse(selectRes.message, selectRes.isError)
        assertEquals(listOf(listOf("노트북", "22")), selectRes.rows)

        val (afterDelete, deleteRes) = OdbSqlEngine.execute(
            updated,
            "DELETE FROM 재고_목록 WHERE 번호 = 1",
        )
        assertFalse(deleteRes.message, deleteRes.isError)
        assertTrue(afterDelete.single().rows.isEmpty())
    }

    @Test
    fun `ORDER BY on 64 mixed numeric and text rows uses total order without TimSort crash`() {
        // Classic non-transitive cycle under naive numeric/text comparison: "9" < "10" < "5a" < "9".
        // TimSort checks transitivity once row count >= 32 (MIN_MERGE).
        val cycle = listOf("9", "10", "5a", "2", "100", "-3.5", "alpha", "Beta", "", "0")
        val mixedRows = (0 until 64).map { idx -> listOf(idx.toString(), cycle[idx % cycle.size]) }
        val mixedTable = OdbTableData(
            name = "MIXED",
            columns = listOf(
                OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
                OdbColumnSpec("VAL", "TEXT"),
            ),
            rows = mixedRows,
        )

        val (_, ascRes) = OdbSqlEngine.execute(listOf(mixedTable), "SELECT VAL FROM MIXED ORDER BY VAL ASC")
        assertFalse(ascRes.message, ascRes.isError)
        assertEquals(64, ascRes.rows.size)
        val ascVals = ascRes.rows.map { it.single() }
        // Numbers come first in numeric order (-3.5, 0, 2, 9, 10, 100), followed by text ("", "5a", "alpha", "Beta").
        assertEquals("-3.5", ascVals.first())
        assertEquals("Beta", ascVals.last())
        assertTrue(ascVals.indexOf("9") < ascVals.indexOf("10"))
        assertTrue(ascVals.indexOf("100") < ascVals.indexOf(""))
        assertTrue(ascVals.indexOf("") < ascVals.indexOf("5a"))

        val (_, descRes) = OdbSqlEngine.execute(listOf(mixedTable), "SELECT VAL FROM MIXED ORDER BY VAL DESC")
        assertFalse(descRes.message, descRes.isError)
        assertEquals(64, descRes.rows.size)
        assertEquals("Beta", descRes.rows.first().single())
        assertEquals("-3.5", descRes.rows.last().single())
    }

    @Test
    fun `deeply nested WHERE clauses fail cleanly instead of overflowing the stack`() {
        val deepParens = "(".repeat(80) + "ID = 1" + ")".repeat(80)
        val (nextParens, parensRes) = OdbSqlEngine.execute(tables, "SELECT ID FROM ITEMS WHERE $deepParens")
        assertTrue(parensRes.isError)
        assertSame(tables, nextParens)

        val deepNot = "NOT ".repeat(80) + "ID = 1"
        val (nextNot, notRes) = OdbSqlEngine.execute(tables, "DELETE FROM ITEMS WHERE $deepNot")
        assertTrue(notRes.isError)
        assertSame(tables, nextNot)
    }
}
