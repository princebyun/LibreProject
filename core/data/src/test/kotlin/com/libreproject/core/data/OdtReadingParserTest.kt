package com.libreproject.core.data

import com.libreproject.core.model.ReadingParagraph
import com.libreproject.core.model.ReadingParagraph.Role
import com.libreproject.core.model.ReadingText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OdtReadingParserTest {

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

    private fun read(body: String): List<ReadingParagraph> = OdtReadingParser.read(odt(body)).paragraphs

    private fun h(text: String, level: Int = 1) = """<text:h text:outline-level="$level">$text</text:h>"""
    private fun p(text: String) = "<text:p>$text</text:p>"
    private fun body(text: String) = ReadingParagraph(text)

    @Test
    fun paragraphsAreInOrderWithoutTheEmptyOnes() {
        assertEquals(
            listOf(ReadingParagraph("개요", Role.Heading(1)), body("본문"), ReadingParagraph("배경", Role.Heading(2))),
            read(h("개요") + p("") + p("<text:span>본</text:span>문") + p(" ") + h("배경", 2)),
        )
    }

    @Test
    fun spacesTabsAndLineBreaksAreKeptAsOneEach() {
        assertEquals(
            listOf(body("가 나 다\n라")),
            read(p("\n  가<text:s text:c=\"5\"/>나<text:tab/> 다<text:line-break/>  라<text:s/>")),
        )
    }

    @Test
    fun onlyTheFirstParagraphOfAListItemIsMarked() {
        val inner = "<text:list><text:list-item>${p("안쪽")}</text:list-item></text:list>"
        assertEquals(
            listOf(ReadingParagraph("하나", Role.ListItem), body("이어서"), ReadingParagraph("안쪽", Role.ListItem), body("끝")),
            read("<text:list><text:list-item>${p("하나")}${p("이어서")}$inner</text:list-item></text:list>" + p("끝")),
        )
    }

    @Test
    fun cellsTellTheirRowAndColumn() {
        fun cell(content: String) = "<table:table-cell>$content</table:table-cell>"
        val nested = "<table:table><table:table-row>${cell(p("안"))}</table:table-row></table:table>"
        val table = "<table:table><table:table-header-rows><table:table-row>${cell(p("이름"))}<table:covered-table-cell/>${cell(p("값"))}" +
            "</table:table-row></table:table-header-rows><table:table-row>${cell(nested)}${cell(p("둘"))}</table:table-row></table:table>"
        assertEquals(
            listOf("이름" to Role.TableCell(1, 1), "값" to Role.TableCell(1, 3), "안" to Role.TableCell(1, 1), "둘" to Role.TableCell(2, 2)),
            read(table).map { it.text to it.role },
        )
    }

    @Test
    fun notesFollowTheirParagraph() {
        fun note(kind: String, label: String, text: String) =
            """<text:note text:note-class="$kind"><text:note-citation>$label</text:note-citation><text:note-body> ${p(text)} </text:note-body></text:note>"""
        assertEquals(
            listOf(
                body("앞뒤"),
                ReadingParagraph("설명", Role.Note("1", isEndnote = false)),
                ReadingParagraph("출처", Role.Note("i", isEndnote = true)),
                body("다음"),
            ),
            read(p("앞${note("footnote", "1", "설명")}뒤${note("endnote", "i", "출처")}") + p("다음")),
        )
    }

    @Test
    fun textBoxesAndPicturesFollowTheirParagraph() {
        val box = "<draw:frame><draw:text-box>${p("상자")}</draw:text-box></draw:frame>"
        val described = "<draw:frame><draw:image/><svg:title>지도</svg:title><svg:desc>서울 전체</svg:desc></draw:frame>"
        val bare = "<draw:frame><draw:image/><draw:image/></draw:frame>"
        assertEquals(
            listOf(
                body("본문"),
                body("상자"),
                ReadingParagraph("지도", Role.Picture),
                ReadingParagraph("서울 전체", Role.Picture),
                ReadingParagraph("", Role.Picture),
                body("도형 글"),
            ),
            read(p("본$box${described}문") + p(bare) + "<draw:custom-shape>${p("도형 글")}</draw:custom-shape>"),
        )
    }

    @Test
    fun aBoxInACellIsNotTheCell() {
        val box = "<draw:frame><draw:text-box>${p("상자")}</draw:text-box></draw:frame>"
        val table = "<table:table><table:table-row><table:table-cell>${p("칸$box")}${p("둘째")}</table:table-cell></table:table-row></table:table>"
        assertEquals(
            listOf("칸" to Role.TableCell(1, 1), "상자" to Role.Body, "둘째" to Role.TableCell(1, 1)),
            read(table).map { it.text to it.role },
        )
    }

    @Test
    fun whatThePageDoesNotShowIsLeftOut() {
        val deleted = "<text:tracked-changes><text:changed-region><text:deletion>${p("지운 글")}</text:deletion></text:changed-region></text:tracked-changes>"
        val hidden = """<text:section text:display="none">${p("숨김")}<text:section>${p("안")}</text:section></text:section>"""
        val comment = "<office:annotation>${p("메모")}</office:annotation>"
        assertEquals(
            listOf(body("보임"), body("구역")),
            read("<office:forms>${p("양식")}</office:forms>" + deleted + hidden + p("보${comment}임") + "<text:section>${p("구역")}</text:section>"),
        )
    }

    @Test
    fun aLongDocumentIsCutAndSaysSo() {
        val whole = odt(p("하나") + p("") + p("둘"))
        assertEquals(ReadingText(listOf(body("하나"), body("둘"))), OdtReadingParser.read(whole, maxParagraphs = 2))
        assertEquals(ReadingText(listOf(body("하나")), isTruncated = true), OdtReadingParser.read(whole, maxParagraphs = 1))
        assertEquals(ReadingText(listOf(body("하")), isTruncated = true), OdtReadingParser.read(whole, maxCharacters = 1))
        assertFalse(OdtReadingParser.read(whole, maxCharacters = 3).isTruncated)
    }

    @Test
    fun aVeryLongParagraphIsSplitWithoutLosingAnything() {
        val words = List(3_000) { "단어$it" }.joinToString(" ")
        val split = read(p(words)).map { it.text }
        assertTrue(split.size > 1 && split.all { it.length <= 4_000 })
        assertEquals(words, split.joinToString(" "))
        // Nowhere to cut but inside: never through one emoji.
        val emoji = "a" + "\uD83D\uDE00".repeat(5_000)
        val pieces = read(p(emoji)).map { it.text }
        assertEquals(emoji, pieces.joinToString(""))
        assertTrue(pieces.none { it.first().isLowSurrogate() })
    }

    @Test
    fun aFileWithoutContentIsAFailureNotAnEmptyText() {
        assertThrows(IOException::class.java) { OdtReadingParser.read(odt(p("가"), entry = "other.xml")) }
    }
}
