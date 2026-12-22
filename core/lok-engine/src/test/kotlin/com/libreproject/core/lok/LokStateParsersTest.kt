package com.libreproject.core.lok

import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Answers in the form LibreOfficeKit 26.2.7 writes them. */
class LokStateParsersTest {

    @Test
    fun partInfo_readsSheetAndSlideFlags() {
        assertEquals(
            LokPartInfo(isVisible = false, isProtected = true),
            LokPartInfo.parse("""{"visible":"0","selected":"1","protected":"1"}"""),
        )
        assertEquals(
            LokPartInfo(isVisible = true, pageId = "1234567890", viewMode = SlideViewMode.NOTES),
            LokPartInfo.parse("""{"visible":"1","selected":"0","mode":"2","hash":"1234567890"}"""),
        )
        // Nothing or nonsense: a plain visible part.
        assertEquals(LokPartInfo(), LokPartInfo.parse(null))
        assertEquals(LokPartInfo(), LokPartInfo.parse("[oops"))
    }

    @Test
    fun sheetGeometry_mergesSizesWithHiddenSpans() {
        val geometry = SheetGeometryParser.parse(
            """{"commandName":".uno:SheetGeometryData","maxtiledcolumn":"16383","maxtiledrow":"1048575",""" +
                """"columns":{"sizes":"1280:1 2000:2 1280:16383 ","hidden":"0:3 5 16383 "},""" +
                """"rows":{"sizes":"256:1048575 ","hidden":"1:0 1048575 "}}""",
        )!!
        assertEquals(
            listOf(
                CalcSizeSpan(1, 1280L),
                CalcSizeSpan(2, 2000L),
                CalcSizeSpan(3, 1280L),
                CalcSizeSpan(5, 0L),
                CalcSizeSpan(16_383, 1280L),
            ),
            geometry.columns,
        )
        assertEquals(listOf(CalcSizeSpan(0, 0L), CalcSizeSpan(1_048_575, 256L)), geometry.rows)

        val filtered = SheetGeometryParser.parse(
            """{"columns":{"sizes":"1280:9 ","hidden":"0:9 "},"rows":{"sizes":"256:99 ","hidden":"0:1 8 99 ","filtered":"0:4 8 99 "}}""",
        )!!
        assertEquals(
            listOf(CalcSizeSpan(1, 256L), CalcSizeSpan(4, 0L), CalcSizeSpan(8, 0L, isFiltered = true), CalcSizeSpan(99, 256L)),
            filtered.rows,
        )

        assertNull(SheetGeometryParser.parse(null))
        assertNull(SheetGeometryParser.parse("{}"))
        assertNull(SheetGeometryParser.parse("""{"columns":{"sizes":"x:1"},"rows":{"sizes":"256:9"}}"""))
    }

    @Test
    fun commentHtml_becomesTheTextTheUserTyped() {
        assertEquals("Check this\nand that", CommentHtml.toPlainText("<p>Check <b>this</b></p>\n<p>and that</p>"))
        assertEquals("a < b & c", CommentHtml.toPlainText("<p>a &lt; b &amp; c</p>"))
        assertEquals("a tag typed as text stays", "<b>", CommentHtml.toPlainText("<p>&lt;b&gt;</p>"))
        assertEquals("한글 ✓", CommentHtml.toPlainText("<p>&#54620;&#xAE00; &#10003;</p>"))
        assertEquals("plain", CommentHtml.toPlainText("plain"))
    }

    @Test
    fun writerComments_takeTheirTextFromTheHtml() {
        val store = SessionCommentStore()
        val comments = store.applyPayload(
            """{"comments":[{"id":"1","parentId":"0","author":"Kim","html":"<p>Check</p>","resolved":"false",""" +
                """"dateTime":"2026-01-02T03:04:05","anchorPos":"10, 20, 30, 40","textRange":""}]}""",
        )!!
        assertEquals("Check", comments.single().text)
        assertEquals(TwipRect(Twip(10), Twip(20), Twip(30), Twip(40)), comments.single().anchorRect)
        assertTrue(comments.single().isOn(null))

        val edited = store.applyPayload("""{"comment":{"action":"Modify","id":"1","html":"<p>Fixed</p>"}}""")!!
        assertEquals("Fixed", edited.single().text)
        assertEquals("Kim", edited.single().author)
    }

    @Test
    fun calcComments_nameTheirSheetAndCell() {
        val comment = SessionCommentStore().applyPayload(
            """{"comments":[{"id":"5","tab":"1","author":"Lee","dateTime":"","text":"Sum?","cellRange":"2 7 3 7"}]}""",
        )!!.single()
        assertEquals(CalcCell(column = 2, row = 7), comment.cell)
        assertNull(comment.anchorRect)
        assertTrue(comment.isOn(DocumentPart(1, "Sheet2", "h1")))
        assertFalse(comment.isOn(DocumentPart(0, "Sheet1", "h0")))
    }

    @Test
    fun slideComments_comeAsAnObjectAndNameTheirSlide() {
        val comments = SessionCommentStore().applyPayload(
            """{"comments":{"comment1":{"id":"1","author":"Kim","dateTime":"","text":"Bigger",""" +
                """"parthash":"777","rectangle":"100, 200, 300, 400"},""" +
                """"comment2":{"id":"2","author":"Lee","dateTime":"","text":"Ok","parthash":"888","rectangle":"0, 0, 0, 0"}}}""",
        )!!
        assertEquals(listOf("Bigger", "Ok"), comments.map { it.text })
        assertEquals(TwipRect(Twip(100), Twip(200), Twip(300), Twip(400)), comments[0].anchorRect)
        assertTrue(comments[0].isOn(DocumentPart(0, "Slide 1", "other", pageId = "777")))
        assertFalse(comments[1].isOn(DocumentPart(0, "Slide 1", "other", pageId = "777")))
    }

    @Test
    fun anEmptyList_clearsWhatWasThere() {
        val store = SessionCommentStore()
        store.applyPayload("""{"comments":[{"id":"1","text":"a"}]}""")
        assertEquals(emptyList<Any>(), store.applyPayload("""{"comments":""}"""))
    }
}
