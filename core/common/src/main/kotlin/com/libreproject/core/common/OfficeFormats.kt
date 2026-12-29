package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily
import java.text.Normalizer

/**
 * Bidirectional extension ↔ MIME ↔ [DocumentFamily] single source of truth across OpenDocument,
 * Microsoft Office (OOXML & legacy binary), and exchange formats supported by LibreOfficeKit (#56).
 */
object OfficeFormats {

    /**
     * [raw] reduced to a plain file name that cannot leave the folder it is joined to: NFC-normalized,
     * last `/` or `\\` segment, no control characters, not `.` or `..`. `null` when nothing usable remains.
     */
    fun safeLeafName(raw: String?): String? = raw
        ?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.filterNot { it.isISOControl() }
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != "." && it != ".." }

    /**
     * Normalizes (NFC) and sanitizes a user-typed document title without truncating dots inside
     * names like `"2026.04 Report"` or `"Spec.v2"`: strips ONLY a trailing known office extension (#36).
     */
    fun sanitizeDocumentBaseName(raw: String?, fallback: String = "document"): String {
        val normalized = raw?.let { Normalizer.normalize(it, Normalizer.Form.NFC) }?.trim().orEmpty()
        val withoutKnownExt = stripKnownOfficeExtension(normalized)
        val cleaned = withoutKnownExt
            .replace(INVALID_FILENAME_CHARS, "_")
            .trim()
            .trimStart('.')
            .trimEnd('.', ' ')
        return cleaned.take(120).ifBlank { fallback }
    }

    /** Strips a trailing `.ext` ONLY when `ext` is a known office/document extension (#36). */
    fun stripKnownOfficeExtension(name: String): String {
        val trimmed = name.trim()
        val dot = trimmed.lastIndexOf('.')
        if (dot <= 0 || dot >= trimmed.lastIndex) return trimmed
        val ext = trimmed.substring(dot + 1).lowercase()
        return if (ext in KNOWN_DOCUMENT_EXTENSIONS) trimmed.substring(0, dot) else trimmed
    }

    private val INVALID_FILENAME_CHARS = Regex("""[\\/:*?"<>|\p{Cntrl}]+""")

    const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    const val MIME_DOCM = "application/vnd.ms-word.document.macroEnabled.12"
    const val MIME_DOTX = "application/vnd.openxmlformats-officedocument.wordprocessingml.template"
    const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val MIME_XLSM = "application/vnd.ms-excel.sheet.macroEnabled.12"
    const val MIME_XLSB = "application/vnd.ms-excel.sheet.binary.macroEnabled.12"
    const val MIME_XLTX = "application/vnd.openxmlformats-officedocument.spreadsheetml.template"
    const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    const val MIME_PPTM = "application/vnd.ms-powerpoint.presentation.macroEnabled.12"
    const val MIME_PPSX = "application/vnd.openxmlformats-officedocument.presentationml.slideshow"
    const val MIME_PPSM = "application/vnd.ms-powerpoint.slideshow.macroEnabled.12"
    const val MIME_POTX = "application/vnd.openxmlformats-officedocument.presentationml.template"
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

    private val EXTENSION_TO_FAMILY: Map<String, DocumentFamily> = mapOf(
        "odt" to DocumentFamily.WRITER,
        "ott" to DocumentFamily.WRITER,
        "doc" to DocumentFamily.WRITER,
        "docx" to DocumentFamily.WRITER,
        "docm" to DocumentFamily.WRITER,
        "dotx" to DocumentFamily.WRITER,
        "rtf" to DocumentFamily.WRITER,
        "txt" to DocumentFamily.WRITER,
        "md" to DocumentFamily.WRITER,
        "html" to DocumentFamily.WRITER,
        "htm" to DocumentFamily.WRITER,
        "epub" to DocumentFamily.WRITER,
        "ods" to DocumentFamily.CALC,
        "ots" to DocumentFamily.CALC,
        "xls" to DocumentFamily.CALC,
        "xlsx" to DocumentFamily.CALC,
        "xlsm" to DocumentFamily.CALC,
        "xlsb" to DocumentFamily.CALC,
        "xltx" to DocumentFamily.CALC,
        "csv" to DocumentFamily.CALC,
        "tsv" to DocumentFamily.CALC,
        "odp" to DocumentFamily.IMPRESS,
        "otp" to DocumentFamily.IMPRESS,
        "ppt" to DocumentFamily.IMPRESS,
        "pptx" to DocumentFamily.IMPRESS,
        "pptm" to DocumentFamily.IMPRESS,
        "ppsx" to DocumentFamily.IMPRESS,
        "ppsm" to DocumentFamily.IMPRESS,
        "potx" to DocumentFamily.IMPRESS,
        "odg" to DocumentFamily.DRAW,
        "otg" to DocumentFamily.DRAW,
        "svg" to DocumentFamily.DRAW,
        "pdf" to DocumentFamily.DRAW,
        "vsdx" to DocumentFamily.DRAW,
        "odf" to DocumentFamily.MATH,
        "mml" to DocumentFamily.MATH,
        "odb" to DocumentFamily.BASE,
    )

    val KNOWN_DOCUMENT_EXTENSIONS: Set<String> = EXTENSION_TO_FAMILY.keys

    fun familyForExtension(extension: String): DocumentFamily? =
        EXTENSION_TO_FAMILY[extension.trim().lowercase().removePrefix(".")]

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
        "docm" to MIME_DOCM,
        "dotx" to MIME_DOTX,
        "xlsx" to MIME_XLSX,
        "xlsm" to MIME_XLSM,
        "xlsb" to MIME_XLSB,
        "xltx" to MIME_XLTX,
        "pptx" to MIME_PPTX,
        "pptm" to MIME_PPTM,
        "ppsx" to MIME_PPSX,
        "ppsm" to MIME_PPSM,
        "potx" to MIME_POTX,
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
        MIME_DOCM to "docm",
        MIME_DOTX to "dotx",
        MIME_XLSX to "xlsx",
        MIME_XLSM to "xlsm",
        MIME_XLSB to "xlsb",
        MIME_XLTX to "xltx",
        MIME_PPTX to "pptx",
        MIME_PPTM to "pptm",
        MIME_PPSX to "ppsx",
        MIME_PPSM to "ppsm",
        MIME_POTX to "potx",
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
    ).mapKeys { it.key.lowercase() }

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
