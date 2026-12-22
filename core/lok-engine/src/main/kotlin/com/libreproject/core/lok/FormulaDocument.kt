package com.libreproject.core.lok

import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import java.io.File

/**
 * A standalone formula document (`.odf`), kept by the app because the engine cannot: LibreOfficeKit
 * has no document type for Math, so it paints no tiles for one and refuses every `saveAs`
 * (`init.cxx`, `getDocumentType` and `doc_saveAs`).
 *
 * A formula *inside* a Writer document works like any other object. [writeView] therefore wraps the
 * formula in a one-page `.odt` for the engine to paint and export, and [writeTo] writes the `.odf`
 * itself. Immutable: [withMarkup] returns the changed document.
 */
internal class FormulaDocument private constructor(
    private val entries: List<OdfPackage.Entry>,
    /** The StarMath text, or `null` when the file only holds MathML. */
    val markup: String?,
    private val markupEncoding: String,
) {

    /**
     * This document with its formula replaced by [newMarkup]; the same document when nothing changes,
     * so an untouched formula keeps its MathML. LibreOffice reads the StarMath annotation. The MathML
     * next to it, for other programs, is only the markup as text: the app cannot convert it.
     */
    fun withMarkup(newMarkup: String): FormulaDocument {
        if (newMarkup == markup) return this
        val text = XmlText.escapeText(newMarkup.filter(::isXmlChar))
        val content = """<?xml version="1.0" encoding="UTF-8"?>""" + "\n" +
            """<math xmlns="http://www.w3.org/1998/Math/MathML" display="block"><semantics><mtext>$text</mtext>""" +
            """<annotation encoding="${XmlText.escapeAttr(markupEncoding)}">$text</annotation></semantics></math>"""
        val changed = entries.filterNot { it.name == SIGNATURES || it.name.startsWith(THUMBNAILS) }.map { entry ->
            when (entry.name) {
                CONTENT -> OdfPackage.Entry(CONTENT, content.toByteArray())
                OdfPackage.MANIFEST_ENTRY -> OdfPackage.Entry(
                    entry.name,
                    THUMBNAIL_MANIFEST_ENTRY.replace(entry.bytes.toString(Charsets.UTF_8), "").toByteArray(),
                )
                else -> entry
            }
        }
        return FormulaDocument(changed, newMarkup, markupEncoding)
    }

    /** Writes the `.odf` itself, replacing [target] atomically. */
    fun writeTo(target: File) = OdfPackage.writeEntriesAtomically(target, entries)

    /** Writes a one-page Writer document showing the formula in its own size, centered. */
    fun writeView(target: File) {
        // Without a preview image and frame size the engine loads the formula and measures it.
        val formula = entries.filter { it.name == CONTENT || it.name == SETTINGS }
            .map { OdfPackage.Entry("$VIEW_OBJECT/${it.name}", it.bytes) }
        val files = listOf(
            OdfPackage.Entry(CONTENT, VIEW_CONTENT.toByteArray()),
            OdfPackage.Entry("styles.xml", VIEW_STYLES.toByteArray()),
        ) + formula
        // The object's own media type is what makes the engine load it as a formula.
        val manifest = OdfPackage.buildManifest(OdfFormats.MIME_ODT, files.map { it.name }).replace(
            "</manifest:manifest>",
            """ <manifest:file-entry manifest:full-path="$VIEW_OBJECT/" manifest:version="1.3" """ +
                """manifest:media-type="${OdfFormats.MIME_ODF}"/>""" + "\n</manifest:manifest>",
        )
        OdfPackage.write(target, OdfFormats.MIME_ODT, files + OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray()))
    }

    companion object {
        private const val CONTENT = "content.xml"
        private const val SETTINGS = "settings.xml"
        private const val SIGNATURES = "META-INF/documentsignatures.xml"
        private const val THUMBNAILS = "Thumbnails/"
        private const val VIEW_OBJECT = "Formula"
        private const val DEFAULT_ENCODING = "StarMath 5.0"

        private val THUMBNAIL_MANIFEST_ENTRY =
            Regex("""\s*<manifest:file-entry\b[^>]*manifest:full-path="Thumbnails/[^>]*/>""")

        /** The first element of an XML file; the prolog and a DOCTYPE start with `<?` or `<!`. */
        private val ROOT_ELEMENT = Regex("""<(?:[\w.-]+:)?([\w.-]+)""")

        // Matched as text: older files declare a DOCTYPE, which the shared DOM parser refuses.
        private val STARMATH_ANNOTATION =
            Regex("""<(?:[\w.-]+:)?annotation\b[^>]*\bencoding="(StarMath[^"]*)"[^>]*>([^<]*)<""")

        /** `null` when [file] is no readable formula package (another format, or encrypted by another program). */
        fun read(file: File): FormulaDocument? = runCatching {
            val entries = OdfPackage.readEntries(file)
            val content = entries.firstOrNull { it.name == CONTENT }?.bytes?.toString(Charsets.UTF_8) ?: return null
            if (ROOT_ELEMENT.find(content)?.groupValues?.get(1) != "math") return null
            val annotation = STARMATH_ANNOTATION.find(content)
            FormulaDocument(
                entries = entries,
                markup = annotation?.let { XmlText.unescape(it.groupValues[2]) },
                markupEncoding = annotation?.groupValues?.get(1) ?: DEFAULT_ENCODING,
            )
        }.getOrNull()

        /** XML 1.0 has no way to write other control characters: one of them makes the file unreadable. */
        private fun isXmlChar(char: Char): Boolean = char >= ' ' && char < '\uFFFE' || char == '\t' || char == '\n' || char == '\r'

        private const val VIEW_NAMESPACES =
            """xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" """ +
                """xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0" """ +
                """xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" """ +
                """xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" """ +
                """xmlns:fo="urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0" """ +
                """xmlns:xlink="http://www.w3.org/1999/xlink" office:version="1.3""""

        // Anchored to the paragraph, not as a character: Writer scales such a frame down in
        // proportion when the formula is larger than the page.
        private const val VIEW_CONTENT =
            """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $VIEW_NAMESPACES><office:automatic-styles>""" +
                """<style:style style:name="fr1" style:family="graphic"><style:graphic-properties """ +
                """fo:margin="0cm" fo:padding="0cm" fo:border="none" style:wrap="none" """ +
                """style:horizontal-pos="center" style:horizontal-rel="page-content" """ +
                """style:vertical-pos="middle" style:vertical-rel="page-content"/></style:style>""" +
                """</office:automatic-styles><office:body><office:text><text:p>""" +
                """<draw:frame draw:style-name="fr1" draw:name="Formula" text:anchor-type="paragraph" draw:z-index="0">""" +
                """<draw:object xlink:href="./$VIEW_OBJECT" xlink:type="simple" xlink:show="embed" xlink:actuate="onLoad"/>""" +
                """</draw:frame></text:p></office:text></office:body></office:document-content>"""

        /** A5 landscape: as wide as an A4 page, without the empty lower half. */
        private const val VIEW_STYLES =
            """<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles $VIEW_NAMESPACES><office:automatic-styles><style:page-layout style:name="pm1">""" +
                """<style:page-layout-properties fo:page-width="21cm" fo:page-height="14.8cm" """ +
                """style:print-orientation="landscape" fo:margin="1cm"/></style:page-layout></office:automatic-styles>""" +
                """<office:master-styles><style:master-page style:name="Standard" style:page-layout-name="pm1"/>""" +
                """</office:master-styles></office:document-styles>"""
    }
}
