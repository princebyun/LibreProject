package com.libreproject.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SheetPasswordReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ods_tellsAPasswordFromAPlainProtection() {
        val content = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
              <office:body><office:spreadsheet>
                <table:table table:name="Open"/>
                <table:table table:name="Plain" table:protected="true"/>
                <table:table table:name="R&amp;D" table:protected="true" table:protection-key="YWJj"/>
              </office:spreadsheet></office:body>
            </office:document-content>
        """.trimIndent()
        assertEquals(
            mapOf("Open" to false, "Plain" to false, "R&D" to true),
            SheetPasswordReader.read(archive("book.ods", "content.xml" to content)),
        )
    }

    @Test
    fun xlsx_followsTheRelationshipsAndKnowsBothKindsOfHash() {
        val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val file = archive(
            "book.xlsx",
            "xl/workbook.xml" to """
                <workbook xmlns="$main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>
                  <sheet name="Plain" sheetId="1" r:id="rId7"/>
                  <sheet name="Old" sheetId="2" r:id="rId8"/>
                  <sheet name="New" sheetId="3" r:id="rId9"/>
                </sheets></workbook>
            """.trimIndent(),
            "xl/_rels/workbook.xml.rels" to """
                <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                  <Relationship Id="rId7" Type="t" Target="worksheets/sheet3.xml"/>
                  <Relationship Id="rId8" Type="t" Target="/xl/worksheets/sheet1.xml"/>
                  <Relationship Id="rId9" Type="t" Target="worksheets/sheet2.xml"/>
                </Relationships>
            """.trimIndent(),
            "xl/worksheets/sheet1.xml" to """<worksheet xmlns="$main"><sheetData/><sheetProtection password="CC1A" sheet="1"/></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet xmlns="$main"><sheetData/><sheetProtection algorithmName="SHA-512" hashValue="YWJj" sheet="1"/></worksheet>""",
            "xl/worksheets/sheet3.xml" to """<worksheet xmlns="$main"><sheetData/><sheetProtection sheet="1"/></worksheet>""",
        )
        assertEquals(mapOf("Plain" to false, "Old" to true, "New" to true), SheetPasswordReader.read(file))
    }

    @Test
    fun filesThatCannotTell_giveNoAnswerInsteadOfNoPassword() {
        assertNull(SheetPasswordReader.read(tempFolder.newFile("old.xls").apply { writeText("binary") }))
        assertNull(SheetPasswordReader.read(tempFolder.newFile("broken.ods").apply { writeText("not a zip") }))
        assertNull(SheetPasswordReader.read(archive("sealed.ods", "encrypted-package" to "x")))
        assertNull(
            "a sheet without its part",
            SheetPasswordReader.read(
                archive(
                    "partial.xlsx",
                    "xl/workbook.xml" to """<workbook><sheets><sheet name="A" id="rId1"/></sheets></workbook>""",
                    "xl/_rels/workbook.xml.rels" to """<Relationships/>""",
                ),
            ),
        )
        assertNull(
            "a DOCTYPE is refused",
            SheetPasswordReader.read(archive("dtd.ods", "content.xml" to "<!DOCTYPE a><a><table name=\"S\"/></a>")),
        )
    }

    private fun archive(name: String, vararg entries: Pair<String, String>): File = tempFolder.newFile(name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, text) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }
}
