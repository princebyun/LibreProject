package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EmbeddedDocumentParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val parser = EmbeddedDocumentParser()

    @Test
    fun parseOdt_extractsWriterParagraphsAndPages() {
        val odt = tempFolder.newFile("sample.odt")
        writeZip(
            odt,
            mapOf(
                "content.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                        xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                      <office:body><office:text>
                        <text:h>Quarterly Report</text:h>
                        <text:p>LibreOffice Android Native Architecture</text:p>
                      </office:text></office:body>
                    </office:document-content>
                """.trimIndent(),
            ),
        )

        val result = parser.parse(odt, "sample.odt", "application/vnd.oasis.opendocument.text")
        assertTrue(result.isSuccess)
        val doc = result.getOrThrow()
        assertEquals(DocumentFamily.WRITER, doc.family)
        assertEquals(1, doc.parts.size)
        assertEquals(listOf("Quarterly Report", "LibreOffice Android Native Architecture"), doc.parts[0].lines)
    }

    @Test
    fun parseOds_extractsMultipleSheetsAndTabSeparatedCells() {
        val ods = tempFolder.newFile("budget.ods")
        writeZip(
            ods,
            mapOf(
                "content.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                        xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                        xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                      <office:body><office:spreadsheet>
                        <table:table table:name="Summary">
                          <table:table-row>
                            <table:table-cell><text:p>Metric</text:p></table:table-cell>
                            <table:table-cell><text:p>Value</text:p></table:table-cell>
                          </table:table-row>
                        </table:table>
                        <table:table table:name="Details">
                          <table:table-row>
                            <table:table-cell><text:p>Q1</text:p></table:table-cell>
                            <table:table-cell><text:p>12500</text:p></table:table-cell>
                          </table:table-row>
                        </table:table>
                      </office:spreadsheet></office:body>
                    </office:document-content>
                """.trimIndent(),
            ),
        )

        val doc = parser.parse(ods, "budget.ods", null).getOrThrow()
        assertEquals(DocumentFamily.CALC, doc.family)
        assertEquals(listOf("Summary", "Details"), doc.parts.map { it.part.name })
        assertEquals(listOf("Metric\tValue"), doc.parts[0].lines)
        assertEquals(listOf("Q1\t12500"), doc.parts[1].lines)
    }

    @Test
    fun parseDocx_extractsWordParagraphs() {
        val docx = tempFolder.newFile("memo.docx")
        writeZip(
            docx,
            mapOf(
                "word/document.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                      <w:body>
                        <w:p><w:r><w:t>Hello OOXML</w:t></w:r></w:p>
                      </w:body>
                    </w:document>
                """.trimIndent(),
            ),
        )

        val doc = parser.parse(docx, "memo.docx", null).getOrThrow()
        assertEquals(DocumentFamily.WRITER, doc.family)
        assertEquals(listOf("Hello OOXML"), doc.parts[0].lines)
    }

    @Test
    fun parseOldFormula_ignoresItsExternalDoctypeButNeverOwnEntities() {
        fun formula(name: String, doctype: String) = tempFolder.newFile(name).also { file ->
            val math = """<math:math xmlns:math="http://www.w3.org/1998/Math/MathML"><math:semantics>""" +
                """<math:annotation math:encoding="StarMath 5.0">a + b 가</math:annotation></math:semantics></math:math>"""
            writeZip(file, mapOf("content.xml" to """<?xml version="1.0" encoding="UTF-8"?>$doctype$math"""))
        }
        val old = formula("old.odf", """<!DOCTYPE math:math PUBLIC "-//OpenOffice.org//DTD Modified W3C MathML 1.01//EN" "math.dtd">""")
        assertEquals(listOf("a + b 가"), parser.parse(old, old.name, null).getOrThrow().parts.single().lines)

        val entities = """<!DOCTYPE x [<!ENTITY a "aaaa"><!ENTITY b "&a;&a;">]>"""
        for (name in listOf("bomb.odf", "bomb.odt")) {
            val file = formula(name, entities)
            assertTrue(name, parser.parse(file, file.name, null).isFailure)
        }
    }

    @Test
    fun parseCorruptedOdt_returnsFailureGracefully() {
        val broken = tempFolder.newFile("broken.odt").apply { writeText("not a zip archive") }
        val result = parser.parse(broken, "broken.odt", null)
        assertTrue(result.isFailure)
    }

    @Test
    fun parseMissingFile_returnsFailureGracefully() {
        val missing = File(tempFolder.root, "does_not_exist.txt")
        val result = parser.parse(missing, "does_not_exist.txt", null)
        assertTrue(result.isFailure)
    }

    private fun writeZip(target: File, entries: Map<String, String>) {
        ZipOutputStream(target.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }
}
