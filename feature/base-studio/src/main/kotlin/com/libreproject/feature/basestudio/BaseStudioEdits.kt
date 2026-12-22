package com.libreproject.feature.basestudio

import com.libreproject.core.data.OdbWorkingDraft
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData

/** The state with the unsubmitted form fields written into the record they belong to. */
internal fun commitPendingFormDraft(loaded: BaseStudioUiState.Loaded): BaseStudioUiState.Loaded {
    val draft = loaded.formFieldDraft ?: return loaded
    if (!loaded.hasUnsavedFormDraft) return loaded.copy(formFieldDraft = null)
    val table = loaded.activeFormBoundTable ?: return loaded.copy(formFieldDraft = null)
    val idx = loaded.activeFormRecordIndex.coerceIn(0, (table.rows.size - 1).coerceAtLeast(0))
    val normalized = normalizeRow(draft, table.columns.size)
    val nextTables = loaded.document.tables.map { t ->
        if (!t.name.equals(table.name, ignoreCase = true)) {
            t
        } else if (idx in t.rows.indices) {
            val updated = t.rows.toMutableList()
            updated[idx] = normalized
            t.copy(rows = updated)
        } else {
            t.copy(rows = t.rows + listOf(normalized))
        }
    }
    return loaded.copy(
        document = loaded.document.copy(tables = nextTables),
        formFieldDraft = null,
        isDirty = true,
    )
}

internal fun BaseStudioUiState.Loaded.toWorkingDraft(): OdbWorkingDraft = OdbWorkingDraft(
    tables = document.tables,
    savedQueries = document.savedQueries,
    selectedTableName = selectedTableName,
    sqlDraft = sqlDraft,
    selectedFormId = selectedFormId,
    activeFormRecordIndex = activeFormRecordIndex,
    formFieldDraft = formFieldDraft,
    formDraftTable = formDraftTable.takeIf { formFieldDraft != null },
    selectedReportId = selectedReportId,
)

/**
 * [queries] with [sql] stored as [name]. A query of that name is replaced where it is: the one outside
 * any folder first, else the only one there is. Queries of that name in other folders stay untouched.
 */
internal fun withSavedQuery(queries: List<OdbSavedQuery>, name: String, sql: String): List<OdbSavedQuery> {
    val sameName = queries.filter { it.name.equals(name, ignoreCase = true) }
    val replaced = sameName.firstOrNull { it.folder.isEmpty() } ?: sameName.singleOrNull()
        ?: return queries + OdbSavedQuery(name, sql)
    return queries.map { if (it === replaced) it.copy(name = name, sql = sql) else it }
}

internal fun normalizeRow(values: List<String>, colCount: Int): List<String> =
    List(colCount) { idx -> values.getOrElse(idx) { "" } }

/**
 * Sanitizes a user-supplied table or column name while preserving Unicode letters (e.g. Hangul)
 * and digits. Rejects names containing no letter or digit so blank/punctuation-only input cannot
 * become `"___"`.
 */
internal fun sanitizeSqlIdentifier(raw: String): String {
    val cleaned = raw.trim().replace(SQL_IDENTIFIER_DISALLOWED_REGEX, "_")
    if (cleaned.isEmpty() || cleaned.all { it == '_' }) return ""
    return if (cleaned.first().isDigit()) "_$cleaned" else cleaned
}

private val SQL_IDENTIFIER_DISALLOWED_REGEX = Regex("[^\\p{L}\\p{N}_]")

/** Ready-to-edit statements about [table], by chip label, using its own columns: they run as they are. */
internal fun sqlTemplatesFor(table: OdbTableData?): List<Pair<String, String>> {
    val name = sqlName(table?.name ?: "ITEMS")
    val columns = table?.columns.orEmpty().ifEmpty { listOf(OdbColumnSpec("ID", isPrimaryKey = true)) }
    val key = sqlName((columns.firstOrNull { it.isPrimaryKey } ?: columns.first()).name)
    val filtered = sqlName((columns.firstOrNull { !it.isPrimaryKey } ?: columns.first()).name)
    return listOf(
        "SELECT *" to "SELECT * FROM $name",
        "WHERE" to "SELECT * FROM $name WHERE $filtered <> ''",
        "ORDER BY" to "SELECT * FROM $name ORDER BY $key DESC LIMIT 10",
        "INSERT" to "INSERT INTO $name VALUES (${columns.joinToString(", ") { "''" }})",
    )
}

/** [name] as SQL reads it back: quoted unless it is a plain identifier. */
internal fun sqlName(name: String): String =
    if (PLAIN_SQL_IDENTIFIER_REGEX.matches(name)) name else "\"${name.replace("\"", "\"\"")}\""

private val PLAIN_SQL_IDENTIFIER_REGEX = Regex("[\\p{L}_][\\p{L}\\p{N}_]*")

/** An `UPDATE` or `DELETE` without `WHERE`, which changes or removes every row of its table. */
internal fun changesEveryRow(sql: String): Boolean {
    // Quoted text can hold the word WHERE, so it goes first.
    val words = sql.replace(QUOTED_SQL_REGEX, " ").split(NON_WORD_REGEX).filter { it.isNotEmpty() }
    val isChange = words.firstOrNull()?.let { it.equals("UPDATE", true) || it.equals("DELETE", true) } == true
    return isChange && words.none { it.equals("WHERE", ignoreCase = true) }
}

private val QUOTED_SQL_REGEX = Regex("'[^']*'|\"[^\"]*\"")
private val NON_WORD_REGEX = Regex("[^\\p{L}\\p{N}_]+")

/**
 * Returns `true` strictly for a single read-only `SELECT` query (ignoring leading whitespace and
 * SQL comments, and rejecting chained `;` statements or DML/DDL such as INSERT/UPDATE/DELETE/CREATE).
 */
internal fun isReadOnlySelectSql(sql: String): Boolean {
    var i = 0
    val n = sql.length
    while (i < n) {
        while (i < n && sql[i].isWhitespace()) i++
        if (i + 1 < n && sql[i] == '-' && sql[i + 1] == '-') {
            i += 2
            while (i < n && sql[i] != '\n') i++
        } else if (i + 1 < n && sql[i] == '/' && sql[i + 1] == '*') {
            val end = sql.indexOf("*/", i + 2)
            if (end < 0) return false
            i = end + 2
        } else {
            break
        }
    }
    if (i >= n) return false
    val kwStart = i
    while (i < n && sql[i].isLetter()) i++
    val firstKeyword = sql.substring(kwStart, i)
    if (!firstKeyword.equals("SELECT", ignoreCase = true)) return false
    if (i < n && !sql[i].isWhitespace()) return false

    // Reject multi-statement scripts (any non-whitespace/comment tokens after a semicolon outside quotes).
    var inSingle = false
    var inDouble = false
    var idx = i
    while (idx < n) {
        val c = sql[idx]
        when {
            inSingle -> {
                if (c == '\'') {
                    if (idx + 1 < n && sql[idx + 1] == '\'') idx++ else inSingle = false
                }
            }
            inDouble -> {
                if (c == '"') {
                    if (idx + 1 < n && sql[idx + 1] == '"') idx++ else inDouble = false
                }
            }
            c == '\'' -> inSingle = true
            c == '"' -> inDouble = true
            c == ';' -> {
                val tail = sql.substring(idx + 1).trim()
                if (tail.isNotEmpty()) return false
            }
        }
        idx++
    }
    return true
}
