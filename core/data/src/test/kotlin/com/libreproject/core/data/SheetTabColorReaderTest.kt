package com.libreproject.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SheetTabColorReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ods_findsTheColorThroughTheStyleOfTheSheet() {
        val content = """
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
                xmlns:tableooo="http://openoffice.org/2009/table"
                xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">
              <office:automatic-styles>
                <style:style style:name="co1"><style:table-column-properties/></style:style>
                <style:style style:name="ta1"><style:table-properties table:display="true"/></style:style>
                <style:style style:name="ta2"><style:table-properties tableooo:tab-color="#ff8000"/></style:style>
                <style:style style:name="ta3"><style:table-properties table:tab-color="#00FF00"/></style:style>
                <style:style style:name="ta4"><style:table-properties table:tab-color="transparent"/></style:style>
              </office:automatic-styles>
              <office:body><office:spreadsheet>
                <table:table table:name="Plain" table:style-name="ta1"/>
                <table:table table:name="R&amp;D" table:style-name="ta2"/>
                <table:table table:name="Green" table:style-name="ta3"/>
                <table:table table:name="Odd" table:style-name="ta4"/>
                <table:table table:name="NoStyle"/>
              </office:spreadsheet></office:body>
            </office:document-content>
        """.trimIndent()
        assertEquals(
            mapOf("R&D" to "#FF8000", "Green" to "#00FF00"),
            SheetTabColorReader.read(archive("book.ods", "content.xml" to content)),
        )
    }

    @Test
    fun xlsx_takesTheColorWithoutItsAlphaAndSkipsThemeColors() {
        val file = archive(
            "book.xlsx",
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Orange" id="r1"/><sheet name="Theme" id="r2"/><sheet name="Plain" id="r3"/><sheet name="Lost" id="r4"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="r1" Target="worksheets/sheet1.xml"/><Relationship Id="r2" Target="worksheets/sheet2.xml"/><Relationship Id="r3" Target="worksheets/sheet3.xml"/></Relationships>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetPr><tabColor rgb="FFff8000"/></sheetPr></worksheet>""",
            "xl/worksheets/sheet2.xml" to """<worksheet><sheetPr><tabColor theme="4" tint="0.5"/></sheetPr></worksheet>""",
            "xl/worksheets/sheet3.xml" to """<worksheet><sheetData/></worksheet>""",
        )
        assertEquals(mapOf("Orange" to "#FF8000"), SheetTabColorReader.read(file))
    }

    @Test
    fun filesThatCannotTell_giveNoAnswerInsteadOfNoColor() {
        assertNull(SheetTabColorReader.read(tempFolder.newFile("old.xls").apply { writeText("binary") }))
        assertNull(SheetTabColorReader.read(tempFolder.newFile("broken.ods").apply { writeText("not a zip") }))
        assertNull(SheetTabColorReader.read(archive("sealed.ods", "encrypted-package" to "x")))
        assertNull(SheetTabColorReader.read(archive("empty.xlsx", "mimetype" to "x")))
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
