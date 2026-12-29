package com.libreproject.core.model

/** Character encoding offered when saving a Calc sheet as CSV. */
enum class CsvExportEncoding {
    /** UTF-8 with BOM so Microsoft Excel detects Korean and other non-ASCII text reliably. */
    UTF8_BOM,
    UTF8,
    CP949,
}

/** Field delimiter offered when saving a Calc sheet as CSV. */
enum class CsvExportSeparator(val char: Char) {
    COMMA(','),
    SEMICOLON(';'),
    TAB('\t'),
}

/** User choices collected by the CSV save dialog before exporting a copy. */
data class CsvExportOptions(
    /** 0-based sheet index to export; `null` exports the active sheet. */
    val sheetIndex: Int? = null,
    val encoding: CsvExportEncoding = CsvExportEncoding.UTF8_BOM,
    val separator: CsvExportSeparator = CsvExportSeparator.COMMA,
)
