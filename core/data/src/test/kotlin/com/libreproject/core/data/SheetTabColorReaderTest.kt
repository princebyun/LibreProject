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
    fun ods_withoutColors_isNotReadToTheEnd() {
        val sheets = """<c xmlns:s="s" xmlns:t="t"><s:style s:name="ta1"/><t:table t:name="A" t:style-name="ta1"/><broken"""
        assertEquals(emptyMap<String, String>(), SheetTabColorReader.read(archive("large.ods", "content.xml" to sheets)))
    }

    @Test
    fun xlsx_worksOutThemeColorsAsExcelDoes() {
        fun sheet(attributes: String) = """<worksheet><sheetPr><tabColor $attributes/></sheetPr><sheetData/></worksheet>"""
        val colors = listOf("1F497D", "EEECE1", "4F81BD", "C0504D", "9BBB59", "8064A2", "4BACC6", "F79646")
        val names = listOf("dk2", "lt2", "accent1", "accent2", "accent3", "accent4", "accent5", "accent6")
        val theme = """<a:theme xmlns:a="a"><a:clrScheme><a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1>""" +
            """<a:lt1><a:sysClr val="window" lastClr="FFFFFF"/></a:lt1>""" +
            names.zip(colors).joinToString("") { (name, color) -> """<a:$name><a:srgbClr val="$color"/></a:$name>""" } +
            """<a:hlink><a:srgbClr val="0000FF"/></a:hlink></a:clrScheme></a:theme>"""
        val tabs = listOf("""theme="0"""", """theme="3"""", """theme="4"""", """theme="4" tint="0.5"""", """theme="1" tint="0.5"""", """theme="0" tint="-0.5"""", """indexed="5"""")
        val file = archive(
            "themed.xlsx",
            "xl/workbook.xml" to "<workbook><sheets>${tabs.indices.joinToString("") { """<sheet name="S$it" id="r$it"/>""" }}</sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships>" +
                """<Relationship Id="t" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>""" +
                tabs.indices.joinToString("") { """<Relationship Id="r$it" Target="worksheets/sheet$it.xml"/>""" } + "</Relationships>",
            "xl/theme/theme1.xml" to theme,
            *tabs.mapIndexed { i, attributes -> "xl/worksheets/sheet$i.xml" to sheet(attributes) }.toTypedArray(),
        )
        assertEquals(
            mapOf(
                "S0" to "#FFFFFF",
                "S1" to "#1F497D",
                "S2" to "#4F81BD",
                "S3" to "#A7C0DE",
                "S4" to "#808080",
                "S5" to "#808080",
            ),
            SheetTabColorReader.read(file),
        )
    }

    @Test
    fun xlsx_takesTheColorWithoutItsAlphaAndNeedsTheThemeForThemeColors() {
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
