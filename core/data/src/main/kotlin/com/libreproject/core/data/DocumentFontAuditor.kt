package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import org.w3c.dom.Element
import java.io.File

/**
 * Inspects font families declared in ODF (`style:font-face`) or OOXML (`word/fontTable.xml`)
 * documents against bundled, Android system, and Custom Font Vault families so the editor can
 * show a non-intrusive font-substitution notice when desktop-only fonts are missing (G15).
 */
internal object DocumentFontAuditor {

    /**
     * Returns up to 5 referenced font family names that are not known to be available locally
     * (Android system fonts, bundled metric-compatible LibreOffice fonts, or [customFontFamilies]).
     */
    fun findMissingFonts(
        workingFile: File,
        customFontFamilies: Collection<String>,
    ): List<String> {
        if (!workingFile.isFile || workingFile.length() == 0L) return emptyList()
        val ext = workingFile.extension.lowercase()
        val referenced = runCatching {
            when (ext) {
                "odt", "ods", "odp", "odg", "ott", "ots", "otp" -> readOdfFonts(workingFile)
                "docx", "docm", "dotx" -> readDocxFonts(workingFile)
                else -> emptySet()
            }
        }.getOrDefault(emptySet())
        if (referenced.isEmpty()) return emptyList()

        val available = buildSet {
            addAll(BUILTIN_AND_SYSTEM_FONTS)
            customFontFamilies.forEach { add(normalizeFontName(it)) }
        }
        return referenced
            .filter { normalizeFontName(it) !in available }
            .sorted()
            .take(5)
    }

    /** Only what a style uses: a document also declares fonts for scripts it has no text in. */
    private fun readOdfFonts(file: File): Set<String> {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
            name == "content.xml" || name == "styles.xml"
        }
        val families = HashMap<String, String>()
        val used = LinkedHashSet<String>()
        for (bytes in entries.values) {
            val doc = XmlText.parseDocument(bytes)
            val faces = doc.getElementsByTagNameNS("*", "font-face")
            for (i in 0 until faces.length) {
                val face = faces.item(i) as? Element ?: continue
                val name = face.getAttributeNS(STYLE_NS, "name")
                val family = face.getAttributeNS(SVG_NS, "font-family").trim().trim('\'', '"')
                if (name.isNotBlank() && family.isNotBlank()) families[name] = family
            }
            val properties = doc.getElementsByTagNameNS(STYLE_NS, "text-properties")
            for (i in 0 until properties.length) {
                val element = properties.item(i) as? Element ?: continue
                used += element.getAttributeNS(STYLE_NS, "font-name")
                used += element.getAttributeNS(STYLE_NS, "font-name-asian")
            }
        }
        return used.filter { it.isNotBlank() }.mapTo(LinkedHashSet()) { families[it] ?: it }
    }

    private fun readDocxFonts(file: File): Set<String> {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
            name == "word/fontTable.xml"
        }
        val bytes = entries["word/fontTable.xml"] ?: return emptySet()
        val doc = XmlText.parseDocument(bytes)
        val nodes = doc.getElementsByTagNameNS("*", "font")
        val names = LinkedHashSet<String>()
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as? Element ?: continue
            val name = el.getAttributeNS("*", "name").ifBlank { el.getAttribute("w:name") }.trim()
            if (name.isNotBlank()) names += name
        }
        return names
    }

    private const val STYLE_NS = "urn:oasis:names:tc:opendocument:xmlns:style:1.0"
    private const val SVG_NS = "urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"

    private fun normalizeFontName(name: String): String =
        name.trim().trim('\'', '"').lowercase()

    // Fonts present via Android system fonts, bundled LibreOffice fonts, or configured fontconfig aliases.
    private val BUILTIN_AND_SYSTEM_FONTS: Set<String> = setOf(
        "roboto", "noto sans", "noto serif", "noto sans cjk kr", "noto serif cjk kr",
        "noto sans kr", "noto serif kr", "droid sans", "droid serif", "droid sans mono",
        "liberation sans", "liberation serif", "liberation mono",
        "carlito", "caladea", "gentium basic", "gentium book basic", "opensymbol", "dejavu sans", "dejavu serif",
        "calibri", "cambria", "arial", "times new roman", "courier new",
        "malgun gothic", "맑은 고딕", "nanumgothic", "나눔고딕", "gulim", "굴림", "dotum", "돋움", "batang", "바탕",
        "sans-serif", "serif", "monospace", "symbol", "wingdings", "cambria math",
        // What LibreOffice writes for Asian text into documents that have none.
        "noto sans cjk sc", "noto serif cjk sc", "nsimsun", "simsun", "microsoft yahei",
    )
}
