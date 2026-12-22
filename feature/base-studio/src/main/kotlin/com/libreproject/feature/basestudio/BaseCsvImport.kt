package com.libreproject.feature.basestudio

import com.libreproject.core.data.CsvContent
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbTableData

/** Where the records of a CSV file go. */
sealed interface CsvImportTarget {
    data class NewTable(val name: String) : CsvImportTarget
    data class ExistingTable(val name: String) : CsvImportTarget
}

/** [content] without its first record when that one holds the column names. */
internal fun csvDataRows(content: CsvContent, hasHeader: Boolean): List<List<String>> =
    if (hasHeader) content.records.drop(1) else content.records

/** A table named [name] with the records of [content]; columns without a usable name are numbered. */
internal fun csvAsNewTable(content: CsvContent, hasHeader: Boolean, name: String): OdbTableData {
    val rows = csvDataRows(content, hasHeader)
    val header = if (hasHeader) content.records.firstOrNull().orEmpty() else emptyList()
    val columnCount = maxOf(header.size, rows.maxOfOrNull { it.size } ?: 0)
    val names = ArrayList<String>()
    repeat(columnCount) { index ->
        val wanted = sanitizeSqlIdentifier(header.getOrElse(index) { "" }).ifEmpty { "COL${index + 1}" }
        names += uniqueName(wanted) { name -> names.any { it.equals(name, ignoreCase = true) } }
    }
    val firstValues = rows.map { it.firstOrNull().orEmpty() }
    val isFirstColumnKey = firstValues.none { it.isBlank() } && firstValues.toHashSet().size == firstValues.size
    return OdbTableData(
        name = name,
        columns = names.mapIndexed { index, column ->
            OdbColumnSpec(column, "TEXT", isPrimaryKey = index == 0 && isFirstColumnKey)
        },
        rows = rows.map { normalizeRow(it, columnCount) },
    )
}

/**
 * For each column of [table] the position of its value in a record of [content], `null` when the file
 * has none. Columns are matched by name; when no name fits, or there are none, by position.
 */
internal fun csvColumnSources(content: CsvContent, hasHeader: Boolean, table: OdbTableData): List<Int?> {
    if (hasHeader) {
        val header = content.records.firstOrNull().orEmpty().map { sanitizeSqlIdentifier(it).lowercase() }
        val byName = table.columns.map { column ->
            header.indexOf(sanitizeSqlIdentifier(column.name).lowercase()).takeIf { it >= 0 }
        }
        if (byName.any { it != null }) return byName
    }
    val width = content.records.maxOfOrNull { it.size } ?: 0
    return table.columns.indices.map { index -> index.takeIf { it < width } }
}

/** How many columns of the file have no place in [table]. */
internal fun csvIgnoredColumnCount(content: CsvContent, hasHeader: Boolean, table: OdbTableData): Int {
    val width = content.records.maxOfOrNull { it.size } ?: 0
    return width - csvColumnSources(content, hasHeader, table).filterNotNull().distinct().size
}

internal fun csvAppendedTo(table: OdbTableData, content: CsvContent, hasHeader: Boolean): OdbTableData {
    val sources = csvColumnSources(content, hasHeader, table)
    val added = csvDataRows(content, hasHeader).map { record ->
        sources.map { source -> source?.let(record::getOrNull).orEmpty() }
    }
    return table.copy(rows = table.rows + added)
}

/** [wanted], or [wanted] with the first number that makes it free. */
internal fun uniqueName(wanted: String, isTaken: (String) -> Boolean): String {
    if (!isTaken(wanted)) return wanted
    return generateSequence(2) { it + 1 }.map { "${wanted}_$it" }.first { !isTaken(it) }
}
