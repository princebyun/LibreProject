package com.libreproject.core.model

/** Preferred default format family when creating new documents or editable copies. */
enum class DocumentFormatPreference {
    /** Microsoft Office Open XML (.docx / .xlsx / .pptx) for maximum cross-suite compatibility. */
    OFFICE_OPEN_XML,
    /** OpenDocument Format (.odt / .ods / .odp) — LibreOffice native standard. */
    OPEN_DOCUMENT,
}

/**
 * Document save-as and export formats aligned with upstream LibreOfficeKit's `desktop/source/lib/init.cxx`
 * extension maps (`aWriterExtensionMap`, `aCalcExtensionMap`, `aImpressExtensionMap`, `aDrawExtensionMap`).
 */
enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val lokFilterFormat: String,
    /** `true` when the saved file can be reopened and edited directly in LibreProject ("Save As"). */
    val isEditableDocument: Boolean = true,
    /**
     * `true` when this format keeps the whole document (all sheets, formulas, formatting, images) so
     * Save As may close the current session and switch to the new file. Lossy text formats (TXT, CSV)
     * stay `false` so Save As writes a copy while keeping the current document and its recovery data.
     */
    val preservesFullDocument: Boolean = isEditableDocument,
) {
    // Writer
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx", true),
    ODT("odt", "application/vnd.oasis.opendocument.text", "odt", true),
    DOC("doc", "application/msword", "doc", true),
    RTF("rtf", "application/rtf", "rtf", true),
    TXT("txt", "text/plain", "txt", isEditableDocument = true, preservesFullDocument = false),
    HTML("html", "text/html", "html", false),
    EPUB("epub", "application/epub+zip", "epub", false),
    MD("md", "text/markdown", "md", false),

    // Calc
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx", true),
    ODS("ods", "application/vnd.oasis.opendocument.spreadsheet", "ods", true),
    XLS("xls", "application/vnd.ms-excel", "xls", true),
    CSV("csv", "text/csv", "csv", isEditableDocument = true, preservesFullDocument = false),

    // Impress
    PPTX("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx", true),
    ODP("odp", "application/vnd.oasis.opendocument.presentation", "odp", true),
    PPT("ppt", "application/vnd.ms-powerpoint", "ppt", true),

    // Draw & Math
    ODG("odg", "application/vnd.oasis.opendocument.graphics", "odg", true),
    SVG("svg", "image/svg+xml", "svg", false),
    PNG("png", "image/png", "png", false),
    ODF("odf", "application/vnd.oasis.opendocument.formula", "odf", true),

    // Universal distribution
    PDF("pdf", "application/pdf", "pdf", false);

    fun suggestedFileName(currentDisplayName: String): String {
        val base = currentDisplayName.trim()
            .substringBeforeLast('.', currentDisplayName.trim())
            .ifBlank { "document" }
        return "$base.$extension"
    }

    companion object {
        fun fromExtension(rawExt: String?): ExportFormat? {
            val normalized = rawExt?.trim()?.lowercase()?.removePrefix(".") ?: return null
            return entries.firstOrNull { it.extension == normalized }
        }

        fun supportedFor(family: DocumentFamily): List<ExportFormat> = when (family) {
            DocumentFamily.WRITER -> listOf(DOCX, ODT, DOC, RTF, TXT, HTML, EPUB, MD, PDF)
            DocumentFamily.CALC -> listOf(XLSX, ODS, XLS, CSV, HTML, PDF)
            DocumentFamily.IMPRESS -> listOf(PPTX, ODP, PPT, PDF)
            DocumentFamily.DRAW -> listOf(ODG, SVG, PNG, PDF)
            DocumentFamily.MATH -> listOf(ODF, PDF)
            DocumentFamily.BASE -> listOf(PDF)
        }

        /** Editable "Save As" formats supported for [family] (switches active editor to saved file). */
        fun saveAsFormatsFor(family: DocumentFamily): List<ExportFormat> =
            supportedFor(family).filter { it.isEditableDocument }

        /** Non-editable distribution/export formats for [family] (PDF, HTML, EPUB, Markdown, SVG, PNG). */
        fun exportOnlyFormatsFor(family: DocumentFamily): List<ExportFormat> =
            supportedFor(family).filterNot { it.isEditableDocument }

        /** Formats available when creating a brand-new blank document of [family]. */
        fun creatableFormatsFor(family: DocumentFamily): List<ExportFormat> = when (family) {
            DocumentFamily.WRITER -> listOf(DOCX, ODT)
            DocumentFamily.CALC -> listOf(XLSX, ODS)
            DocumentFamily.IMPRESS -> listOf(PPTX, ODP)
            DocumentFamily.DRAW -> listOf(ODG)
            DocumentFamily.MATH -> listOf(ODF)
            DocumentFamily.BASE -> emptyList()
        }

        /** Default blank-document creation format honoring the user's [preference]. */
        fun defaultCreateFormatFor(
            family: DocumentFamily,
            preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
        ): ExportFormat = when (family) {
            DocumentFamily.WRITER -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) DOCX else ODT
            DocumentFamily.CALC -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) XLSX else ODS
            DocumentFamily.IMPRESS -> if (preference == DocumentFormatPreference.OFFICE_OPEN_XML) PPTX else ODP
            DocumentFamily.DRAW -> ODG
            DocumentFamily.MATH -> ODF
            DocumentFamily.BASE -> ODT
        }

        /**
         * Preferred writable format when creating an editable copy of a read-only file.
         * Preserves the source document's editable format (e.g. `.xlsx` stays `.xlsx`, `.pptx` stays `.pptx`)
         * when supported for [family], otherwise falls back to [defaultCreateFormatFor].
         */
        fun editableCopyFor(
            family: DocumentFamily,
            currentDisplayName: String? = null,
            preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
        ): ExportFormat {
            val existingExt = currentDisplayName?.substringAfterLast('.', "")?.lowercase()
            val matched = fromExtension(existingExt)
            if (matched != null && matched.isEditableDocument && matched in supportedFor(family)) {
                return matched
            }
            return defaultCreateFormatFor(family, preference)
        }
    }
}
