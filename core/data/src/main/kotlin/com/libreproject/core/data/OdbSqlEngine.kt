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

    /** Unicode SQL identifier (supports Latin, Hangul, CJK, digits & underscore; cannot start with a digit). */
    private const val SQL_IDENTIFIER = """[\p{L}_][\p{L}\p{N}_]*"""

    fun execute(
        tables: List<OdbTableData>,
        rawSql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val sql = rawSql.trim().trimEnd(';').trim()
        if (sql.isEmpty()) {
            return tables to OdbSqlQueryResult(sql = rawSql, message = "SQL statement is empty", isError = true)
        }
        val upper = sql.uppercase()
        // User-typed SQL must never crash the app: an unexpected failure is an error result.
        return try {
            when {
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
        } catch (e: RuntimeException) {
            tables to OdbSqlQueryResult(sql = sql, message = e.message ?: e.javaClass.simpleName, isError = true)
        }
    }

    /**
     * ORDER BY order of cell values: numbers (numerically) before text (case-insensitively).
     * A total order, which mixed numeric/text columns need: comparing numbers numerically but
     * mixed pairs as text is not transitive ("9" < "10" < "5a" < "9"), and the JDK sort throws
     * `IllegalArgumentException` ("Comparison method violates its general contract") on that.
     */
    internal val SQL_VALUE_ORDER: Comparator<String> = Comparator { va, vb ->
        val na = va.toDoubleOrNull()
        val nb = vb.toDoubleOrNull()
        when {
            na != null && nb != null -> na.compareTo(nb)
            na != null -> -1
            nb != null -> 1
            else -> va.compareTo(vb, ignoreCase = true)
        }
    }

    private fun executeSelect(
        tables: List<OdbTableData>,
        sql: String,
    ): Pair<List<OdbTableData>, OdbSqlQueryResult> {
        val pattern = Regex(
            pattern = """^SELECT\s+(.+?)\s+FROM\s+($SQL_IDENTIFIER)(?:\s+WHERE\s+(.+?))?(?:\s+ORDER\s+BY\s+($SQL_IDENTIFIER)(?:\s+(ASC|DESC))?)?(?:\s+LIMIT\s+(\d+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid SELECT syntax", isError = true)

        val selectColsRaw = groups[1].trim()
        val tableName = groups[2].trim()
        val whereClause = groups[3].trim().takeIf { it.isNotEmpty() }
        val orderColName = groups[4].trim().takeIf { it.isNotEmpty() }
        val orderDir = groups[5].trim().uppercase().ifEmpty { "ASC" }
        val limit = groups[6].trim().toIntOrNull()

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
                SQL_VALUE_ORDER.compare(a.getOrElse(sortIdx) { "" }, b.getOrElse(sortIdx) { "" })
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
            pattern = """^INSERT\s+INTO\s+($SQL_IDENTIFIER)\s*(?:\(([^)]+)\))?\s*VALUES\s*\((.+)\)$""",
            option = RegexOption.IGNORE_CASE,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid INSERT syntax", isError = true)

        val tableName = groups[1].trim()
        val explicitCols = groups[2].trim().takeIf { it.isNotEmpty() }
            ?.split(',')?.map { it.trim() }
        val values = splitSqlArgs(groups[3])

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
            pattern = """^UPDATE\s+($SQL_IDENTIFIER)\s+SET\s+(.+?)(?:\s+WHERE\s+(.+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid UPDATE syntax", isError = true)

        val tableName = groups[1].trim()
        val setClause = groups[2].trim()
        val whereClause = groups[3].trim().takeIf { it.isNotEmpty() }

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
            pattern = """^DELETE\s+FROM\s+($SQL_IDENTIFIER)(?:\s+WHERE\s+(.+))?$""",
            option = RegexOption.IGNORE_CASE,
        )
        val groups = pattern.matchOutsideLiterals(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid DELETE syntax", isError = true)

        val tableName = groups[1].trim()
        val whereClause = groups[2].trim().takeIf { it.isNotEmpty() }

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
            pattern = """^CREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?(?:"([^"]+)"|($SQL_IDENTIFIER))\s*\((.+)\)$""",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val match = pattern.matchEntire(sql)
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid CREATE TABLE syntax", isError = true)

        val tableName = match.groupValues[1].ifEmpty { match.groupValues[2] }.trim()
        val ifNotExists = sql.contains(Regex("""\bIF\s+NOT\s+EXISTS\b""", RegexOption.IGNORE_CASE))
        if (tables.any { it.name.equals(tableName, ignoreCase = true) }) {
            return if (ifNotExists) {
                tables to OdbSqlQueryResult(sql = sql, affectedRows = 0, message = "Table $tableName already exists")
            } else {
                tables to OdbSqlQueryResult(sql = sql, message = "Table already exists: $tableName", isError = true)
            }
        }

        val items = splitTopLevelCommaItems(match.groupValues[3])
            ?: return tables to OdbSqlQueryResult(sql = sql, message = "Unbalanced parentheses or quotes in CREATE TABLE", isError = true)

        val parsedCols = mutableListOf<OdbColumnSpec>()
        val tableLevelPkNames = linkedSetOf<String>()

        for (rawItem in items) {
            val clause = rawItem.trim()
            if (clause.isEmpty()) continue

            val tablePkMatch = TABLE_PRIMARY_KEY_REGEX.matchEntire(clause)
            if (tablePkMatch != null) {
                val pkList = splitTopLevelCommaItems(tablePkMatch.groupValues[1])
                    ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid PRIMARY KEY clause", isError = true)
                pkList.map { it.trim().trim('"', '`', '[', ']') }
                    .filter { it.isNotEmpty() }
                    .forEach { tableLevelPkNames += it.lowercase() }
                continue
            }

            if (TABLE_CONSTRAINT_PREFIX_REGEX.containsMatchIn(clause)) {
                // Table-level UNIQUE / FOREIGN KEY / CHECK / CONSTRAINT clauses are not columns.
                continue
            }

            val parsed = parseColumnDefinition(clause)
                ?: return tables to OdbSqlQueryResult(sql = sql, message = "Invalid column definition: $clause", isError = true)
            parsedCols += parsed
        }

        if (parsedCols.isEmpty()) {
            return tables to OdbSqlQueryResult(sql = sql, message = "CREATE TABLE requires at least one column", isError = true)
        }
        val missingPk = tableLevelPkNames.firstOrNull { pk -> parsedCols.none { it.name.equals(pk, ignoreCase = true) } }
        if (missingPk != null) {
            return tables to OdbSqlQueryResult(sql = sql, message = "PRIMARY KEY column not found: $missingPk", isError = true)
        }

        val finalCols = parsedCols.map { col ->
            if (col.name.lowercase() in tableLevelPkNames) col.copy(isPrimaryKey = true) else col
        }
        val created = OdbTableData(name = tableName, columns = finalCols, rows = emptyList())
        return (tables + created) to OdbSqlQueryResult(
            sql = sql,
            affectedRows = 0,
            message = "Table $tableName created (${finalCols.size} columns)",
        )
    }

    /** Splits comma-separated DDL clauses while respecting nested parentheses (e.g. `DECIMAL(10,2)`) and quotes. */
    private fun splitTopLevelCommaItems(body: String): List<String>? {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var quote: Char? = null
        var i = 0
        while (i < body.length) {
            val ch = body[i]
            if (quote != null) {
                current.append(ch)
                if (ch == quote) {
                    if (i + 1 < body.length && body[i + 1] == quote) {
                        current.append(body[i + 1])
                        i += 2
                        continue
                    }
                    quote = null
                }
            } else {
                when (ch) {
                    '\'', '"' -> {
                        quote = ch
                        current.append(ch)
                    }
                    '(' -> {
                        depth++
                        current.append(ch)
                    }
                    ')' -> {
                        depth--
                        if (depth < 0) return null
                        current.append(ch)
                    }
                    ',' -> if (depth == 0) {
                        out += current.toString()
                        current.setLength(0)
                    } else {
                        current.append(ch)
                    }
                    else -> current.append(ch)
                }
            }
            i++
        }
        if (depth != 0 || quote != null) return null
        out += current.toString()
        return out
    }

    private fun parseColumnDefinition(clause: String): OdbColumnSpec? {
        val headMatch = COLUMN_NAME_REGEX.find(clause) ?: return null
        val colName = headMatch.groupValues[1].ifEmpty { headMatch.groupValues[2] }.trim()
        if (colName.isEmpty()) return null

        val rest = clause.substring(headMatch.range.last + 1).trim()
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
    internal fun maskQuotedText(sql: String): String {
        val out = StringBuilder(sql.length)
        var quote: Char? = null
        var i = 0
        while (i < sql.length) {
            val c = sql[i]
            val open = quote
            when {
                open == null -> {
                    if (c == '\'' || c == '"') quote = c
                    out.append(c)
                }
                c == open && i + 1 < sql.length && sql[i + 1] == open -> {
                    // A doubled quote is an escaped quote inside the literal.
                    out.append(LITERAL_MASK).append(LITERAL_MASK)
                    i++
                }
                c == open -> {
                    quote = null
                    out.append(c)
                }
                else -> out.append(LITERAL_MASK)
            }
            i++
        }
        return out.toString()
    }

    private const val LITERAL_MASK = '_'

    private val TABLE_PRIMARY_KEY_REGEX = Regex(
        """^(?:CONSTRAINT\s+(?:"[^"]+"|$SQL_IDENTIFIER)\s+)?PRIMARY\s+KEY\s*\((.+)\)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private val TABLE_CONSTRAINT_PREFIX_REGEX = Regex(
        """^(?:CONSTRAINT\s+(?:"[^"]+"|$SQL_IDENTIFIER)\s+)?(?:FOREIGN\s+KEY|UNIQUE|CHECK)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val COLUMN_NAME_REGEX = Regex("""^(?:"([^"]+)"|($SQL_IDENTIFIER))(?:\s+|$)""")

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
        val tokens = tokenizeWhere(clause) ?: return null
        if (tokens.isEmpty()) return null
        return WhereParser(table, tokens).parseAll()
    }

    private sealed interface WhereToken {
        data class Word(val text: String) : WhereToken
        data class Quoted(val text: String, val quote: Char) : WhereToken
        data class Number(val text: String) : WhereToken
        data class Operator(val symbol: String) : WhereToken
        data object OpenParen : WhereToken
        data object CloseParen : WhereToken
    }

    private fun tokenizeWhere(clause: String): List<WhereToken>? {
        val tokens = mutableListOf<WhereToken>()
        var i = 0
        while (i < clause.length) {
            val ch = clause[i]
            when {
                ch.isWhitespace() -> i++
                ch == '(' -> { tokens += WhereToken.OpenParen; i++ }
                ch == ')' -> { tokens += WhereToken.CloseParen; i++ }
                ch == '\'' || ch == '"' -> {
                    val text = StringBuilder()
                    var j = i + 1
                    var closed = false
                    while (j < clause.length) {
                        if (clause[j] == ch) {
                            if (j + 1 < clause.length && clause[j + 1] == ch) {
                                text.append(ch)
                                j += 2
                                continue
                            }
                            closed = true
                            break
                        }
                        text.append(clause[j])
                        j++
                    }
                    if (!closed) return null
                    tokens += WhereToken.Quoted(text.toString(), ch)
                    i = j + 1
                }
                ch == '<' || ch == '>' || ch == '=' || ch == '!' -> {
                    val two = clause.substring(i, minOf(i + 2, clause.length))
                    val symbol = when {
                        two == "<=" || two == ">=" || two == "<>" || two == "!=" -> two
                        ch == '!' -> return null
                        else -> ch.toString()
                    }
                    tokens += WhereToken.Operator(symbol)
                    i += symbol.length
                }
                ch.isDigit() || (ch == '-' && i + 1 < clause.length && clause[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < clause.length && (clause[j].isDigit() || clause[j] == '.')) j++
                    tokens += WhereToken.Number(clause.substring(i, j))
                    i = j
                }
                ch.isLetter() || ch == '_' -> {
                    var j = i + 1
                    while (j < clause.length && (clause[j].isLetterOrDigit() || clause[j] == '_')) j++
                    tokens += WhereToken.Word(clause.substring(i, j))
                    i = j
                }
                else -> return null
            }
        }
        return tokens
    }

    private class WhereParser(private val table: OdbTableData, private val tokens: List<WhereToken>) {
        private var pos = 0

        /** NOT/parenthesis nesting; bounded so a pathological clause cannot overflow the stack. */
        private var depth = 0

        fun parseAll(): ((List<String>) -> Boolean)? {
            val predicate = parseOr() ?: return null
            return if (pos == tokens.size) predicate else null
        }

        private fun peekKeyword(keyword: String): Boolean =
            (tokens.getOrNull(pos) as? WhereToken.Word)?.text?.equals(keyword, ignoreCase = true) == true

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
            if (tokens.getOrNull(pos) == WhereToken.OpenParen) {
                pos++
                val inner = parseOr() ?: return null
                if (tokens.getOrNull(pos) != WhereToken.CloseParen) return null
                pos++
                return inner
            }
            return parseComparison()
        }

        private fun parseComparison(): ((List<String>) -> Boolean)? {
            val colName = when (val token = tokens.getOrNull(pos)) {
                is WhereToken.Word -> token.text.takeUnless { it.uppercase() in KEYWORDS }
                // "Column" — a double-quoted name, as LibreOffice Base writes identifiers.
                is WhereToken.Quoted -> token.text.takeIf { token.quote == '"' }
                else -> null
            } ?: return null
            val colIdx = table.columns.indexOfFirst { it.name.equals(colName, ignoreCase = true) }
            if (colIdx < 0) return null
            pos++

            var negateLike = false
            val op = when (val token = tokens.getOrNull(pos)) {
                is WhereToken.Operator -> token.symbol
                is WhereToken.Word -> when {
                    token.text.equals("LIKE", ignoreCase = true) -> "LIKE"
                    token.text.equals("NOT", ignoreCase = true) &&
                        (tokens.getOrNull(pos + 1) as? WhereToken.Word)?.text?.equals("LIKE", ignoreCase = true) == true -> {
                        negateLike = true
                        pos++
                        "LIKE"
                    }
                    else -> null
                }
                else -> null
            } ?: return null
            pos++

            val literal = when (val token = tokens.getOrNull(pos)) {
                is WhereToken.Quoted -> token.text
                is WhereToken.Number -> token.text
                is WhereToken.Word -> token.text.takeUnless { it.uppercase() in KEYWORDS }
                else -> null
            } ?: return null
            pos++

            if (op == "LIKE") {
                val likeRegex = likePatternToRegex(literal)
                return { row -> likeRegex.matches(row.getOrElse(colIdx) { "" }) != negateLike }
            }
            val litNum = literal.toDoubleOrNull()
            return { row ->
                val cell = row.getOrElse(colIdx) { "" }
                val cellNum = cell.toDoubleOrNull()
                if (cellNum != null && litNum != null) {
                    // IEEE comparison, as before: -0 equals 0.
                    when (op) {
                        "=" -> cellNum == litNum
                        "!=", "<>" -> cellNum != litNum
                        ">" -> cellNum > litNum
                        ">=" -> cellNum >= litNum
                        "<" -> cellNum < litNum
                        else -> cellNum <= litNum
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

    /** Strips the quotes of a quoted literal and collapses its doubled quotes (`'O''Brien'` → `O'Brien`). */
    private fun unquoteSqlLiteral(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.length < 2) return trimmed
        val quote = trimmed.first()
        return if ((quote == '\'' || quote == '"') && trimmed.last() == quote) {
            trimmed.substring(1, trimmed.length - 1).replace("$quote$quote", quote.toString())
        } else {
            trimmed
        }
    }
}
