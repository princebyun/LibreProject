package com.libreproject.core.data

import com.libreproject.core.model.DocumentHeading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OdtOutlineParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun odt(body: String, entry: String = "content.xml"): File {
        val file = tempFolder.newFile()
        val xml = """<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
            ><office:body><office:text>$body</office:text></office:body></office:document-content>"""
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(entry))
            it.write(xml.toByteArray())
            it.closeEntry()
        }
        return file
    }

    private fun read(body: String): List<DocumentHeading> = OdtOutlineParser.read(odt(body))

    private fun h(text: String, level: Int = 1) = """<text:h text:outline-level="$level">$text</text:h>"""
    private fun p(text: String) = "<text:p>$text</text:p>"

    @Test
    fun headingsAreListedInOrderWithTheirLevels() {
        val headings = read(h("개요") + p("본문") + h("배경", 2) + "<text:list><text:list-item>${h("법령", 3)}</text:list-item></text:list>" + h(" "))
        assertEquals(listOf(1 to "개요", 2 to "배경", 3 to "법령"), headings.map { it.level to it.title })
        assertEquals(listOf(null, null, null), headings.map { it.sameTextBefore })
    }

    @Test
    fun theTextIsTheOneTheEngineCompares() {
        val note = """<text:note><text:note-citation>1</text:note-citation><text:note-body>${p("각주")}</text:note-body></text:note>"""
        val comment = "<office:annotation>${p("메모")}</office:annotation>"
        val heading = read(
            h("<text:span>가</text:span><text:s text:c=\"2\"/>나<text:tab/>다$note$comment\n   라<text:ruby><text:ruby-base>마</text:ruby-base><text:ruby-text>ma</text:ruby-text></text:ruby>"),
        ).single()
        assertEquals("가  나\t다 라마", heading.text)
        assertEquals("가 나 다 라마", heading.title)
    }

    @Test
    fun aRepeatedHeadingIsFoundByCountingTheParagraphsBeforeIt() {
        val headings = read(p("요약") + h("요약") + p("요약") + "<table:table><table:table-row>${p("요약")}</table:table-row></table:table>" + h("요약", 2))
        assertEquals(listOf(null, 4), headings.map { it.sameTextBefore })
    }

    @Test
    fun aHeadingThatLooksLikeAChapterNumberIsNeverAskedForByText() {
        val headings = read(h("1. 개요") + h("2024년 계획") + h("제1장. 총칙") + h(".NET") + h("1.2 배경"))
        assertEquals(listOf(0, null, null, 0, 0), headings.map { it.sameTextBefore })
    }

    @Test
    fun aSearchIsNotUsedForAHeadingItCouldNotFind() {
        val note = "<text:note><text:note-body>${p("각주")}</text:note-body></text:note>"
        val field = "<text:page-number>3</text:page-number>"
        val picture = """<draw:frame text:anchor-type="as-char"><draw:image/></draw:frame>"""
        val headings = read(h("1. 가$note") + h("2. 나$field") + h("3. 다$picture") + h("4. 라\u00AD마") + h("5. 바<text:line-break/>사"))
        assertEquals(listOf(null, null, null, null, null), headings.map { it.sameTextBefore })
        assertEquals("2. 나3", headings[1].title)
    }

    @Test
    fun framesComeFirstInTheEngine() {
        fun frame(content: String) =
            """<text:p><draw:frame text:anchor-type="char"><draw:text-box>$content</draw:text-box><svg:title>그림</svg:title></draw:frame>본문</text:p>"""
        // The body heading loses its text to the one in the frame, though that comes later in the file.
        val headings = read(h("요약") + frame(h("요약")) + frame(h("상자 제목")))
        assertEquals(listOf("요약" to 0, "요약" to null, "상자 제목" to null), headings.map { it.title to it.sameTextBefore })
        // Which of two frames comes first is not known, and a search does not look there in order.
        assertEquals(emptyList<DocumentHeading>(), read(frame(h("가")) + frame(h("가")) + frame(h("1. 나"))))
    }

    @Test
    fun aFrameInAHeadingAddsNothingToItsText() {
        val framed = """<draw:frame text:anchor-type="char"><draw:text-box><text:list><text:list-item>${p("상자")}</text:list-item></text:list></draw:text-box></draw:frame>"""
        val heading = read(h("1. 가${framed}나")).single()
        assertEquals("1. 가나", heading.text)
        assertEquals(0, heading.sameTextBefore)
    }

    @Test
    fun hiddenAndDeletedHeadingsAreLeftOut() {
        val deleted = "<text:tracked-changes><text:changed-region><text:deletion>${h("지운 제목")}</text:deletion></text:changed-region></text:tracked-changes>"
        val hidden = """<text:section text:display="none">${h("결론")}${p("결론")}</text:section>"""
        val headings = read(deleted + hidden + h("결론") + "<text:section>${h("부록")}</text:section>")
        // The engine still finds the hidden one by text; a search passes over it.
        assertEquals(listOf("결론" to 0, "부록" to null), headings.map { it.title to it.sameTextBefore })
    }

    @Test
    fun aFileWithoutContentIsAFailureNotAnEmptyOutline() {
        assertThrows(IOException::class.java) { OdtOutlineParser.read(odt(h("가"), entry = "other.xml")) }
    }
}
