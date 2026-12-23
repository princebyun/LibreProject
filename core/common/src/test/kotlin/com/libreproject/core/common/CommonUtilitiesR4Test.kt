package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

class CommonUtilitiesR4Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun xmlText_escapesUnescapesNamedAndNumericEntitiesAndBlocksXxe() {
        val raw = """A & B < "C" > 'D'"""
        val escapedAttr = XmlText.escapeAttr(raw)
        assertEquals("A &amp; B &lt; &quot;C&quot; &gt; 'D'", escapedAttr)
        assertEquals(raw, XmlText.unescape(escapedAttr))
        // Numeric decimal/hex entities and double-escaped ampersand ordering
        assertEquals("a < b &amp; c A B", XmlText.unescape("a &#60; b &amp;amp; c &#x41; &#66;"))

        val xxeXml = """
            <?xml version="1.0"?>
            <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <root>&xxe;</root>
        """.trimIndent()
        val parsed = runCatching { XmlText.parseDocument(xxeXml.toByteArray(Charsets.UTF_8)) }
        assertTrue("XXE DOCTYPE declaration must be rejected", parsed.isFailure)
    }

    @Test
    fun atomicFiles_writeAtomicallyPreservesOriginalOnFailureAndCleansTemp() {
        val target = File(tempFolder.root, "doc.txt").apply { writeText("original") }

        val failed = runCatching {
            AtomicFiles.writeAtomically(target) { fos ->
                fos.write("partial".toByteArray())
                throw IOException("Simulated disk write failure")
            }
        }
        assertTrue(failed.isFailure)
        assertEquals("original", target.readText())
        assertEquals(
            "No stray sibling temp files should remain after failed write",
            listOf("doc.txt"),
            tempFolder.root.list()?.toList(),
        )

        AtomicFiles.writeAtomically(target) { fos -> fos.write("updated".toByteArray()) }
        assertEquals("updated", target.readText())

        val copyDest = File(tempFolder.root, "copy.txt")
        val copied = AtomicFiles.copyFileAtomically(target, copyDest)
        assertEquals(7L, copied)
        assertEquals("updated", copyDest.readText())

        val streamDest = File(tempFolder.root, "stream.txt")
        val streamed = AtomicFiles.copyStreamWithSync(ByteArrayInputStream("streamed".toByteArray()), streamDest)
        assertEquals(8L, streamed)
        assertEquals("streamed", streamDest.readText())
    }

    @Test
    fun odfFormats_andHexColor_coverAllFamiliesAndEdgeInputs() {
        assertEquals("odt" to OdfFormats.MIME_ODT, OdfFormats.extensionAndMimeFor(DocumentFamily.WRITER))
        assertEquals("ods" to OdfFormats.MIME_ODS, OdfFormats.extensionAndMimeFor(DocumentFamily.CALC))
        assertEquals("odp" to OdfFormats.MIME_ODP, OdfFormats.extensionAndMimeFor(DocumentFamily.IMPRESS))
        assertEquals("odg" to OdfFormats.MIME_ODG, OdfFormats.extensionAndMimeFor(DocumentFamily.DRAW))
        assertEquals("odf" to OdfFormats.MIME_ODF, OdfFormats.extensionAndMimeFor(DocumentFamily.MATH))
        assertEquals("odb" to OdfFormats.MIME_ODB, OdfFormats.extensionAndMimeFor(DocumentFamily.BASE))
        assertTrue("odt" in OdfFormats.OPEN_DOCUMENT_EXTENSIONS)
        assertFalse("docx" in OdfFormats.OPEN_DOCUMENT_EXTENSIONS)

        assertEquals(0x1976D2L, HexColor.parseRgbLong("  #1976d2 "))
        assertEquals(0x112233L, HexColor.parseRgbLong("not-hex", defaultRgb = 0x112233L))
        assertEquals(0xFF1976D2.toInt(), HexColor.toOpaqueArgbInt("#1976D2"))
        assertEquals("#00AB12", HexColor.formatRgbHex(0x00AB12L))
        assertEquals("#000000", HexColor.formatRgbHex(0L))
        assertEquals(0x112233L, HexColor.parseRgbLong("", defaultRgb = 0x112233L))
        assertEquals(0x1565C0L, HexColor.parseRgbLong("0x1565c0"))
    }

    @Test
    fun officeFormats_resolvesBidirectionalMimesAndExtensionlessSafNames() {
        assertEquals(OfficeFormats.MIME_DOCX, OfficeFormats.mimeTypeForExtension("docx"))
        assertEquals(OfficeFormats.MIME_XLSX, OfficeFormats.mimeTypeForExtension(".XLSX"))
        assertEquals(OfficeFormats.MIME_PPT, OfficeFormats.mimeTypeForExtension("ppt"))
        assertEquals("xlsx", OfficeFormats.extensionForMimeType(OfficeFormats.MIME_XLSX))
        assertEquals("pptx", OfficeFormats.extensionForMimeType("${OfficeFormats.MIME_PPTX}; charset=utf-8"))
        assertEquals("doc", OfficeFormats.extensionForMimeType(OfficeFormats.MIME_DOC))

        // Extensionless SAF names must resolve via MIME type instead of defaulting to .odt.
        assertEquals("xlsx", OfficeFormats.resolveExtension("Q4_Budget", OfficeFormats.MIME_XLSX))
        assertEquals("docx", OfficeFormats.resolveExtension("MeetingNotes", OfficeFormats.MIME_DOCX))
        assertEquals("ppt", OfficeFormats.resolveExtension("LegacyDeck", OfficeFormats.MIME_PPT))
        // Explicit valid filename extension wins.
        assertEquals("pptx", OfficeFormats.resolveExtension("Pitch.pptx", OfficeFormats.MIME_PDF))
        // Unknown name and MIME falls back cleanly.
        assertEquals("odt", OfficeFormats.resolveExtension("NoExt", "application/octet-stream"))
    }

    @Test
    fun safeLeafName_keepsOnlyAPlainFileNameFromProviderSuppliedNames() {
        assertEquals("report.docx", OfficeFormats.safeLeafName("report.docx"))
        assertEquals("x.ttf", OfficeFormats.safeLeafName("../../../files/custom_fonts/x.ttf"))
        assertEquals("evil.odt", OfficeFormats.safeLeafName("..\\..\\evil.odt"))
        assertEquals("보고서.hwp", OfficeFormats.safeLeafName("  보고서.hwp\u0000 "))
        assertEquals(null, OfficeFormats.safeLeafName(".."))
        assertEquals(null, OfficeFormats.safeLeafName("dir/"))
        assertEquals(null, OfficeFormats.safeLeafName(null))
    }

    @Test
    fun xmlText_refusesAnyDoctypeBeforeTheParserSeesIt() {
        // Internal entities need no feature switch to expand: the declaration itself is refused.
        val laughs = "<?xml version=\"1.0\"?><!DOCTYPE l [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;&a;\">]><l>&b;</l>"
        assertTrue(XmlText.declaresDoctype(laughs.toByteArray()))
        assertTrue(runCatching { XmlText.parseDocument(laughs.toByteArray()) }.isFailure)
        // UTF-16 with BOM is scanned too.
        assertTrue(XmlText.declaresDoctype(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "<!doctype x><x/>".toByteArray(Charsets.UTF_16BE)))
        // Ordinary ODF XML still parses.
        val odf = "<office:document-content xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\"/>"
        assertFalse(XmlText.declaresDoctype(odf.toByteArray()))
        assertEquals("document-content", XmlText.parseDocument(odf.toByteArray()).documentElement.localName)
    }

    @Test
    fun rootMediaType_isReplacedInAnyAttributeOrder() {
        fun manifest(root: String) = """<manifest:manifest><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>$root</manifest:manifest>"""
        val mime = "application/vnd.oasis.opendocument.text"
        for ((before, after) in listOf(
            """<manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="old"/>""" to
                """<manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="$mime"/>""",
            // As other producers write it.
            """<manifest:file-entry manifest:media-type="old" manifest:full-path="/"/>""" to
                """<manifest:file-entry manifest:media-type="$mime" manifest:full-path="/"/>""",
            "<manifest:file-entry\n manifest:media-type='old'\n manifest:full-path='/'></manifest:file-entry>" to
                "<manifest:file-entry\n manifest:media-type=\"$mime\"\n manifest:full-path='/'></manifest:file-entry>",
            """<manifest:file-entry manifest:full-path="/"/>""" to
                """<manifest:file-entry manifest:media-type="$mime" manifest:full-path="/"/>""",
        )) {
            assertEquals(manifest(after), OdfPackage.withRootMediaType(manifest(before), mime))
        }
        assertEquals(manifest(""), OdfPackage.withRootMediaType(manifest(""), mime))
    }
}
