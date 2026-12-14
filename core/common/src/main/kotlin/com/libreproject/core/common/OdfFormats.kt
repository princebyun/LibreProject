package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily

/** Single source of truth for OpenDocument MIME types and file extensions. */
object OdfFormats {
    const val MIME_ODT = "application/vnd.oasis.opendocument.text"
    const val MIME_ODS = "application/vnd.oasis.opendocument.spreadsheet"
    const val MIME_ODP = "application/vnd.oasis.opendocument.presentation"
    const val MIME_ODG = "application/vnd.oasis.opendocument.graphics"
    const val MIME_ODF = "application/vnd.oasis.opendocument.formula"
    const val MIME_ODB = "application/vnd.oasis.opendocument.database"

    const val MIME_OTT = "application/vnd.oasis.opendocument.text-template"
    const val MIME_OTS = "application/vnd.oasis.opendocument.spreadsheet-template"
    const val MIME_OTP = "application/vnd.oasis.opendocument.presentation-template"

    val OPEN_DOCUMENT_EXTENSIONS: Set<String> = setOf(
        "odt", "ods", "odp", "odg", "odf", "odm", "ott", "ots", "otp", "otg",
    )

    fun extensionAndMimeFor(family: DocumentFamily): Pair<String, String> = when (family) {
        DocumentFamily.WRITER -> "odt" to MIME_ODT
        DocumentFamily.CALC -> "ods" to MIME_ODS
        DocumentFamily.IMPRESS -> "odp" to MIME_ODP
        DocumentFamily.DRAW -> "odg" to MIME_ODG
        DocumentFamily.MATH -> "odf" to MIME_ODF
        DocumentFamily.BASE -> "odb" to MIME_ODB
    }
}
