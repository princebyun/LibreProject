package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.roundToLong

/**
 * Pure mathematical converter between LibreOffice Twips (1/1440 inch) and screen pixels.
 * `zoomMilli = 1000` represents 100% scale at the target DPI.
 */
object TwipConverter {

    const val DEFAULT_BASE_DPI: Float = 96f
    const val ZOOM_100_MILLI: Int = 1000

    fun twipToPx(twip: Twip, dpi: Float = DEFAULT_BASE_DPI, zoomMilli: Int = ZOOM_100_MILLI): Float {
        require(dpi > 0f) { "dpi must be positive" }
        require(zoomMilli > 0) { "zoomMilli must be positive" }
        val scale = zoomMilli / 1000.0
        return ((twip.value / Twip.TWIPS_PER_INCH) * dpi * scale).toFloat()
    }

    fun pxToTwip(px: Float, dpi: Float = DEFAULT_BASE_DPI, zoomMilli: Int = ZOOM_100_MILLI): Twip =
        pxToTwip(px.toDouble(), dpi = dpi, zoomMilli = zoomMilli)

    fun pxToTwip(px: Double, dpi: Float = DEFAULT_BASE_DPI, zoomMilli: Int = ZOOM_100_MILLI): Twip {
        require(dpi > 0f) { "dpi must be positive" }
        require(zoomMilli > 0) { "zoomMilli must be positive" }
        val scale = zoomMilli / 1000.0
        val twips = (px / (dpi.toDouble() * scale)) * Twip.TWIPS_PER_INCH
        return Twip(twips.roundToLong())
    }

    fun pixelSizeToTwipSpan(pixelSpan: Int, dpi: Float = DEFAULT_BASE_DPI, zoomMilli: Int = ZOOM_100_MILLI): Twip {
        return pxToTwip(pixelSpan.toFloat(), dpi = dpi, zoomMilli = zoomMilli)
    }

    fun pxRectToTwipRect(
        leftPx: Float,
        topPx: Float,
        widthPx: Float,
        heightPx: Float,
        dpi: Float = DEFAULT_BASE_DPI,
        zoomMilli: Int = ZOOM_100_MILLI,
    ): TwipRect = TwipRect(
        x = pxToTwip(leftPx, dpi, zoomMilli),
        y = pxToTwip(topPx, dpi, zoomMilli),
        width = pxToTwip(widthPx.coerceAtLeast(0f), dpi, zoomMilli),
        height = pxToTwip(heightPx.coerceAtLeast(0f), dpi, zoomMilli),
    )

    fun inferDocumentFamily(fileName: String, mimeType: String?): DocumentFamily {
        return familyForExtension(fileName.substringAfterLast('.', "")) ?: when {
            mimeType.isNullOrBlank() -> DocumentFamily.WRITER
            mimeType.contains("spreadsheet", ignoreCase = true) ||
                mimeType.contains("excel", ignoreCase = true) ||
                mimeType.contains("csv", ignoreCase = true) -> DocumentFamily.CALC
            mimeType.contains("presentation", ignoreCase = true) ||
                mimeType.contains("powerpoint", ignoreCase = true) -> DocumentFamily.IMPRESS
            mimeType.contains("graphics", ignoreCase = true) ||
                mimeType.contains("pdf", ignoreCase = true) -> DocumentFamily.DRAW
            mimeType.contains("formula", ignoreCase = true) -> DocumentFamily.MATH
            mimeType.contains("database", ignoreCase = true) -> DocumentFamily.BASE
            else -> DocumentFamily.WRITER
        }
    }

    /** The application that opens files ending in [extension]; `null` when none does. */
    fun familyForExtension(extension: String): DocumentFamily? =
        when (extension.lowercase()) {
            "odt", "ott", "doc", "docx", "rtf", "txt", "md", "html", "htm", "epub" -> DocumentFamily.WRITER
            "ods", "ots", "xls", "xlsx", "csv", "tsv" -> DocumentFamily.CALC
            "odp", "otp", "ppt", "pptx" -> DocumentFamily.IMPRESS
            "odg", "otg", "svg", "pdf", "vsdx" -> DocumentFamily.DRAW
            "odf", "mml" -> DocumentFamily.MATH
            "odb" -> DocumentFamily.BASE
            else -> null
        }
}
