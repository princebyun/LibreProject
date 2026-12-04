package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbArchiveSummary
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbFormEntry
import com.libreproject.core.model.OdbReportEntry
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class SerializedOdbColumn(
    val name: String,
    val type: String = "TEXT",
    val isPrimaryKey: Boolean = false,
)

@Serializable
private data class SerializedOdbTable(
    val name: String,
    val columns: List<SerializedOdbColumn>,
    val rows: List<List<String>>,
)

@Serializable
private data class SerializedOdbPayload(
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

/**
 * Interactive `.odb` database repository reading/persisting tables, saved SQL queries,
 * embedded forms, and reports directly inside standards-compliant OpenDocument Database archives.
 */
@Singleton
class OdbDatabaseRepository @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    suspend fun openDatabase(originUri: DocumentUri): Result<OdbDatabaseDocument> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_open_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(originUri, tempFile).getOrThrow()
                val entries = OdfPackage.readEntries(tempFile).associate { it.name to it.bytes }

                val contentXml = entries[CONTENT_XML_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
                val engine = when {
                    entries.keys.any { it.contains("firebird", ignoreCase = true) } ||
                        contentXml.contains("firebird", ignoreCase = true) -> "Embedded Firebird"
                    entries.keys.any { it.contains("hsqldb", ignoreCase = true) || it.startsWith("database/script") } ->
                        "Legacy HSQLDB (Firebird Migration Ready)"
                    else -> "Embedded Firebird / ODB"
                }

                // Only archives written by this app carry editable table data. A desktop .odb keeps its rows
                // inside the embedded engine, which is not readable here: show no tables rather than samples.
                val tablesJson = entries[TABLES_JSON_ENTRY]?.toString(Charsets.UTF_8)
                val isAppManagedArchive = !tablesJson.isNullOrBlank()
                val tables = if (isAppManagedArchive) {
                    val decoded = json.decodeFromString(SerializedOdbPayload.serializer(), tablesJson!!)
                    decoded.tables.map { t ->
                        OdbTableData(
                            name = t.name,
                            columns = t.columns.map { OdbColumnSpec(it.name, it.type, it.isPrimaryKey) },
                            rows = t.rows,
                        )
                    }
                } else {
                    emptyList()
                }

                val savedQueries = parseSavedQueries(contentXml).map { it.query }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbSavedQuery("AllRecords", "SELECT * FROM ${first.name}"))
                    } else {
                        emptyList()
                    }
                }

                // Desktop archives name their forms/reports in content.xml (<db:component db:name xlink:href>).
                val componentNames = parseComponentNames(contentXml)

                val formIds = entries.keys
                    .filter { it.startsWith("forms/") && it.endsWith("/content.xml") }
                    .map { it.removePrefix("forms/").substringBefore('/') }
                    .distinct()
                val forms = formIds.map { formId ->
                    val xml = entries["forms/$formId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val formName = componentNames["forms/$formId"]
                        ?: Regex("""name="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: formId
                    val boundTable = Regex("""table="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: tables.firstOrNull()?.name.orEmpty()
                    val matchedTable = tables.firstOrNull { it.name.equals(boundTable, ignoreCase = true) }
                        ?: tables.firstOrNull()
                    OdbFormEntry(
                        id = formId,
                        name = formName,
                        boundTable = matchedTable?.name ?: boundTable,
                        fields = matchedTable?.columns?.map { it.name }.orEmpty(),
                    )
                }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbFormEntry("Obj11", "${first.name} Entry Form", first.name, first.columns.map { it.name }))
                    } else {
                        emptyList()
                    }
                }

                val reportIds = entries.keys
                    .filter { it.startsWith("reports/") && it.endsWith("/content.xml") }
                    .map { it.removePrefix("reports/").substringBefore('/') }
                    .distinct()
                val reports = reportIds.map { repId ->
                    val xml = entries["reports/$repId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val repName = componentNames["reports/$repId"]
                        ?: Regex("""name="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: repId
                    val source = Regex("""source="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: tables.firstOrNull()?.name.orEmpty()
                    val matchedTable = tables.firstOrNull { it.name.equals(source, ignoreCase = true) }
                        ?: tables.firstOrNull()
                    OdbReportEntry(
                        id = repId,
                        name = repName,
                        sourceTableOrQuery = matchedTable?.name ?: source,
                        summaryColumns = matchedTable?.columns?.map { it.name }.orEmpty(),
                    )
                }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbReportEntry("Rep11", "${first.name} Summary Report", first.name, first.columns.map { it.name }))
                    } else {
                        emptyList()
                    }
                }

                val summary = OdbArchiveSummary(
                    displayName = meta.displayName,
                    databaseEngine = engine,
                    tableEntries = tables.map { it.name },
                    queryEntries = savedQueries.map { it.name },
                    formEntries = forms.map { it.name },
                    reportEntries = reports.map { it.name },
                )

                OdbDatabaseDocument(
                    uri = originUri,
                    summary = summary,
                    tables = tables,
                    savedQueries = savedQueries,
                    forms = forms,
                    reports = reports,
                )
            } finally {
                tempFile.delete()
            }
        }
    }

    /**
     * Writes the edited tables/queries back into the origin `.odb` without destroying it: the current
     * origin archive is re-read and every entry this studio does not own (embedded Firebird/HSQLDB
     * database, `META-INF/manifest.xml`, desktop form/report documents, settings, images…) is carried
     * over byte-for-byte. `content.xml` is only touched to update `<db:queries>` when they changed.
     */
    suspend fun saveDatabase(document: OdbDatabaseDocument): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val root = originConnector.workingSessionsRootDir()
            val baseFile = File(root, "odb_base_${System.nanoTime()}.odb")
            val outFile = File(root, "odb_save_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(document.uri, baseFile).getOrThrow()
                // A non-ZIP origin throws here, before anything is written.
                val baseEntries = OdfPackage.readEntries(baseFile)
                val merged = mergeIntoArchive(baseEntries, document)
                OdfPackage.write(outFile, merged.mimeType, merged.entries)
                originConnector.writeFromWorkingFile(outFile, document.uri).getOrThrow()
            } finally {
                baseFile.delete()
                outFile.delete()
            }
        }
    }

    private class MergedArchive(val mimeType: String, val entries: List<OdfPackage.Entry>)

    private fun mergeIntoArchive(base: List<OdfPackage.Entry>, document: OdbDatabaseDocument): MergedArchive {
        val baseByName = base.associateBy { it.name }
        val mimeType = baseByName[OdfPackage.MIMETYPE_ENTRY]?.bytes?.toString(Charsets.US_ASCII)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ODB_MIME_TYPE
        val hasManifest = OdfPackage.MANIFEST_ENTRY in baseByName

        val contentXml = baseByName[CONTENT_XML_ENTRY]
            ?.let { withSavedQueries(it.bytes, document.savedQueries) }
            ?: freshContentXml(document.savedQueries).toByteArray(Charsets.UTF_8)
        val tablesPayload = serializeTables(document).toByteArray(Charsets.UTF_8)

        // Desktop form/report sub-documents are never rewritten; only studio-created ones get a stub.
        val stubs = document.forms
            .filter { form -> base.none { it.name.startsWith("forms/${form.id}/") } }
            .map { form ->
                OdfPackage.Entry(
                    "forms/${form.id}/content.xml",
                    """<form name="${escapeXmlAttr(form.name)}" table="${escapeXmlAttr(form.boundTable)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            } + document.reports
            .filter { report -> base.none { it.name.startsWith("reports/${report.id}/") } }
            .map { report ->
                OdfPackage.Entry(
                    "reports/${report.id}/content.xml",
                    """<report name="${escapeXmlAttr(report.name)}" source="${escapeXmlAttr(report.sourceTableOrQuery)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            }
        val studioOwnedPaths = listOf(CONTENT_XML_ENTRY, TABLES_JSON_ENTRY) + stubs.map { it.name }

        val out = mutableListOf<OdfPackage.Entry>()
        for (entry in base) {
            when {
                entry.name == OdfPackage.MIMETYPE_ENTRY -> Unit // rewritten first, STORED
                entry.name == CONTENT_XML_ENTRY -> out += OdfPackage.Entry(entry.name, contentXml, entry.method)
                entry.name == TABLES_JSON_ENTRY -> out += OdfPackage.Entry(entry.name, tablesPayload, entry.method)
                entry.name == OdfPackage.MANIFEST_ENTRY -> {
                    val patched = OdfPackage.withManifestEntries(entry.bytes.toString(Charsets.UTF_8), studioOwnedPaths)
                    out += OdfPackage.Entry(entry.name, patched.toByteArray(Charsets.UTF_8), entry.method)
                }
                // Earlier builds of this app wrote a fake 23-byte database that desktop LibreOffice rejects.
                !hasManifest && entry.name == FIREBIRD_DB_ENTRY && entry.bytes.contentEquals(LEGACY_FIREBIRD_PLACEHOLDER) -> Unit
                else -> out += entry
            }
        }
        if (CONTENT_XML_ENTRY !in baseByName) out += OdfPackage.Entry(CONTENT_XML_ENTRY, contentXml)
        if (TABLES_JSON_ENTRY !in baseByName) out += OdfPackage.Entry(TABLES_JSON_ENTRY, tablesPayload)
        out += stubs
        if (!hasManifest) {
            val manifest = OdfPackage.buildManifest(mimeType, out.map { it.name })
            out += OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray(Charsets.UTF_8))
        }
        return MergedArchive(mimeType, out)
    }

    /** Rewrites only the `<db:queries>` block, and only when the saved queries actually changed. */
    private fun withSavedQueries(contentBytes: ByteArray, queries: List<OdbSavedQuery>): ByteArray {
        val xml = contentBytes.toString(Charsets.UTF_8)
        val existing = parseSavedQueries(xml)
        if (existing.map { it.query } == queries) return contentBytes

        val elements = queries.joinToString(separator = "") { query ->
            // Unchanged queries keep their original element (extra attributes, ordering, children).
            existing.firstOrNull { it.query == query }?.elementXml
                ?: """<db:query db:name="${escapeXmlAttr(query.name)}" db:command="${escapeXmlAttr(query.sql)}"/>"""
        }
        val block = "<db:queries>$elements</db:queries>"
        val patched = when {
            QUERIES_BLOCK_REGEX.containsMatchIn(xml) -> QUERIES_BLOCK_REGEX.replaceFirst(xml, Regex.escapeReplacement(block))
            xml.contains("</office:database>") -> xml.replaceFirst("</office:database>", "$block</office:database>")
            else -> throw IOException("content.xml has no <office:database> element; saved queries cannot be stored")
        }
        return patched.toByteArray(Charsets.UTF_8)
    }

    private class ParsedQuery(val query: OdbSavedQuery, val elementXml: String)

    private fun parseSavedQueries(contentXml: String): List<ParsedQuery> =
        QUERY_ELEMENT_REGEX.findAll(contentXml).mapNotNull { match ->
            val openTag = match.groupValues[1]
            val name = Regex("""db:name="([^"]*)"""").find(openTag)?.groupValues?.get(1) ?: return@mapNotNull null
            val command = Regex("""db:command="([^"]*)"""").find(openTag)?.groupValues?.get(1) ?: return@mapNotNull null
            ParsedQuery(OdbSavedQuery(unescapeXmlAttr(name), unescapeXmlAttr(command)), match.value)
        }.toList()

    /** `forms/Obj11` → `Customers` from `<db:component db:name="Customers" xlink:href="forms/Obj11"/>`. */
    private fun parseComponentNames(contentXml: String): Map<String, String> =
        Regex("""<db:component(?=[\s/>])[^>]*>""").findAll(contentXml).mapNotNull { match ->
            val tag = match.value
            val name = Regex("""db:name="([^"]*)"""").find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
            val href = Regex("""xlink:href="([^"]*)"""").find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
            href.trimEnd('/') to unescapeXmlAttr(name)
        }.toMap()

    private fun freshContentXml(queries: List<OdbSavedQuery>): String {
        val queriesXml = queries.joinToString("\n      ") { q ->
            """<db:query db:name="${escapeXmlAttr(q.name)}" db:command="${escapeXmlAttr(q.sql)}"/>"""
        }
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" office:version="1.3">
              <office:body><office:database>
                <db:data-source><db:connection-data><db:connection-resource xlink:href="sdbc:embedded:firebird" xmlns:xlink="http://www.w3.org/1999/xlink"/></db:connection-data></db:data-source>
                <db:queries>
                  $queriesXml
                </db:queries>
              </office:database></office:body>
            </office:document-content>
        """.trimIndent()
    }

    private fun serializeTables(document: OdbDatabaseDocument): String = json.encodeToString(
        SerializedOdbPayload.serializer(),
        SerializedOdbPayload(
            tables = document.tables.map { t ->
                SerializedOdbTable(
                    name = t.name,
                    columns = t.columns.map { SerializedOdbColumn(it.name, it.type, it.isPrimaryKey) },
                    rows = t.rows,
                )
            },
        ),
    )

    fun executeSql(
        document: OdbDatabaseDocument,
        sql: String,
    ): Pair<OdbDatabaseDocument, OdbSqlQueryResult> {
        val (nextTables, result) = OdbSqlEngine.execute(document.tables, sql)
        val updatedDoc = if (nextTables !== document.tables) {
            document.copy(
                tables = nextTables,
                summary = document.summary.copy(tableEntries = nextTables.map { it.name }),
            )
        } else {
            document
        }
        return updatedDoc to result
    }

    private fun escapeXmlAttr(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescapeXmlAttr(value: String): String =
        value.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    companion object {
        const val TABLES_JSON_ENTRY = "database/tables_data.json"
        const val ODB_MIME_TYPE = "application/vnd.oasis.opendocument.database"
        private const val CONTENT_XML_ENTRY = "content.xml"
        private const val FIREBIRD_DB_ENTRY = "database/firebird.fdb"
        private val LEGACY_FIREBIRD_PLACEHOLDER = "FIREBIRD_EMBEDDED_STORE".toByteArray(Charsets.UTF_8)
        private val QUERIES_BLOCK_REGEX =
            Regex("""<db:queries(?=[\s/>])[^>]*?(?:/>|>.*?</db:queries>)""", RegexOption.DOT_MATCHES_ALL)
        private val QUERY_ELEMENT_REGEX =
            // (?=[\s/>]) keeps <db:query-collection> folders from being read as queries.
            Regex("""(<db:query(?=[\s/>])[^>]*?)(?:/>|>.*?</db:query>)""", RegexOption.DOT_MATCHES_ALL)

        fun defaultStarterTables(): List<OdbTableData> = listOf(
            OdbTableData(
                name = "ITEMS",
                columns = listOf(
                    OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
                    OdbColumnSpec("NAME", "TEXT"),
                    OdbColumnSpec("CATEGORY", "TEXT"),
                    OdbColumnSpec("QTY", "INTEGER"),
                    OdbColumnSpec("PRICE", "REAL"),
                ),
                rows = listOf(
                    listOf("1", "Android Tablet Pro", "Hardware", "14", "890000"),
                    listOf("2", "Stylus Pen Gen2", "Accessory", "42", "129000"),
                    listOf("3", "USB-C Dock 4K", "Accessory", "8", "78000"),
                ),
            ),
            OdbTableData(
                name = "SUPPLIERS",
                columns = listOf(
                    OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
                    OdbColumnSpec("COMPANY", "TEXT"),
                    OdbColumnSpec("CITY", "TEXT"),
                ),
                rows = listOf(
                    listOf("10", "Seoul Devices Co.", "Seoul"),
                    listOf("20", "Busan Peripherals", "Busan"),
                ),
            ),
        )
    }
}
