package com.libreproject.core.lok

import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddedPreviewLayoutTest {

    /** Every code point is 100 twips wide at any size. */
    private val monospace = TextWidthMeasurer { text, _ -> text.codePointCount(0, text.length) * 100f }

    @Test
    fun wrapsOnSpacesAndBreaksSpacelessHangulBetweenSyllables() {
        assertEquals(listOf("aaa bbb", "ccc"), EmbeddedPreviewLayout.wrapText("aaa bbb ccc", 700f, 200, monospace))
        assertEquals(listOf("가나다", "라마바", "사"), EmbeddedPreviewLayout.wrapText("가나다라마바사", 300f, 200, monospace))
    }

    @Test
    fun neverSplitsASurrogatePair() {
        val lines = EmbeddedPreviewLayout.wrapText("😀😀😀", 200f, 200, monospace)
        assertEquals(listOf("😀😀", "😀"), lines)
    }

    @Test
    fun hangulTextIsLaidOutAsTextOpsNotPlaceholders() {
        val model = EmbeddedPreviewModel(
            family = DocumentFamily.WRITER,
            title = "보고서",
            widthTwips = 11_906L,
            heightTwips = 16_838L,
            parts = listOf(EmbeddedPreviewModel.Part("Page 1", listOf("제목", "한글 본문 문장입니다"))),
        )
        val texts = EmbeddedPreviewLayout.layoutPart(model, 0, monospace).ops.filterIsInstance<PreviewOp.Text>()
        assertEquals(listOf("제목", "한글 본문 문장입니다"), texts.map { it.text })
        assertTrue(texts.first().bold)
    }

    @Test
    fun calcCellsSitOnTheSameGridAsTheHeaderOverlay() {
        val model = EmbeddedPreviewModel(
            family = DocumentFamily.CALC,
            title = "sheet",
            widthTwips = 22_000L,
            heightTwips = 18_000L,
            parts = listOf(EmbeddedPreviewModel.Part("Sheet1", listOf("Name\tScore", "민수\t95"))),
        )
        val texts = EmbeddedPreviewLayout.layoutPart(model, 0, monospace).ops.filterIsInstance<PreviewOp.Text>()
        val score = texts.first { it.text == "95" }
        // Column B, row 2 of a grid that starts at the document origin (no header band inside tiles).
        assertEquals(CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS, score.left)
        assertEquals(CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS, score.top)
        // Numbers are right-aligned inside their cell.
        assertTrue(score.x > score.left + 500)
        val name = texts.first { it.text == "민수" }
        assertEquals(0L, name.left)
    }

    @Test
    fun opsIntersectingKeepsOnlyWhatATileTouches() {
        val layout = PreviewPartLayout(
            listOf(
                PreviewOp.Fill(0, 0, 100, 100, 0),
                PreviewOp.Fill(500, 500, 600, 600, 0),
            ),
        )
        assertEquals(1, layout.opsIntersecting(0, 0, 200, 200).size)
        assertEquals(0, layout.opsIntersecting(100, 100, 500, 500).size)
    }
}
