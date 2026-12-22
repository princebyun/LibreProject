package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import java.io.File

/** Reads the StarMath markup a formula document (`.odf`) stores next to its MathML. */
internal object OdfFormulaParser {

    // Matched as text: older files declare a DOCTYPE, which the shared DOM parser refuses.
    private val STARMATH_ANNOTATION =
        Regex("""<(?:[\w.-]+:)?annotation\b[^>]*\bencoding="StarMath[^"]*"[^>]*>([^<]*)<""")

    /** `null` when [file] is no ODF package or holds no StarMath markup (e.g. plain MathML). */
    fun read(file: File): String? = runCatching {
        val content = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { it == "content.xml" }
            .values.firstOrNull() ?: return null
        STARMATH_ANNOTATION.find(content.toString(Charsets.UTF_8))?.let { XmlText.unescape(it.groupValues[1]) }
    }.getOrNull()
}
