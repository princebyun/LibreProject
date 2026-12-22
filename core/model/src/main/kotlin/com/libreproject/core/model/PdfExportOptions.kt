package com.libreproject.core.model

enum class PdfImageQuality {
    /** Photos at 150 dpi and stronger compression: for e-mail and messengers. */
    SMALL,
    STANDARD,

    /** Images as they are in the document. */
    ORIGINAL,
}

data class PdfExportOptions(
    /** Pages as [normalizePdfPageRange] returns them; empty = all. */
    val pageRange: String = "",
    val imageQuality: PdfImageQuality = PdfImageQuality.STANDARD,
    /** PDF/A-2b, for archiving. It allows no password. */
    val isArchive: Boolean = false,
    /** Needed to open the PDF; empty = none. */
    val password: String = "",
) {
    init {
        require(!isArchive || password.isEmpty()) { "PDF/A does not allow encryption" }
    }

    /** Without the password, which must not end up in a log. */
    override fun toString(): String =
        "PdfExportOptions(pageRange=$pageRange, imageQuality=$imageQuality, isArchive=$isArchive, hasPassword=${password.isNotEmpty()})"
}

private val PAGE_RANGE_PART = Regex("""(\d{1,6})?\s*(?:([-~–])\s*(\d{1,6})?)?""")

/**
 * [input] such as `1-3, 5, 8-` in the form the engine reads (`1-3,5,8-12`), empty for all pages, or
 * `null` when it names no pages of a document with [pageCount] pages (`null` = unknown).
 */
fun normalizePdfPageRange(input: String, pageCount: Int?): String? {
    if (input.isBlank()) return ""
    val parts = input.trim().split(',', ';').map { part ->
        val match = PAGE_RANGE_PART.matchEntire(part.trim()) ?: return null
        val (first, dash, last) = match.destructured
        if (first.isEmpty() && last.isEmpty()) return null
        val from = if (first.isEmpty()) 1 else first.toInt()
        val to = when {
            dash.isEmpty() -> from
            last.isEmpty() -> pageCount
            else -> last.toInt()
        }
        if (from < 1 || (to != null && to < from) || (pageCount != null && to != null && to > pageCount)) return null
        when (to) {
            from -> "$from"
            null -> "$from-"
            else -> "$from-$to"
        }
    }
    return parts.joinToString(",")
}
