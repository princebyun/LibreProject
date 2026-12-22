package com.libreproject.core.lok

import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FormulaDocumentTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun formula(contentXml: String, vararg others: Pair<String, String>): File = tempFolder.newFile().also { file ->
        val entries = listOf("content.xml" to contentXml, *others).map { (name, text) -> OdfPackage.Entry(name, text.toByteArray()) }
        OdfPackage.write(file, OdfFormats.MIME_ODF, entries)
    }

    private fun entriesOf(file: File): Map<String, String> =
        OdfPackage.readEntries(file).associate { it.name to it.bytes.toString(Charsets.UTF_8) }

    private fun starMath(markup: String, encoding: String = "StarMath 5.0") =
        """<math xmlns="http://www.w3.org/1998/Math/MathML" display="block"><semantics><mrow/>""" +
            """<annotation encoding="$encoding">$markup</annotation></semantics></math>"""

    @Test
    fun read_returnsTheStarMathAnnotation() {
        assertEquals(
            "{a} over {b} <> \"x & y\"",
            FormulaDocument.read(formula(starMath("{a} over {b} &lt;&gt; \"x &amp; y\"")))!!.markup,
        )
    }

    @Test
    fun read_acceptsPrefixedNamesAndTheDoctypeOfOlderFiles() {
        val old = """<?xml version="1.0"?><!DOCTYPE math:math PUBLIC "-//OpenOffice.org//DTD Modified W3C MathML 1.01//EN" "math.dtd">""" +
            """<math:math><math:annotation math:encoding="StarMath 5.0">a + b</math:annotation></math:math>"""
        assertEquals("a + b", FormulaDocument.read(formula(old))!!.markup)
    }

    @Test
    fun read_tellsAFormulaWithoutMarkupFromAnotherFile() {
        val mathMlOnly = FormulaDocument.read(formula("<math><mi>x</mi></math>"))!!
        assertNull(mathMlOnly.markup)
        assertNull(FormulaDocument.read(formula("<office:document-content/>")))
        assertNull(FormulaDocument.read(tempFolder.newFile().apply { writeText("not a zip") }))
        assertNull(FormulaDocument.read(File(tempFolder.root, "missing.odf")))
    }

    @Test
    fun untouchedFormula_isWrittenBackUnchanged() {
        val source = formula(starMath("a"), "settings.xml" to "<s/>", "META-INF/documentsignatures.xml" to "<sig/>")
        val document = FormulaDocument.read(source)!!
        val saved = tempFolder.newFile()
        document.withMarkup("a").writeTo(saved)
        assertEquals(entriesOf(source), entriesOf(saved))
    }

    @Test
    fun changedFormula_keepsTheRestButNotWhatShowedOrSignedTheOldOne() {
        val manifest = OdfPackage.buildManifest(OdfFormats.MIME_ODF, listOf("content.xml", "Thumbnails/thumbnail.png", "settings.xml"))
        val source = formula(
            starMath("a", encoding = "StarMath 6"),
            "settings.xml" to "<s/>",
            "Thumbnails/thumbnail.png" to "png",
            "META-INF/documentsignatures.xml" to "<sig/>",
            OdfPackage.MANIFEST_ENTRY to manifest,
        )
        val markup = "a < b & \"나\"\nnewline \u0001 end"
        val saved = tempFolder.newFile()
        FormulaDocument.read(source)!!.withMarkup(markup).writeTo(saved)

        val entries = entriesOf(saved)
        assertEquals(setOf("mimetype", "content.xml", "settings.xml", OdfPackage.MANIFEST_ENTRY), entries.keys)
        assertEquals(OdfFormats.MIME_ODF, entries["mimetype"])
        assertFalse(entries.getValue(OdfPackage.MANIFEST_ENTRY).contains("Thumbnails"))
        assertTrue(entries.getValue(OdfPackage.MANIFEST_ENTRY).contains("settings.xml"))
        assertTrue(entries.getValue("content.xml").contains("""encoding="StarMath 6""""))
        // Well-formed even with a control character, which XML cannot hold.
        XmlText.parseDocument(entries.getValue("content.xml").toByteArray())
        assertEquals(markup.replace("\u0001", ""), FormulaDocument.read(saved)!!.markup)
    }

    @Test
    fun view_isAWriterDocumentHoldingTheFormulaAsAnObject() {
        val source = formula(starMath("a"), "settings.xml" to "<s/>", "Thumbnails/thumbnail.png" to "png")
        val view = tempFolder.newFile("view.odt")
        FormulaDocument.read(source)!!.writeView(view)

        val entries = OdfPackage.readEntries(view).associateBy { it.name }
        assertEquals(
            setOf("mimetype", "content.xml", "styles.xml", "Formula/content.xml", "Formula/settings.xml", OdfPackage.MANIFEST_ENTRY),
            entries.keys,
        )
        assertEquals(OdfFormats.MIME_ODT, entries.getValue("mimetype").bytes.toString(Charsets.US_ASCII))
        assertArrayEquals(starMath("a").toByteArray(), entries.getValue("Formula/content.xml").bytes)

        fun elements(entry: String, name: String) =
            XmlText.parseDocument(entries.getValue(entry).bytes).getElementsByTagNameNS("*", name)
        val link = elements("content.xml", "object").item(0).attributes.getNamedItem("xlink:href").nodeValue
        assertEquals("./Formula", link)
        assertEquals(1, elements("styles.xml", "master-page").length)
        val files = elements(OdfPackage.MANIFEST_ENTRY, "file-entry")
        val types = (0 until files.length).associate { i ->
            files.item(i).attributes.let {
                it.getNamedItem("manifest:full-path").nodeValue to it.getNamedItem("manifest:media-type").nodeValue
            }
        }
        assertEquals(OdfFormats.MIME_ODT, types["/"])
        assertEquals(OdfFormats.MIME_ODF, types["Formula/"])
        assertEquals("text/xml", types["Formula/content.xml"])
    }
}
