package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.XmlText.byLocalName
import com.libreproject.core.common.ZipReadLimits
import java.io.File

/** Reads the tab colors of a spreadsheet file, which the engine does not report. */
internal object SheetTabColorReader {
    private val RGB = Regex("#[0-9A-Fa-f]{6}")

    /** Sheet name to `#RRGGBB`, without the sheets that have no color; `null` when the file cannot tell. */
    fun read(file: File): Map<String, String>? = runCatching {
        when (file.extension.lowercase()) {
            "ods", "ots" -> readOds(file)
            in XlsxSheets.EXTENSIONS -> readXlsx(file)
            else -> null
        }
    }.getOrNull()

    private fun readOds(file: File): Map<String, String>? {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { it == "content.xml" }
        val content = entries["content.xml"] ?: return null
        val colorOfStyle = HashMap<String, String>()
        val colorOfSheet = LinkedHashMap<String, String>()
        var style: String? = null
        // The styles come before the sheets that use them.
        XmlText.forEachElement(content) { element, attributes ->
            when (element) {
                "style" -> style = attributes.byLocalName("name")
                "table-properties" -> {
                    val color = attributes.byLocalName("tab-color")?.takeIf(RGB::matches)
                    val name = style
                    if (color != null && name != null) colorOfStyle[name] = color.uppercase()
                }
                "table" -> {
                    val color = colorOfStyle[attributes.byLocalName("style-name")]
                    val name = attributes.byLocalName("name")
                    if (color != null && name != null) colorOfSheet[name] = color
                }
            }
        }
        return colorOfSheet
    }

    private fun readXlsx(file: File): Map<String, String>? {
        val colorOfSheet = LinkedHashMap<String, String>()
        for ((name, sheetXml) in XlsxSheets.read(file) ?: return null) {
            // Theme and palette colors would need the workbook's theme; the engine writes `rgb`.
            XmlText.forEachElement(sheetXml ?: continue) { element, attributes ->
                if (element == "tabColor") {
                    val color = "#" + attributes.byLocalName("rgb").orEmpty().takeLast(6)
                    if (RGB.matches(color)) colorOfSheet[name] = color.uppercase()
                }
            }
        }
        return colorOfSheet
    }
}
