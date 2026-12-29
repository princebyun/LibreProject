package com.libreproject.core.data

import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSqlNotice
import com.libreproject.core.model.OdbSqlNoticeKind
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import java.math.BigDecimal
/**
 * Pure Kotlin SQL engine supporting interactive Base Studio table queries & DML
 * (`SELECT`, `WHERE`, `ORDER BY`, `LIMIT`, `INSERT`, `UPDATE`, `DELETE`, `CREATE TABLE`).
 */
object OdbSqlEngine {

    /** Unicode SQL identifier (supports Latin, Hangul, CJK, digits & underscore; cannot start with a digit). */
    private const val SQL_IDENTIFIER = """[\p{L}_][\p{L}\p{N}_]*"""

    /** A plain or `"quoted"` name, as it looks in [maskQuotedText]; read it with [identifierName]. */
    private const val SQL_NAME = """(?:"_+"|$SQL_IDENTIFIER)"""

    /** Statements may span lines anywhere, including inside a column list or a WHERE clause. */
    private val STATEMENT_OPTIONS = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)

    private fun notice(kind: OdbSqlNoticeKind, vararg args: String) = OdbSqlNotice(kind, args.toList())

    fun execute(
        tables: List<OdbTableData>,
        rawSql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val sql = rawSql.trim().trimEnd(';').trim()
        if (sql.isEmpty()) {
            return tables to OdbSqlQueryResult(
                sql = rawSql,
                message = "SQL statement is empty",
                notice = notice(OdbSqlNoticeKind.EMPTY),
                isError = true,
            )
        }
        val tokens = tokenizeSql(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Unterminated quote",
                notice = notice(OdbSqlNoticeKind.UNTERMINATED_QUOTE),
                isError = true,
            )
        if (tokens.any { it.isSymbol(";") }) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Multiple SQL statements are not supported",
                notice = notice(OdbSqlNoticeKind.MULTIPLE_STATEMENTS),
                isError = true,
            )
        }
        // User-typed SQL must never crash the app: an unexpected failure is an error result.
        return try {
            when {
                tokens.first().isWord("SELECT") -> executeSelect(tables, sql)
                tokens.first().isWord("INSERT") -> executeInsert(tables, sql)
                tokens.first().isWord("UPDATE") -> executeUpdate(tables, sql)
                tokens.first().isWord("DELETE") -> executeDelete(tables, sql)
                tokens.first().isWord("CREATE") -> executeCreateTable(tables, sql)
                else -> tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Unsupported SQL command. Supported: SELECT, INSERT, UPDATE, DELETE, CREATE TABLE.",
                    notice = notice(OdbSqlNoticeKind.UNSUPPORTED_COMMAND),
                    isError = true,
                )
            }
        } catch (e: RuntimeException) {
            tables to OdbSqlQueryResult(sql = sql, message = e.message ?: e.javaClass.simpleName, isError = true)
        }
    }

    /**
     * `true` when [rawSql] is an `UPDATE` or `DELETE` without a top-level `WHERE` clause (using the
     * same tokenizer as [execute], so `WHERE(ID=3)` counts as filtered and `'WHERE'` in quotes does not).
     */
    fun isUnfilteredMutation(rawSql: String): Boolean {
        val sql = rawSql.trim().trimEnd(';').trim()
        val tokens = tokenizeSql(sql) ?: return false
        if (tokens.isEmpty() || tokens.any { it.isSymbol(";") }) return false
        val first = tokens.first()
        if (!first.isWord("UPDATE") && !first.isWord("DELETE")) return false
        return findTopLevelKeyword(tokens, "WHERE") == null
    }

    /**
     * Parses a strict SQL decimal/integer literal (rejecting Java float suffixes like `10D`/`10F`
     * and avoiding IEEE-754 `Double` precision loss on 17+ digit IDs, #37).
     */
    fun parseExactNumber(raw: String): BigDecimal? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || !STRICT_SQL_NUMBER_REGEX.matches(trimmed)) return null
        return runCatching { BigDecimal(trimmed) }.getOrNull()
    }

    /**
     * Whether the column holds numbers: by its type, or, as tables made here and imported from CSV have
     * text columns only, by its values. One like `010` is a code, and makes the column text.
     */
    fun isNumericColumn(table: OdbTableData, columnIndex: Int): Boolean {
        if (table.columns[columnIndex].isNumericType) return true
        var hasNumber = false
        for (row in table.rows) {
            val cell = row.getOrElse(columnIndex) { "" }.trim()
            if (cell.isEmpty()) continue
            if (parseExactNumber(cell) == null || LEADING_ZERO_REGEX.containsMatchIn(cell)) return false
            hasNumber = true
        }
        return hasNumber
    }

    /** A cell value as ORDER BY compares it; only numeric columns parse numbers (#37). */
    private class SqlSortKey(val text: String, numericColumn: Boolean) {
        val number: BigDecimal? = if (numericColumn) parseExactNumber(text) else null
    }

    /**
     * ORDER BY total order for numeric columns: exact numbers numerically before non-numeric text
     * (case-insensitively). Always transitive so JDK TimSort never throws.
     */
    private val SQL_NUMERIC_ORDER: Comparator<SqlSortKey> = Comparator { a, b ->
        when {
            a.number != null && b.number != null -> a.number.compareTo(b.number)
            a.number != null -> -1
            b.number != null -> 1
            else -> a.text.compareTo(b.text, ignoreCase = true)
        }
    }

    /** ORDER BY total order for text columns: strictly case-insensitive lexicographic (#37). */
    private val SQL_TEXT_ORDER: Comparator<SqlSortKey> = Comparator { a, b ->
        a.text.compareTo(b.text, ignoreCase = true)
    }

    /**
     * Returns `true` when [candidateRow] collides on a non-empty primary key tuple with another
     * row in [table] (excluding [excludeRowIndex] during `UPDATE`, #57).
     */
    fun hasDuplicatePrimaryKey(
        table: OdbTableData,
        candidateRow: List<String>,
        excludeRowIndex: Int = -1,
    ): Boolean {
        val key = primaryKeyOf(table, candidateRow) ?: return false
        return table.rows.withIndex().any { (index, row) -> index != excludeRowIndex && primaryKeyOf(table, row) == key }
    }

    /** Whether a row of [after] took a key another one has. Duplicates [before] had already do not count. */
    fun addsDuplicatePrimaryKey(before: OdbTableData, after: OdbTableData): Boolean {
        if (after.columns.none { it.isPrimaryKey }) return false
        val keys = after.rows.map { primaryKeyOf(after, it) }
        val counts = keys.groupingBy { it }.eachCount()
        return keys.withIndex().any { (index, key) ->
            key != null && counts.getValue(key) > 1 && before.rows.getOrNull(index)?.let { primaryKeyOf(before, it) } != key
        }
    }

    /** The key of [row] in a form that is equal for equal keys, `null` without one. */
    private fun primaryKeyOf(table: OdbTableData, row: List<String>): List<Any>? {
        val key = table.columns.withIndex().filter { it.value.isPrimaryKey }.map { (index, column) ->
            val cell = row.getOrElse(index) { "" }
            val number = if (column.isNumericType) parseExactNumber(cell) else null
            number?.stripTrailingZeros() ?: cell.lowercase()
        }
        return key.takeUnless { cells -> cells.all { it == "" } }
    }

    private fun executeSelect(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^SELECT\s+(.+?)\s+FROM\s+($SQL_NAME)(?:\s+WHERE(?:\s+|(?=\())(.+?))?(?:\s+ORDER\s+BY\s+($SQL_NAME)(?:\s+(ASC|DESC))?)?(?:\s+LIMIT\s+(\d+))?$""",
            options = STATEMENT_OPTIONS,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid SELECT syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "SELECT"),
                isError = true,
            )

        val selectColsRaw = groups[1].trim()
        val tableName = identifierName(groups[2])
        val whereClause = groups[3].trim().takeIf { it.isNotEmpty() }
        val orderColName = identifierName(groups[4]).takeIf { it.isNotEmpty() }
        val orderDir = groups[5].trim().uppercase().ifEmpty { "ASC" }
        val limit = groups[6].trim().toIntOrNull()

        val table = tables.firstOrNull { it.name.equals(tableName, ignoreCase = true) }
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Table not found: $tableName",
                notice = notice(OdbSqlNoticeKind.TABLE_NOT_FOUND, tableName),
                isError = true,
            )

        var workingRows = if (whereClause != null) {
            val predicate = parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid WHERE clause: $whereClause",
                    notice = notice(OdbSqlNoticeKind.INVALID_WHERE, whereClause),
                    isError = true,
                )
            table.rows.filter(predicate)
        } else {
            table.rows
        }

        if (orderColName != null) {
            val sortIdx = table.columns.indexOfFirst { it.name.equals(orderColName, ignoreCase = true) }
            if (sortIdx < 0) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Unknown ORDER BY column: $orderColName",
                    notice = notice(OdbSqlNoticeKind.UNKNOWN_COLUMN, orderColName),
                    isError = true,
                )
            }
            val numericColumn = isNumericColumn(table, sortIdx)
            val baseOrder = if (numericColumn) SQL_NUMERIC_ORDER else SQL_TEXT_ORDER
            // The order is reversed, not the sorted list: equal rows keep their table order either way.
            val order = if (orderDir == "DESC") baseOrder.reversed() else baseOrder
            workingRows = workingRows
                .map { row -> row to SqlSortKey(row.getOrElse(sortIdx) { "" }, numericColumn = numericColumn) }
                .sortedWith { a, b -> order.compare(a.second, b.second) }
                .map { it.first }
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
            val requested = splitTopLevelCommaItems(selectColsRaw)?.map(::identifierName)?.filter { it.isNotEmpty() }
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid SELECT syntax",
                    notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "SELECT"),
                    isError = true,
                )
            colIndices = requested.map { req ->
                val idx = table.columns.indexOfFirst { it.name.equals(req, ignoreCase = true) }
                if (idx < 0) {
                    return tables to OdbSqlQueryResult(
                        sql = sql,
                        message = "Unknown column: $req",
                        notice = notice(OdbSqlNoticeKind.UNKNOWN_COLUMN, req),
                        isError = true,
                    )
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
            notice = notice(OdbSqlNoticeKind.ROWS_RETURNED, "${projected.size}"),
        )
    }

    private fun executeInsert(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^INSERT\s+INTO\s+($SQL_NAME)\s*(?:\(([^)]+)\))?\s*VALUES\s*\((.+)\)$""",
            options = STATEMENT_OPTIONS,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid INSERT syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "INSERT"),
                isError = true,
            )

        val tableName = identifierName(groups[1])
        val explicitCols = groups[2].trim().takeIf { it.isNotEmpty() }
            ?.let(::splitTopLevelCommaItems)?.map(::identifierName)
        val rawValueItems = splitTopLevelCommaItems(groups[3])
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid INSERT syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "INSERT"),
                isError = true,
            )
        val values = rawValueItems.map { rawItem ->
            parseLiteralValue(rawItem)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Unsupported INSERT value expression: ${rawItem.trim()}. Only quoted text, numbers, and NULL are supported.",
                    notice = notice(OdbSqlNoticeKind.UNSUPPORTED_VALUE, rawItem.trim()),
                    isError = true,
                )
        }

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Table not found: $tableName",
                notice = notice(OdbSqlNoticeKind.TABLE_NOT_FOUND, tableName),
                isError = true,
            )
        }
        val table = tables[tableIdx]
        val newRow = MutableList(table.columns.size) { "" }

        if (explicitCols != null) {
            if (explicitCols.size != values.size) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Column count does not match VALUES count",
                    notice = notice(OdbSqlNoticeKind.VALUE_COUNT, "${explicitCols.size}", "${values.size}"),
                    isError = true,
                )
            }
            for (i in explicitCols.indices) {
                val colIdx = table.columns.indexOfFirst { it.name.equals(explicitCols[i], ignoreCase = true) }
                if (colIdx < 0) {
                    return tables to OdbSqlQueryResult(
                        sql = sql,
                        message = "Unknown column: ${explicitCols[i]}",
                        notice = notice(OdbSqlNoticeKind.UNKNOWN_COLUMN, explicitCols[i]),
                        isError = true,
                    )
                }
                newRow[colIdx] = values[i]
            }
        } else {
            if (values.size != table.columns.size) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Expected ${table.columns.size} values, got ${values.size}",
                    notice = notice(OdbSqlNoticeKind.VALUE_COUNT, "${table.columns.size}", "${values.size}"),
                    isError = true,
                )
            }
            values.forEachIndexed { idx, v -> newRow[idx] = v }
        }

        val finalRow = newRow.toList()
        if (hasDuplicatePrimaryKey(table, finalRow)) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Duplicate primary key value in table ${table.name}",
                notice = notice(OdbSqlNoticeKind.DUPLICATE_KEY, table.name),
                isError = true,
            )
        }
        val updatedTable = table.copy(rows = table.rows + listOf(finalRow))
        val nextTables = tables.toMutableList().apply { this[tableIdx] = updatedTable }
        return nextTables to OdbSqlQueryResult(
            sql = sql,
            affectedRows = 1,
            message = "1 row inserted into ${table.name}",
            notice = notice(OdbSqlNoticeKind.ROWS_INSERTED, table.name),
        )
    }

    private fun executeUpdate(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^UPDATE\s+($SQL_NAME)\s+SET\s+(.+)$""",
            options = STATEMENT_OPTIONS,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid UPDATE syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "UPDATE"),
                isError = true,
            )

        val tableName = identifierName(groups[1])
        val setAndWhere = groups[2]
        val setAndWhereTokens = tokenizeSql(setAndWhere)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid UPDATE syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "UPDATE"),
                isError = true,
            )
        val whereToken = findTopLevelKeyword(setAndWhereTokens, "WHERE")
        val setClause = if (whereToken != null) setAndWhere.substring(0, whereToken.start).trim() else setAndWhere.trim()
        val whereClause = if (whereToken != null) {
            setAndWhere.substring(whereToken.end).trim().ifEmpty {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid WHERE clause",
                    notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "WHERE"),
                    isError = true,
                )
            }
        } else {
            null
        }

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Table not found: $tableName",
                notice = notice(OdbSqlNoticeKind.TABLE_NOT_FOUND, tableName),
                isError = true,
            )
        }
        val table = tables[tableIdx]
        val predicate: (List<String>) -> Boolean = if (whereClause != null) {
            parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid WHERE clause: $whereClause",
                    notice = notice(OdbSqlNoticeKind.INVALID_WHERE, whereClause),
                    isError = true,
                )
        } else {
            { true }
        }

        val assignmentItems = splitTopLevelCommaItems(setClause)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid UPDATE syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "UPDATE"),
                isError = true,
            )
        val assignments = assignmentItems.map { assign ->
            val equals = tokenizeSql(assign)?.firstOrNull { it.kind == SqlTokenKind.OPERATOR && it.text == "=" }
            val colName = equals?.let { identifierName(assign.substring(0, it.start)) }.orEmpty()
            if (equals == null || colName.isEmpty()) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid SET assignment: ${assign.trim()}",
                    notice = notice(OdbSqlNoticeKind.INVALID_ASSIGNMENT, assign.trim()),
                    isError = true,
                )
            }
            val colIdx = table.columns.indexOfFirst { it.name.equals(colName, ignoreCase = true) }
            if (colIdx < 0) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Unknown column: $colName",
                    notice = notice(OdbSqlNoticeKind.UNKNOWN_COLUMN, colName),
                    isError = true,
                )
            }
            val rhsRaw = assign.substring(equals.end)
            val rawVal = parseLiteralValue(rhsRaw)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Unsupported SET expression: ${rhsRaw.trim()}. Only quoted text, numbers, and NULL are supported.",
                    notice = notice(OdbSqlNoticeKind.UNSUPPORTED_VALUE, rhsRaw.trim()),
                    isError = true,
                )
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
        val candidateTable = table.copy(rows = updatedRows)
        if (affected > 0 && addsDuplicatePrimaryKey(table, candidateTable)) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "UPDATE violates primary key uniqueness in table ${table.name}",
                notice = notice(OdbSqlNoticeKind.DUPLICATE_KEY, table.name),
                isError = true,
            )
        }
        val nextTables = tables.toMutableList().apply { this[tableIdx] = candidateTable }
        return nextTables to OdbSqlQueryResult(
            sql = sql,
            affectedRows = affected,
            message = "$affected rows updated",
            notice = notice(OdbSqlNoticeKind.ROWS_UPDATED, "$affected"),
        )
    }

    private fun executeDelete(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^DELETE\s+FROM\s+($SQL_NAME)(?:\s+WHERE(?:\s+|(?=\())(.+))?$""",
            options = STATEMENT_OPTIONS,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid DELETE syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "DELETE"),
                isError = true,
            )

        val tableName = identifierName(groups[1])
        val whereClause = groups[2].trim().takeIf { it.isNotEmpty() }

        val tableIdx = tables.indexOfFirst { it.name.equals(tableName, ignoreCase = true) }
        if (tableIdx < 0) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Table not found: $tableName",
                notice = notice(OdbSqlNoticeKind.TABLE_NOT_FOUND, tableName),
                isError = true,
            )
        }
        val table = tables[tableIdx]
        val predicate: (List<String>) -> Boolean = if (whereClause != null) {
            parseWherePredicate(table, whereClause)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid WHERE clause: $whereClause",
                    notice = notice(OdbSqlNoticeKind.INVALID_WHERE, whereClause),
                    isError = true,
                )
        } else {
            { true }
        }

        val remaining = table.rows.filterNot(predicate)
        val deleted = table.rows.size - remaining.size
        val nextTables = tables.toMutableList().apply { this[tableIdx] = table.copy(rows = remaining) }
        return nextTables to OdbSqlQueryResult(
            sql = sql,
            affectedRows = deleted,
            message = "$deleted rows deleted",
            notice = notice(OdbSqlNoticeKind.ROWS_DELETED, "$deleted"),
        )
    }

    private fun executeCreateTable(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^CREATE\s+TABLE\s+(IF\s+NOT\s+EXISTS\s+)?($SQL_NAME)\s*\((.+)\)$""",
            options = STATEMENT_OPTIONS,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Invalid CREATE TABLE syntax",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "CREATE TABLE"),
                isError = true,
            )

        val ifNotExists = groups[1].isNotEmpty()
        val tableName = identifierName(groups[2])
        if (tables.any { it.name.equals(tableName, ignoreCase = true) }) {
            return if (ifNotExists) {
                tables to OdbSqlQueryResult(
                    sql = sql,
                    affectedRows = 0,
                    message = "Table $tableName already exists",
                    notice = notice(OdbSqlNoticeKind.TABLE_EXISTS, tableName),
                )
            } else {
                tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Table already exists: $tableName",
                    notice = notice(OdbSqlNoticeKind.TABLE_EXISTS, tableName),
                    isError = true,
                )
            }
        }

        val items = splitTopLevelCommaItems(groups[3])
            ?: return tables to OdbSqlQueryResult(
                sql = sql,
                message = "Unbalanced parentheses or quotes in CREATE TABLE",
                notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "CREATE TABLE"),
                isError = true,
            )

        val parsedCols = mutableListOf<OdbColumnSpec>()
        val seenColumnNames = HashSet<String>()
        val tableLevelPkNames = linkedSetOf<String>()
        val ignoredConstraints = linkedSetOf<String>()

        for (rawItem in items) {
            val clause = rawItem.trim()
            if (clause.isEmpty()) continue

            val tablePkMatch = TABLE_PRIMARY_KEY_REGEX.matchEntire(clause)
            if (tablePkMatch != null) {
                val pkList = splitTopLevelCommaItems(tablePkMatch.groupValues[1])
                    ?: return tables to OdbSqlQueryResult(
                        sql = sql,
                        message = "Invalid PRIMARY KEY clause",
                        notice = notice(OdbSqlNoticeKind.INVALID_SYNTAX, "PRIMARY KEY"),
                        isError = true,
                    )
                pkList.map { identifierName(it).trim('`', '[', ']') }
                    .filter { it.isNotEmpty() }
                    .forEach { tableLevelPkNames += it.lowercase() }
                continue
            }

            if (TABLE_CONSTRAINT_PREFIX_REGEX.containsMatchIn(clause)) {
                // Table-level UNIQUE / FOREIGN KEY / CHECK / CONSTRAINT clauses are not enforced by Kotlin SQL (#57).
                detectUnsupportedConstraints(clause).forEach { ignoredConstraints += it }
                continue
            }

            val parsed = parseColumnDefinition(clause)
                ?: return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Invalid column definition: $clause",
                    notice = notice(OdbSqlNoticeKind.INVALID_COLUMN, clause),
                    isError = true,
                )
            if (!seenColumnNames.add(parsed.name.lowercase())) {
                return tables to OdbSqlQueryResult(
                    sql = sql,
                    message = "Duplicate column name: ${parsed.name}",
                    notice = notice(OdbSqlNoticeKind.DUPLICATE_COLUMN, parsed.name),
                    isError = true,
                )
            }
            detectUnsupportedConstraints(clause).forEach { ignoredConstraints += it }
            parsedCols += parsed
        }

        if (parsedCols.isEmpty()) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "CREATE TABLE requires at least one column",
                notice = notice(OdbSqlNoticeKind.NO_COLUMNS),
                isError = true,
            )
        }
        val missingPk = tableLevelPkNames.firstOrNull { pk -> parsedCols.none { it.name.equals(pk, ignoreCase = true) } }
        if (missingPk != null) {
            return tables to OdbSqlQueryResult(
                sql = sql,
                message = "PRIMARY KEY column not found: $missingPk",
                notice = notice(OdbSqlNoticeKind.UNKNOWN_COLUMN, missingPk),
                isError = true,
            )
        }

        val finalCols = parsedCols.map { col ->
            if (col.name.lowercase() in tableLevelPkNames) col.copy(isPrimaryKey = true) else col
        }
        val created = OdbTableData(name = tableName, columns = finalCols, rows = emptyList())
        val constraintNotice = if (ignoredConstraints.isNotEmpty()) {
            " (unsupported constraints ignored: ${ignoredConstraints.joinToString(", ")})"
        } else {
            ""
        }
        return (tables + created) to OdbSqlQueryResult(
            sql = sql,
            affectedRows = 0,
            message = "Table $tableName created (${finalCols.size} columns)$constraintNotice",
            notice = if (ignoredConstraints.isEmpty()) {
                notice(OdbSqlNoticeKind.TABLE_CREATED, tableName)
            } else {
                notice(OdbSqlNoticeKind.TABLE_CREATED_WITHOUT_CONSTRAINTS, tableName, ignoredConstraints.joinToString(", "))
            },
        )
    }

    /**
     * Splits [body] at its top-level commas, leaving those inside quotes or nested parentheses
     * (`DECIMAL(10,2)`) alone; `null` when either is unbalanced.
     */
    private fun splitTopLevelCommaItems(body: String): List<String>? {
        val tokens = tokenizeSql(body) ?: return null
        val out = mutableListOf<String>()
        var itemStart = 0
        var depth = 0
        for (token in tokens) {
            if (token.kind != SqlTokenKind.SYMBOL) continue
            when (token.text) {
                "(" -> depth++
                ")" -> if (--depth < 0) return null
                "," -> if (depth == 0) {
                    out += body.substring(itemStart, token.start)
                    itemStart = token.end
                }
            }
        }
        if (depth != 0) return null
        out += body.substring(itemStart)
        return out
    }

    private fun parseColumnDefinition(clause: String): OdbColumnSpec? {
        val head = tokenizeSql(clause)?.firstOrNull()?.takeIf { it.kind == SqlTokenKind.WORD || it.isQuotedName } ?: return null
        val colName = head.text.trim()
        if (colName.isEmpty() || clause.getOrNull(head.end)?.isWhitespace() == false) return null

        val rest = clause.substring(head.end).trim()
        val isPk = Regex("""\bPRIMARY\s+KEY\b""", RegexOption.IGNORE_CASE).containsMatchIn(rest)

        // Extract complete SQL type including parenthesized parameters (e.g. DECIMAL(10, 2), DOUBLE PRECISION)
        // up to the first column constraint keyword at paren depth 0.
        val typeEnd = findTypeClauseEnd(rest)
        val rawType = rest.substring(0, typeEnd).trim().replace(Regex("""\s+"""), " ")
        val normalizedType = rawType.ifEmpty { "TEXT" }.uppercase()
        return OdbColumnSpec(name = colName, type = normalizedType, isPrimaryKey = isPk)
    }

    private fun findTypeClauseEnd(rest: String): Int {
        if (rest.isEmpty()) return 0
        var depth = 0
        var i = 0
        while (i < rest.length) {
            val ch = rest[i]
            when (ch) {
                '(' -> depth++
                ')' -> depth = (depth - 1).coerceAtLeast(0)
                else -> if (depth == 0 && (i == 0 || rest[i - 1].isWhitespace())) {
                    val tail = rest.substring(i)
                    if (COLUMN_CONSTRAINT_START_REGEX.containsMatchIn(tail)) {
                        return i
                    }
                }
            }
            i++
        }
        return rest.length
    }

    /**
     * Matches [sql] as a whole with the inside of every '…' and "…" literal blanked out, so a
     * keyword written inside a string (`SET NOTE = 'see WHERE x'`) never splits a clause, and returns
     * each group's text from the original [sql] (`""` for a group that did not take part).
     */
    private fun Regex.matchOutsideLiterals(sql: String): List<String>? {
        val match = matchEntire(maskQuotedText(sql)) ?: return null
        return match.groups.map { group -> group?.range?.let { sql.substring(it.first, it.last + 1) }.orEmpty() }
    }

    /** [sql] with the characters inside quoted literals replaced; same length, quotes kept. */
    private fun maskQuotedText(sql: String): String {
        val out = StringBuilder(sql)
        for (token in tokenizeSql(sql).orEmpty()) {
            if (token.kind != SqlTokenKind.QUOTED) continue
            for (i in token.start + 1 until token.end - 1) out[i] = LITERAL_MASK
        }
        return out.toString()
    }

    /** The table or column a written name refers to: `"Unit Price"` → `Unit Price`. */
    private fun identifierName(raw: String): String {
        val trimmed = raw.trim()
        return tokenizeSql(trimmed)?.singleOrNull()?.takeIf { it.isQuotedName }?.text ?: trimmed
    }

    /** First [keyword] token at parenthesis depth 0, or `null`. */
    private fun findTopLevelKeyword(tokens: List<SqlToken>, keyword: String): SqlToken? {
        var depth = 0
        for (token in tokens) {
            when {
                token.isSymbol("(") -> depth++
                token.isSymbol(")") -> depth = (depth - 1).coerceAtLeast(0)
                depth == 0 && token.isWord(keyword) -> return token
            }
        }
        return null
    }

    /**
     * Parses a strict SQL value literal for `INSERT` and `UPDATE SET`:
     * single-quoted strings (`'O''Brien'` -> `O'Brien`), valid numeric literals (`42`, `-3.5`, `+10`),
     * or `NULL` (stored as empty cell `""`). Expressions like `QTY + 1` or unquoted identifiers return `null`.
     */
    private fun parseLiteralValue(raw: String): String? {
        val tokens = tokenizeSql(raw) ?: return null
        if (tokens.isEmpty()) return null
        if (tokens.size == 1) {
            val token = tokens[0]
            return when {
                token.kind == SqlTokenKind.QUOTED && !token.isQuotedName -> token.text
                token.kind == SqlTokenKind.NUMBER -> token.text.takeIf(::isValidNumericLiteral)
                token.isWord("NULL") -> ""
                else -> null
            }
        }
        if (tokens.size == 2 && tokens[0].isSymbol("+") && tokens[1].kind == SqlTokenKind.NUMBER) {
            return tokens[1].text.takeIf(::isValidNumericLiteral)
        }
        return null
    }

    private fun isValidNumericLiteral(text: String): Boolean {
        val unsigned = text.removePrefix("-")
        if (unsigned.isEmpty() || unsigned.startsWith(".") || unsigned.endsWith(".")) return false
        return unsigned.count { it == '.' } <= 1 && unsigned.all { it.isDigit() || it == '.' }
    }

    private fun detectUnsupportedConstraints(clause: String): List<String> = buildList {
        val masked = maskQuotedText(clause)
        if (Regex("""\bFOREIGN\s+KEY\b|\bREFERENCES\b""", RegexOption.IGNORE_CASE).containsMatchIn(masked)) add("FOREIGN KEY")
        if (Regex("""\bUNIQUE\b""", RegexOption.IGNORE_CASE).containsMatchIn(masked)) add("UNIQUE")
        if (Regex("""\bCHECK\b""", RegexOption.IGNORE_CASE).containsMatchIn(masked)) add("CHECK")
    }

    private val LEADING_ZERO_REGEX = Regex("""^[+-]?0\d""")
    private val STRICT_SQL_NUMBER_REGEX = Regex("""^[+-]?(?:\d+(?:\.\d+)?|\.\d+)(?:[eE][+-]?\d+)?$""")

    private const val LITERAL_MASK = '_'

    private val TABLE_PRIMARY_KEY_REGEX = Regex(
        """^(?:CONSTRAINT\s+(?:"[^"]+"|$SQL_IDENTIFIER)\s+)?PRIMARY\s+KEY\s*\((.+)\)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val TABLE_CONSTRAINT_PREFIX_REGEX = Regex(
        """^(?:CONSTRAINT\s+(?:"[^"]+"|$SQL_IDENTIFIER)\s+)?(?:FOREIGN\s+KEY|UNIQUE|CHECK)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val COLUMN_CONSTRAINT_START_REGEX = Regex(
        """^(?:PRIMARY\s+KEY|NOT\s+NULL|NULL|UNIQUE|DEFAULT|CHECK|REFERENCES|CONSTRAINT|AUTO_INCREMENT|AUTOINCREMENT|GENERATED)\b""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Parses a WHERE clause into a row predicate, or returns `null` when the clause is not fully
     * understood (the statement then fails without touching any row).
     *
     * Grammar: `expr := and (OR and)*`, `and := unary (AND unary)*`,
     * `unary := NOT unary | '(' expr ')' | column op literal | column [NOT] LIKE literal`, where `op` is one
     * of `= != <> > >= < <=` and a literal is a quoted string (`''` escapes a quote), a number or a bare word.
     * Comparisons are numeric when both sides are numbers, case-insensitive text otherwise.
     */
    private fun parseWherePredicate(table: OdbTableData, clause: String): ((List<String>) -> Boolean)? {
        val tokens = tokenizeSql(clause) ?: return null
        if (tokens.isEmpty()) return null
        return WhereParser(table, tokens).parseAll()
    }

    private class WhereParser(private val table: OdbTableData, private val tokens: List<SqlToken>) {
        private var pos = 0

        /** NOT/parenthesis nesting; bounded so a pathological clause cannot overflow the stack. */
        private var depth = 0

        fun parseAll(): ((List<String>) -> Boolean)? {
            val predicate = parseOr() ?: return null
            return if (pos == tokens.size) predicate else null
        }

        private fun peekKeyword(keyword: String): Boolean =
            tokens.getOrNull(pos)?.isWord(keyword) == true

        private fun parseOr(): ((List<String>) -> Boolean)? {
            var left = parseAnd() ?: return null
            while (peekKeyword("OR")) {
                pos++
                val right = parseAnd() ?: return null
                val l = left
                left = { row -> l(row) || right(row) }
            }
            return left
        }

        private fun parseAnd(): ((List<String>) -> Boolean)? {
            var left = parseUnary() ?: return null
            while (peekKeyword("AND")) {
                pos++
                val right = parseUnary() ?: return null
                val l = left
                left = { row -> l(row) && right(row) }
            }
            return left
        }

        private fun parseUnary(): ((List<String>) -> Boolean)? {
            if (depth >= MAX_WHERE_NESTING) return null
            depth++
            try {
                return parseUnaryNested()
            } finally {
                depth--
            }
        }

        private fun parseUnaryNested(): ((List<String>) -> Boolean)? {
            if (peekKeyword("NOT")) {
                pos++
                val inner = parseUnary() ?: return null
                return { row -> !inner(row) }
            }
            if (tokens.getOrNull(pos)?.isSymbol("(") == true) {
                pos++
                val inner = parseOr() ?: return null
                if (tokens.getOrNull(pos)?.isSymbol(")") != true) return null
                pos++
                return inner
            }
            return parseComparison()
        }

        private fun parseComparison(): ((List<String>) -> Boolean)? {
            val colName = tokens.getOrNull(pos)
                ?.takeIf { it.isQuotedName || it.isBareWord() }
                ?.text ?: return null
            val colIdx = table.columns.indexOfFirst { it.name.equals(colName, ignoreCase = true) }
            if (colIdx < 0) return null
            pos++

            var negateLike = false
            val opToken = tokens.getOrNull(pos) ?: return null
            val op = when {
                opToken.kind == SqlTokenKind.OPERATOR -> opToken.text
                opToken.isWord("LIKE") -> "LIKE"
                opToken.isWord("NOT") && tokens.getOrNull(pos + 1)?.isWord("LIKE") == true -> {
                    negateLike = true
                    pos++
                    "LIKE"
                }
                else -> return null
            }
            pos++

            val literalToken = tokens.getOrNull(pos)
                ?.takeIf { it.kind == SqlTokenKind.QUOTED || it.kind == SqlTokenKind.NUMBER || it.isBareWord() }
                ?: return null
            val literal = literalToken.text
            pos++

            if (op == "LIKE") {
                val likeRegex = likePatternToRegex(literal)
                return { row -> likeRegex.matches(row.getOrElse(colIdx) { "" }) != negateLike }
            }
            // `CODE = '10'` asks for that text, `QTY > 5` for a number, whatever the column's type.
            val numericColumn = table.columns[colIdx].isNumericType || literalToken.kind == SqlTokenKind.NUMBER
            val litNum = if (numericColumn) parseExactNumber(literal) else null
            return row@{ row ->
                val cell = row.getOrElse(colIdx) { "" }
                // An empty number is no number: `QTY < 5` must not match (and delete) rows without a quantity.
                if (litNum != null && cell.isBlank()) return@row false
                val cellNum = if (numericColumn) parseExactNumber(cell) else null
                if (numericColumn && cellNum != null && litNum != null) {
                    val cmp = cellNum.compareTo(litNum)
                    when (op) {
                        "=" -> cmp == 0
                        "!=", "<>" -> cmp != 0
                        ">" -> cmp > 0
                        ">=" -> cmp >= 0
                        "<" -> cmp < 0
                        else -> cmp <= 0
                    }
                } else {
                    val cmp = cell.compareTo(literal, ignoreCase = true)
                    when (op) {
                        "=" -> cmp == 0
                        "!=", "<>" -> cmp != 0
                        ">" -> cmp > 0
                        ">=" -> cmp >= 0
                        "<" -> cmp < 0
                        else -> cmp <= 0
                    }
                }
            }
        }

        private fun SqlToken.isBareWord() = kind == SqlTokenKind.WORD && text.uppercase() !in KEYWORDS

        private fun likePatternToRegex(pattern: String): Regex {
            val regexPattern = buildString {
                append('^')
                for (ch in pattern) {
                    when (ch) {
                        '%' -> append(".*")
                        '_' -> append('.')
                        else -> append(Regex.escape(ch.toString()))
                    }
                }
                append('$')
            }
            return Regex(regexPattern, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        }

        private companion object {
            val KEYWORDS = setOf("AND", "OR", "NOT", "LIKE")
            const val MAX_WHERE_NESTING = 64
        }
    }
}
