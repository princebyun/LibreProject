package com.libreproject.core.common

/**
 * Bidirectional extension ↔ MIME type mapping across OpenDocument, Microsoft Office (OOXML &
 * legacy binary), and common exchange formats supported by LibreOfficeKit.
 */
object OfficeFormats {

    /**
     * [raw] reduced to a plain file name that cannot leave the folder it is joined to: the last
     * `/` or `\\` segment, no control characters, not `.` or `..`. `null` when nothing usable remains.
     * For names other apps supply (a content provider's DISPLAY_NAME).
     */
    fun safeLeafName(raw: String?): String? = raw
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.filterNot { it.isISOControl() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "." && it != ".." }

    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    const val MIME_DOC = "application/msword"
    const val MIME_XLS = "application/vnd.ms-excel"
    const val MIME_PPT = "application/vnd.ms-powerpoint"
    const val MIME_RTF = "application/rtf"
    const val MIME_PDF = "application/pdf"
    const val MIME_CSV = "text/csv"
    const val MIME_TSV = "text/tab-separated-values"
    const val MIME_TXT = "text/plain"
    const val MIME_HTML = "text/html"
    const val MIME_EPUB = "application/epub+zip"
    const val MIME_SVG = "image/svg+xml"
    const val MIME_PNG = "image/png"

    private val EXTENSION_TO_MIME: Map<String, String> = mapOf(
        "odt" to OdfFormats.MIME_ODT,
        "ods" to OdfFormats.MIME_ODS,
        "odp" to OdfFormats.MIME_ODP,
        "odg" to OdfFormats.MIME_ODG,
        "odf" to OdfFormats.MIME_ODF,
        "odb" to OdfFormats.MIME_ODB,
        "ott" to OdfFormats.MIME_OTT,
        "ots" to OdfFormats.MIME_OTS,
        "otp" to OdfFormats.MIME_OTP,
        "docx" to MIME_DOCX,
        "xlsx" to MIME_XLSX,
        "pptx" to MIME_PPTX,
        "doc" to MIME_DOC,
        "xls" to MIME_XLS,
        "ppt" to MIME_PPT,
        "rtf" to MIME_RTF,
        "pdf" to MIME_PDF,
        "csv" to MIME_CSV,
        "tsv" to MIME_TSV,
        "txt" to MIME_TXT,
        "md" to "text/markdown",
        "html" to MIME_HTML,
        "htm" to MIME_HTML,
        "epub" to MIME_EPUB,
        "svg" to MIME_SVG,
        "png" to MIME_PNG,
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
    )

    private val MIME_TO_EXTENSION: Map<String, String> = mapOf(
        OdfFormats.MIME_ODT to "odt",
        OdfFormats.MIME_ODS to "ods",
        OdfFormats.MIME_ODP to "odp",
        OdfFormats.MIME_ODG to "odg",
        OdfFormats.MIME_ODF to "odf",
        OdfFormats.MIME_ODB to "odb",
        OdfFormats.MIME_OTT to "ott",
        OdfFormats.MIME_OTS to "ots",
        OdfFormats.MIME_OTP to "otp",
        MIME_DOCX to "docx",
        MIME_XLSX to "xlsx",
        MIME_PPTX to "pptx",
        MIME_DOC to "doc",
        MIME_XLS to "xls",
        MIME_PPT to "ppt",
        MIME_RTF to "rtf",
        "text/rtf" to "rtf",
        MIME_PDF to "pdf",
        MIME_CSV to "csv",
        "text/comma-separated-values" to "csv",
        "application/csv" to "csv",
        MIME_TSV to "tsv",
        MIME_TXT to "txt",
        "text/markdown" to "md",
        MIME_HTML to "html",
        MIME_EPUB to "epub",
        MIME_SVG to "svg",
        MIME_PNG to "png",
        "image/jpeg" to "jpg",
        "image/webp" to "webp",
        "image/gif" to "gif",
    )

    fun mimeTypeForExtension(ext: String): String =
        EXTENSION_TO_MIME[ext.trim().lowercase().removePrefix(".")] ?: MIME_TXT

    fun extensionForMimeType(mimeType: String?): String? {
        val normalized = mimeType?.substringBefore(';')?.trim()?.lowercase() ?: return null
        return MIME_TO_EXTENSION[normalized]
    }

    /**
     * Resolves a safe lowercase extension for a working copy or staged file from [displayName]
     * first, then [mimeType], so extensionless SAF names (e.g. from cloud providers) never fall
     * back to `.odt` when opening `.xlsx`/`.docx`/`.pptx`/`.xls`/`.doc`/`.ppt` documents.
     */
    fun resolveExtension(displayName: String, mimeType: String?, fallback: String = "odt"): String {
        val rawName = displayName.trim()
        val dotIdx = rawName.lastIndexOf('.')
        if (dotIdx in 1 until rawName.lastIndex) {
            val candidate = rawName.substring(dotIdx + 1).lowercase()
            if (candidate.length in 2..8 && candidate.all { it.isLetterOrDigit() }) {
                return candidate
            }
        }
        return extensionForMimeType(mimeType) ?: fallback
    }
}
