package com.libreproject.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class OoxmlPackageBuilderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun blankPackages_containOnlyWellFormedXml() {
        listOf(
            tempFolder.newFile("a.docx").also(OoxmlPackageBuilder::writeBlankDocx),
            tempFolder.newFile("a.xlsx").also(OoxmlPackageBuilder::writeBlankXlsx),
            tempFolder.newFile("a.pptx").also(OoxmlPackageBuilder::writeBlankPptx),
        ).forEach { file ->
            ZipFile(file).use { zip ->
                zip.entries().asSequence().forEach { entry -> parse(zip, entry.name) }
            }
        }
    }

    @Test
    fun pptxTheme_hasThreeEntriesPerFormatStyleList_andMasterHasTextStyles() {
        val pptx = tempFolder.newFile("deck.pptx").also(OoxmlPackageBuilder::writeBlankPptx)
        ZipFile(pptx).use { zip ->
            val theme = parse(zip, "ppt/theme/theme1.xml")
            // ECMA-376 Part 1 §20.1.4.1: each fmtScheme list holds at least three styles.
            mapOf(
                "fillStyleLst" to null,
                "lnStyleLst" to "ln",
                "effectStyleLst" to "effectStyle",
                "bgFillStyleLst" to null,
            ).forEach { (list, child) ->
                val element = theme.getElementsByTagNameNS(DRAWING_NS, list).item(0) as Element
                val count = element.childElements().count { child == null || it.localName == child }
                assertTrue("$list has $count styles", count >= 3)
            }

            val master = parse(zip, "ppt/slideMasters/slideMaster1.xml")
            val root = master.documentElement
            val order = root.childElements().map { it.localName }.toList()
            assertEquals(listOf("cSld", "clrMap", "sldLayoutIdLst", "txStyles"), order)
            val txStyles = root.childElements().last()
            assertEquals(
                listOf("titleStyle", "bodyStyle", "otherStyle"),
                txStyles.childElements().map { it.localName }.toList(),
            )
        }
    }

    @Test
    fun xlsxStyles_declareTheNormalCellStyleAfterCellXfs() {
        val xlsx = tempFolder.newFile("book.xlsx").also(OoxmlPackageBuilder::writeBlankXlsx)
        ZipFile(xlsx).use { zip ->
            val styles = parse(zip, "xl/styles.xml").documentElement
            val order = styles.childElements().map { it.localName }.toList()
            assertEquals(
                listOf("fonts", "fills", "borders", "cellStyleXfs", "cellXfs", "cellStyles", "dxfs", "tableStyles"),
                order,
            )
            val normal = styles.getElementsByTagNameNS(SPREADSHEET_NS, "cellStyle").item(0) as Element
            assertEquals("Normal", normal.getAttribute("name"))
            assertEquals("0", normal.getAttribute("xfId"))
            assertEquals("0", normal.getAttribute("builtinId"))
        }
    }

    private fun parse(zip: ZipFile, name: String): Document {
        val entry = zip.getEntry(name) ?: error("missing $name")
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        return zip.getInputStream(entry).use { factory.newDocumentBuilder().parse(it) }
    }

    private fun Element.childElements(): Sequence<Element> =
        (0 until childNodes.length).asSequence().map { childNodes.item(it) }.filterIsInstance<Element>()

    private companion object {
        const val DRAWING_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
        const val SPREADSHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    }
}
