package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSqlQueryResult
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

    private fun idsOrderedByValue(direction: String, vararg values: String?): List<Int> {
        val table = OdbTableData(
            name = "T",
            columns = listOf(OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true), OdbColumnSpec("VAL", "TEXT")),
            rows = values.mapIndexed { index, value -> listOfNotNull("${index + 1}", value) },
        )
        val (_, result) = OdbSqlEngine.execute(listOf(table), "SELECT ID FROM T ORDER BY VAL $direction")
        assertFalse(result.message, result.isError)
        return result.rows.map { it.single().toInt() }
    }

    @Test
    fun `ORDER BY keeps table order for equal values in both directions`() {
        // The last row has no value at all, which counts as empty text.
        val values = arrayOf("2", "2.0", "b", "B", "10", null)
        assertEquals(listOf(1, 2, 5, 6, 3, 4), idsOrderedByValue("ASC", *values))
        assertEquals(listOf(3, 4, 6, 5, 1, 2), idsOrderedByValue("DESC", *values))
    }

    @Test
    fun `ORDER BY takes every number format for a number`() {
        assertEquals(
            listOf(3, 2, 6, 5, 4, 1),
            idsOrderedByValue("ASC", "NaN", "0", "-0", "Infinity", "1e3", " 7 "),
        )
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

    @Test
    fun `statements may be written over several lines`() {
        assertEquals(listOf("2", "3"), ids("SELECT\n  ID\nFROM ITEMS\nWHERE QTY >= 14\n  AND\n  ID <= 3"))
        val (_, wide) = OdbSqlEngine.execute(tables, "select ID,\n       NAME\nfrom ITEMS\nlimit 1;")
        assertFalse(wide.message, wide.isError)
        assertEquals(listOf("ID", "NAME"), wide.columns)
        val (_, update) = OdbSqlEngine.execute(tables, "UPDATE ITEMS\nSET NAME = 'x',\n    QTY = 1\nWHERE ID = 1\n  OR ID = 2")
        assertFalse(update.message, update.isError)
        assertEquals(2, update.affectedRows)
    }

    @Test
    fun `quoted names work in every statement, whatever they contain`() {
        fun run(from: List<OdbTableData>, sql: String): Pair<List<OdbTableData>, OdbSqlQueryResult> =
            OdbSqlEngine.execute(from, sql).also { (_, result) -> assertFalse("$sql: ${result.message}", result.isError) }

        val (created, _) = run(
            emptyList(),
            """CREATE TABLE "Order (new)" ("No" INTEGER, "Price, net" DECIMAL(10, 2), "from" TEXT, PRIMARY KEY ("No"))""",
        )
        assertEquals("Order (new)", created.single().name)
        assertEquals(listOf("No", "Price, net", "from"), created.single().columns.map { it.name })
        assertTrue(created.single().columns.first().isPrimaryKey)

        val (inserted, _) = run(created, """INSERT INTO "Order (new)" ("Price, net", "No", "from") VALUES (3.5, 1, 'a, (b')""")
        assertEquals(listOf("1", "3.5", "a, (b"), inserted.single().rows.single())
        val (updated, _) = run(inserted, """UPDATE "Order (new)" SET "Price, net" = 4, "from" = 'x = y' WHERE "No" = 1""")
        assertEquals(listOf("1", "4", "x = y"), updated.single().rows.single())
        val (_, selected) = run(updated, """SELECT "from", "Price, net" FROM "Order (new)" WHERE "from" LIKE 'x%' ORDER BY "Price, net" DESC""")
        assertEquals(listOf("from", "Price, net"), selected.columns)
        assertEquals(listOf(listOf("x = y", "4")), selected.rows)
        val (deleted, _) = run(updated, """DELETE FROM "Order (new)" WHERE "Price, net" > 3""")
        assertTrue(deleted.single().rows.isEmpty())
    }

    @Test
    fun `an unclosed quote or several value lists change nothing`() {
        for (sql in listOf(
            "INSERT INTO ITEMS VALUES ('9', 'O'Brien', '1')",
            "INSERT INTO ITEMS VALUES ('9', 'a', '1'), ('10', 'b', '1')",
            "UPDATE ITEMS SET NAME = 'open WHERE ID = 1",
        )) {
            val (next, result) = OdbSqlEngine.execute(tables, sql)
            assertTrue(sql, result.isError)
            assertSame(sql, tables, next)
        }
    }
}
