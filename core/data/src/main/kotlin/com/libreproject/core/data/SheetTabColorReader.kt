package com.libreproject.core.data

import com.libreproject.core.common.HexColor
import com.libreproject.core.common.XmlText.byLocalName
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.roundToLong

/** Reads the tab colors of a spreadsheet file, which the engine does not report. */
internal object SheetTabColorReader {
    private val RGB = Regex("#[0-9A-Fa-f]{6}")

    /** Sheet name to `#RRGGBB`, without the sheets that have no color; `null` when the file cannot tell. */
    fun read(file: File): Map<String, String>? = runCatching {
        when (file.extension.lowercase()) {
            "ods", "ots" -> ZipFile(file).use(::readOds)
            in XlsxSheets.EXTENSIONS -> ZipFile(file).use(::readXlsx)
            else -> null
        }
    }.getOrNull()

    private fun readOds(zip: ZipFile): Map<String, String>? {
        val colorOfStyle = HashMap<String, String>()
        val colorOfSheet = LinkedHashMap<String, String>()
        var style: String? = null
        val hasContent = zip.forEachElementOf("content.xml") { element, attributes ->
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
            // The styles come before the sheets that use them, and the sheets are what takes long.
            element != "table" || colorOfStyle.isNotEmpty()
        }
        return colorOfSheet.takeIf { hasContent }
    }

    private fun readXlsx(zip: ZipFile): Map<String, String>? {
        val workbook = XlsxSheets.read(zip) ?: return null
        val themeColors by lazy { workbook.themePath?.let { readThemeColors(zip, it) }.orEmpty() }
        val colorOfSheet = LinkedHashMap<String, String>()
        for ((name, path) in workbook.sheets) {
            zip.forEachElementOf(path ?: continue) { element, attributes ->
                if (element == "tabColor") {
                    val rgb = attributes.byLocalName("rgb")?.let { "#" + it.takeLast(6) }
                        ?: attributes.byLocalName("theme")?.toIntOrNull()?.let(themeColors::getOrNull)
                    val tint = attributes.byLocalName("tint")?.toDoubleOrNull() ?: 0.0
                    // A palette index, as old files have, is not worth a table of its own.
                    if (rgb != null && RGB.matches(rgb)) colorOfSheet[name] = tinted(rgb, tint)
                }
                element in BEFORE_TAB_COLOR
            }
        }
        return colorOfSheet
    }

    /** The colors of the theme in the order `theme="n"` counts them: light and dark change places. */
    private fun readThemeColors(zip: ZipFile, path: String): List<String> {
        val inFile = ArrayList<String>()
        var isInScheme = false
        zip.forEachElementOf(path) { element, attributes ->
            when {
                element == "clrScheme" -> isInScheme = true
                isInScheme && element == "srgbClr" -> inFile += "#" + attributes.byLocalName("val").orEmpty()
                isInScheme && element == "sysClr" -> inFile += "#" + attributes.byLocalName("lastClr").orEmpty()
            }
            inFile.size < THEME_COLORS
        }
        if (inFile.size < THEME_COLORS) return emptyList()
        return listOf(inFile[1], inFile[0], inFile[3], inFile[2]) + inFile.drop(4)
    }

    /** [tint] lightens (up to 1) or darkens (down to -1) by the lightness of the color, as Excel defines it. */
    private fun tinted(rgb: String, tint: Double): String {
        val value = HexColor.parseRgbLong(rgb)
        val channels = listOf(value shr 16 and 0xFF, value shr 8 and 0xFF, value and 0xFF).map { it / 255.0 }
        val lightness = (channels.max() + channels.min()) / 2
        val amount = tint.coerceIn(-1.0, 1.0)
        val target = if (amount < 0) lightness * (1 + amount) else lightness * (1 - amount) + amount
        // Hue and saturation stay when the distances from the lightness scale with the room around it.
        val room = minOf(lightness, 1 - lightness)
        val scale = if (room > 0) minOf(target, 1 - target) / room else 0.0
        val (red, green, blue) = channels.map { ((target + (it - lightness) * scale) * 255).roundToLong().coerceIn(0L, 255L) }
        return HexColor.formatRgbHex((red shl 16) or (green shl 8) or blue)
    }

    /** The tab color is at the start of a sheet; anything else means that there is none. */
    private val BEFORE_TAB_COLOR = setOf("worksheet", "chartsheet", "dialogsheet", "macrosheet", "sheetPr")

    /** Two dark and two light ones, then six accents. */
    private const val THEME_COLORS = 10
}
