package com.libreproject.core.data

import com.libreproject.core.model.OdbTableData
import java.io.IOException
import java.io.Reader
import java.io.Writer

/** The records of a CSV file as they were read; they can differ in length. [name] is the file's name without extension. */
data class CsvContent(val name: String, val records: List<List<String>>)

/** The file holds more than this app can keep in memory and store in an `.odb` it could open again. */
class CsvTooLargeException : IOException("The CSV file is too large")

/**
 * CSV text of Base tables.
 *
 * A spreadsheet runs a value such as `=HYPERLINK(…)` or `+82-10-1234` as a formula when it opens the
 * file, so such a value is written with a leading apostrophe. Reading takes exactly that apostrophe
 * away again: a table that is exported and imported comes back unchanged.
 */
internal object OdbCsv {
    const val MAX_FILE_BYTES = 16L * 1024L * 1024L
    private const val MAX_CELLS = 1_000_000
    private const val QUOTE = '"'

    /** Full-width forms count too: spreadsheets with an East Asian locale read them as the plain signs. */
    private val FORMULA_START = Regex("'*[=+\\-@\\t\\r＝＋－＠].+", RegexOption.DOT_MATCHES_ALL)
    private val PLAIN_NUMBER = Regex("[+-](?:[0-9][0-9.,]*|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?%?")

    fun parse(source: Reader, separator: Char): List<List<String>> {
        val records = ArrayList<List<String>>()
        var record = ArrayList<String>()
        val field = StringBuilder()
        var isQuotedField = false
        var cells = 0

        fun endField() {
            if (++cells > MAX_CELLS) throw CsvTooLargeException()
            record += withoutFormulaGuard(field.toString())
            field.setLength(0)
            isQuotedField = false
        }

        fun endRecord() {
            // An empty line is no record.
            if (record.isEmpty() && field.isEmpty() && !isQuotedField) return
            endField()
            records += record
            record = ArrayList()
        }

        val reader = source.buffered()
        var insideQuotes = false
        var next = reader.read()
        while (next >= 0) {
            val char = next.toChar()
            next = reader.read()
            when {
                insideQuotes && char == QUOTE && next == QUOTE.code -> {
                    field.append(QUOTE)
                    next = reader.read()
                }
                insideQuotes && char == QUOTE -> insideQuotes = false
                insideQuotes -> field.append(char)
                char == QUOTE && field.isEmpty() && !isQuotedField -> {
                    insideQuotes = true
                    isQuotedField = true
                }
                char == separator -> endField()
                char == '\n' -> endRecord()
                char == '\r' -> {
                    if (next == '\n'.code) next = reader.read()
                    endRecord()
                }
                else -> field.append(char)
            }
        }
        endRecord()
        return records
    }

    /** Writes the column names and all rows; returns how many values got the apostrophe. */
    fun write(table: OdbTableData, writer: Writer): Int {
        var guarded = 0
        fun writeRecord(values: List<String>) {
            values.forEachIndexed { index, value ->
                if (index > 0) writer.append(',')
                val isGuarded = looksLikeFormula(value)
                if (isGuarded) guarded++
                val text = if (isGuarded) "'$value" else value
                // A record of one empty value must not look like an empty line.
                val needsQuotes = text.any { it == ',' || it == QUOTE || it == '\n' || it == '\r' } ||
                    (text.isEmpty() && values.size == 1)
                if (needsQuotes) {
                    writer.append(QUOTE).append(text.replace("\"", "\"\"")).append(QUOTE)
                } else {
                    writer.append(text)
                }
            }
            writer.append("\r\n")
        }
        writeRecord(table.columns.map { it.name })
        table.rows.forEach { row -> writeRecord(List(table.columns.size) { row.getOrElse(it) { "" } }) }
        return guarded
    }

    private fun looksLikeFormula(value: String): Boolean =
        FORMULA_START.matches(value) && !PLAIN_NUMBER.matches(value)

    private fun withoutFormulaGuard(value: String): String =
        if (value.startsWith('\'') && looksLikeFormula(value.substring(1))) value.substring(1) else value
}
