package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import kotlinx.serialization.Serializable

@Serializable
internal data class SerializedOdbColumn(
    val name: String,
    val type: String = "TEXT",
    val isPrimaryKey: Boolean = false,
)

@Serializable
internal data class SerializedOdbTable(
    val name: String,
    val columns: List<SerializedOdbColumn>,
    val rows: List<List<String>>,
)

@Serializable
internal data class SerializedOdbPayload(
    val tables: List<SerializedOdbTable> = emptyList(),
)

/**
 * Pure Kotlin SQL engine supporting interactive Base Studio table queries & DML
 * (`SELECT`, `WHERE`, `ORDER BY`, `LIMIT`, `INSERT`, `UPDATE`, `DELETE`, `CREATE TABLE`).
 */
object OdbSqlEngine {

    fun execute(
        tables: List<OdbTableData>,
        rawSql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val sql = rawSql.trim().trimEnd(';').trim()
        if (sql.isEmpty()) {
            return tables to OdbSqlQueryResult(sql = rawSql, message = "SQL statement is empty", isError = true)
        }
        val upper = sql.uppercase()
        return when {
            upper.startsWith("SELECT ") -> executeSelect(tables, sql)
            upper.startsWith("INSERT ") -> executeInsert(tables, sql)
            upper.startsWith("UPDATE ") -> executeUpdate(tables, sql)
            upper.startsWith("DELETE ") -> executeDelete(tables, sql)
            upper.startsWith("CREATE TABLE ") -> executeCreateTable(tables, sql)
            else -> tables to OdbSqlQueryResult(
                sql = sql,
                message = "Unsupported SQL command. Supported: SELECT, INSERT, UPDATE, DELETE, CREATE TABLE.",
                isError = true,
            )
        }
    }

    private fun executeSelect(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^SELECT\s+(.+?)\s+FROM\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s+WHERE\s+(.+?))?(?:\s+ORDER\s+BY\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s+(ASC|DESC))?)?(?:\s+LIMIT\s+(\d+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid SELECT syntax", isError = true)

        val selectColsRaw = match.groupValues[1].trim()
        val tableName = match.groupValues[2].trim()
        val whereClause = match.groupValues[3].trim().takeIf { it.isNotEmpty() }
        val orderColName = match.groupValues[4].trim().takeIf { it.isNotEmpty() }
        val orderDir = match.groupValues[5].trim().uppercase().ifEmpty { "ASC" }
        val limit = match.groupValues[6].trim().toIntOrNull()

        val table = tables.firstOrNull { it.name.equals(tableName, ignoreCase = true) }
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Table not found: $tableName", isError = true)

        var workingRows = if (whereClause != null) {
            val predicate = parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid WHERE clause: $whereClause", isError = true)
            table.rows.filter(predicate)
        } else {
            table.rows
        }

        if (orderColName != null) {
            val sortIdx = table.columns.indexOfFirst { it.name.equals(orderColName, ignoreCase = true) }
            if (sortIdx < 0) {
                return tables to OdbSqlQueryResult(sql = sql, message = "Unknown ORDER BY column: $orderColName", isError = true)
            }
            val comparator = Comparator<List<String>> { a, b ->
                val va = a.getOrElse(sortIdx) { "" }
                val vb = b.getOrElse(sortIdx) { "" }
                val na = va.toDoubleOrNull()
                val nb = vb.toDoubleOrNull()
                if (na != null && nb != null) na.compareTo(nb) else va.compareTo(vb, ignoreCase = true)
            }
            workingRows = if (orderDir == "DESC") {
                workingRows.sortedWith(comparator.reversed())
            } else {
                workingRows.sortedWith(comparator)
            }
        }

        if (limit != null) {
            workingRows = workingRows.take(limit)
        }

        val colIndices: List<Int>
        val colHeaders: List<String>
        if (selectColsRaw == "*") {
            colIndices = table.columns.indices.toList()
            colHeaders = table.columns.map { it.name }
        } else {
            val requested = selectColsRaw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            colIndices = requested.map { req ->
                val idx = table.columns.indexOfFirst { it.name.equals(req, ignoreCase = true) }
                if (idx < 0) {
                    return tables to OdbSqlQueryResult(sql = sql, message = "Unknown column: $req", isError = true)
                }
                idx
            }
            colHeaders = colIndices.map { table.columns[it].name }
        }

        val projected = workingRows.map { row -> colIndices.map { idx -> row.getOrElse(idx) { "" } } }
        return tables to OdbSqlQueryResult(
            sql = sql,
            columns = colHeaders,
            rows = projected,
            affectedRows = projected.size,
            message = "${projected.size} rows returned",
        )
    }

    private fun executeInsert(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^INSERT\s+INTO\s+([A-Za-z_][A-Za-z0-9_]*)\s*(?:\(([^)]+)\))?\s*VALUES\s*\((.+)\)$""",
            option = RegexOption.IGNORE_CASE,
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid INSERT syntax", isError = true)

        val tableName = match.groupValues[1].trim()
        val explicitCols = match.groupValues[2].trim().takeIf { it.isNotEmpty() }
            ?.split(',')?.map { it.trim() }
        val values = splitSqlArgs(match.groupValues[3])

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(sql = sql, message = "Table not found: $tableName", isError = true)
        }
        val table = tables[tableIdx]
        val newRow = MutableList(table.columns.size) { "" }

        if (explicitCols != null) {
            if (explicitCols.size != values.size) {
                return tables to OdbSqlQueryResult(sql = sql, message = "Column count does not match VALUES count", isError = true)
            }
            for (i in explicitCols.indices) {
                val colIdx = table.columns.indexOfFirst { it.name.equals(explicitCols[i], ignoreCase = true) }
                if (colIdx < 0) {
                    return tables to OdbSqlQueryResult(sql = sql, message = "Unknown column: ${explicitCols[i]}", isError = true)
                }
                newRow[colIdx] = values[i]
            }
        } else {
            if (values.size != table.columns.size) {
                return tables to OdbSqlQueryResult(sql = sql, message = "Expected ${table.columns.size} values, got ${values.size}", isError = true)
            }
            values.forEachIndexed { idx, v -> newRow[idx] = v }
        }

        val updatedTable = table.copy(rows = table.rows + listOf(newRow.toList()))
        val nextTables = tables.toMutableList().apply { this[tableIdx] = updatedTable }
        return nextTables to OdbSqlQueryResult(sql = sql, affectedRows = 1, message = "1 row inserted into ${table.name}")
    }

    private fun executeUpdate(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^UPDATE\s+([A-Za-z_][A-Za-z0-9_]*)\s+SET\s+(.+?)(?:\s+WHERE\s+(.+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid UPDATE syntax", isError = true)

        val tableName = match.groupValues[1].trim()
        val setClause = match.groupValues[2].trim()
        val whereClause = match.groupValues[3].trim().takeIf { it.isNotEmpty() }

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(sql = sql, message = "Table not found: $tableName", isError = true)
        }
        val table = tables[tableIdx]
        val predicate: (List<String>) -> Boolean = if (whereClause != null) {
            parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid WHERE clause: $whereClause", isError = true)
        } else {
            { true }
        }

        val assignments = splitSqlArgs(setClause, stripQuotes = false).map { assign ->
            val eqIdx = assign.indexOf('=')
            if (eqIdx <= 0) {
                return tables to OdbSqlQueryResult(sql = sql, message = "Invalid SET assignment: $assign", isError = true)
            }
            val colName = assign.substring(0, eqIdx).trim()
            val colIdx = table.columns.indexOfFirst { it.name.equals(colName, ignoreCase = true) }
            if (colIdx < 0) {
                return tables to OdbSqlQueryResult(sql = sql, message = "Unknown column: $colName", isError = true)
            }
            val rawVal = unquoteSqlLiteral(assign.substring(eqIdx + 1).trim())
            colIdx to rawVal
        }

        var affected = 0
        val updatedRows = table.rows.map { row ->
            if (predicate(row)) {
                affected++
                val mutable = row.toMutableList()
                while (mutable.size < table.columns.size) mutable.add("")
                assignments.forEach { (colIdx, newVal) -> mutable[colIdx] = newVal }
                mutable.toList()
            } else {
                row
            }
        }
        val nextTables = tables.toMutableList().apply { this[tableIdx] = table.copy(rows = updatedRows) }
        return nextTables to OdbSqlQueryResult(sql = sql, affectedRows = affected, message = "$affected rows updated")
    }

    private fun executeDelete(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^DELETE\s+FROM\s+([A-Za-z_][A-Za-z0-9_]*)(?:\s+WHERE\s+(.+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid DELETE syntax", isError = true)

        val tableName = match.groupValues[1].trim()
        val whereClause = match.groupValues[2].trim().takeIf { it.isNotEmpty() }

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(sql = sql, message = "Table not found: $tableName", isError = true)
        }
        val table = tables[tableIdx]
        val predicate: (List<String>) -> Boolean = if (whereClause != null) {
            parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid WHERE clause: $whereClause", isError = true)
        } else {
            { true }
        }

        val remaining = table.rows.filterNot(predicate)
        val deleted = table.rows.size - remaining.size
        val nextTables = tables.toMutableList().apply { this[tableIdx] = table.copy(rows = remaining) }
        return nextTables to OdbSqlQueryResult(sql = sql, affectedRows = deleted, message = "$deleted rows deleted")
    }

    private fun executeCreateTable(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^CREATE\s+TABLE\s+([A-Za-z_][A-Za-z0-9_]*)\s*\((.+)\)$""",
            option = RegexOption.IGNORE_CASE,
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid CREATE TABLE syntax", isError = true)

        val tableName = match.groupValues[1].trim()
        if (tables.any { it.name.equals(tableName, ignoreCase = true) }) {
            return tables to OdbSqlQueryResult(sql = sql, message = "Table already exists: $tableName", isError = true)
        }
        val colDefs = match.groupValues[2].split(',').mapNotNull { def ->
            val tokens = def.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return@mapNotNull null
            val name = tokens[0]
            val type = tokens.getOrNull(1)?.uppercase() ?: "TEXT"
            val isPk = def.contains("PRIMARY KEY", ignoreCase = true)
            OdbColumnSpec(name = name, type = type, isPrimaryKey = isPk)
        }
        if (colDefs.isEmpty()) {
            return tables to OdbSqlQueryResult(sql = sql, message = "CREATE TABLE requires at least one column", isError = true)
        }
        val created = OdbTableData(name = tableName, columns = colDefs, rows = emptyList())
        return (tables + created) to OdbSqlQueryResult(
            sql = sql,
            affectedRows = 0,
            message = "Table $tableName created (${colDefs.size} columns)",
        )
    }

    private fun parseWherePredicate(table: OdbTableData, clause: String): ((List<String>) -> Boolean)? {
        val condRegex = Regex(
            """^([A-Za-z_][A-Za-z0-9_]*)\s*(=|!=|<>|>=|<=|>|<|LIKE)\s*(.+)$""",
            RegexOption.IGNORE_CASE,
        )
        val match = condRegex.matchEntire(clause.trim()) ?: return null
        val colName = match.groupValues[1].trim()
        val op = match.groupValues[2].trim().uppercase()
        val literal = unquoteSqlLiteral(match.groupValues[3].trim())
        val colIdx = table.columns.indexOfFirst { it.name.equals(colName, ignoreCase = true) }
        if (colIdx < 0) return null

        return { row ->
            val cell = row.getOrElse(colIdx) { "" }
            val cellNum = cell.toDoubleOrNull()
            val litNum = literal.toDoubleOrNull()
            when (op) {
                "=" -> if (cellNum != null && litNum != null) cellNum == litNum else cell.equals(literal, ignoreCase = true)
                "!=", "<>" -> if (cellNum != null && litNum != null) cellNum != litNum else !cell.equals(literal, ignoreCase = true)
                ">" -> if (cellNum != null && litNum != null) cellNum > litNum else cell.compareTo(literal, ignoreCase = true) > 0
                ">=" -> if (cellNum != null && litNum != null) cellNum >= litNum else cell.compareTo(literal, ignoreCase = true) >= 0
                "<" -> if (cellNum != null && litNum != null) cellNum < litNum else cell.compareTo(literal, ignoreCase = true) < 0
                "<=" -> if (cellNum != null && litNum != null) cellNum <= litNum else cell.compareTo(literal, ignoreCase = true) <= 0
                "LIKE" -> {
                    val regexPattern = buildString {
                        append('^')
                        for (ch in literal) {
                            when (ch) {
                                '%' -> append(".*")
                                '_' -> append('.')
                                else -> append(Regex.escape(ch.toString()))
                            }
                        }
                        append('$')
                    }
                    Regex(regexPattern, RegexOption.IGNORE_CASE).matches(cell)
                }
                else -> false
            }
        }
    }

    private fun splitSqlArgs(raw: String, stripQuotes: Boolean = true): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        for (ch in raw) {
            when {
                ch == '\'' -> {
                    inSingleQuote = !inSingleQuote
                    current.append(ch)
                }
                ch == ',' && !inSingleQuote -> {
                    val piece = current.toString().trim()
                    result += if (stripQuotes) unquoteSqlLiteral(piece) else piece
                    current.clear()
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) {
            val piece = current.toString().trim()
            result += if (stripQuotes) unquoteSqlLiteral(piece) else piece
        }
        return result
    }

    private fun unquoteSqlLiteral(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.length >= 2 &&
            ((trimmed.startsWith("'") && trimmed.endsWith("'")) ||
                (trimmed.startsWith("\"") && trimmed.endsWith("\"")))
        ) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
    }
}
