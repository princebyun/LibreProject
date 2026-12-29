package com.libreproject.core.canvas

import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcHeaderTouchRegionTest {

    private val rowHeaderWidthPx = CALC_ROW_HEADER_WIDTH_DP * DENSITY
    private val colHeaderHeightPx = CALC_COLUMN_HEADER_HEIGHT_DP * DENSITY

    private fun region(x: Float, y: Float) = hitTestCalcHeaderRegion(x, y, rowHeaderWidthPx, colHeaderHeightPx)

    @Test
    fun headerStrips_mapToCornerColumnAndRowRegions() {
        assertEquals(CalcHeaderTouchRegion.SELECT_ALL_CORNER, region(10f, 10f))
        assertEquals(CalcHeaderTouchRegion.SELECT_ALL_CORNER, region(rowHeaderWidthPx, colHeaderHeightPx))
        assertEquals(CalcHeaderTouchRegion.COLUMN_HEADER, region(rowHeaderWidthPx + 1f, 10f))
        assertEquals(CalcHeaderTouchRegion.COLUMN_HEADER, region(5_000f, colHeaderHeightPx))
        assertEquals(CalcHeaderTouchRegion.ROW_HEADER, region(10f, colHeaderHeightPx + 1f))
        assertEquals(CalcHeaderTouchRegion.ROW_HEADER, region(rowHeaderWidthPx, 5_000f))
    }

    @Test
    fun sheetBody_belongsToNoHeaderRegion() {
        assertNull(region(rowHeaderWidthPx + 1f, colHeaderHeightPx + 1f))
        assertNull(region(500f, 800f))
    }

    @Test
    fun cellHandles_lieInTheBodyWhereTheHeadersLeaveTouchesAlone() {
        val controller = ViewportController(dpi = 96f * DENSITY).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(50_000L), Twip(50_000L)), partIndex = 0)
            updateViewportSize(widthPx = 1080, heightPx = 2000, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
        // B3: column B starts at 1280 twips, row 3 at 512 twips (default sizes).
        val overlay = SelectionOverlayState(
            cellCursor = CellCursorState(
                bounds = TwipRect(Twip(1280), Twip(512), Twip(1280), Twip(256)),
                column = 1,
                row = 2,
                addressLabel = "B3",
                formulaText = "",
            ),
        )
        val handles = requireNotNull(resolveCalcHandles(overlay, controller))
        val hitRadiusPx = CALC_HANDLE_HIT_RADIUS_DP * DENSITY

        val autoFill = handles.autoFillKnobCenter
        assertNull(region(autoFill.x, autoFill.y))
        assertEquals(
            SelectionHandleKind.CELL_AUTO_FILL,
            hitTestCalcHandleTarget(autoFill.x, autoFill.y, overlay, controller, hitRadiusPx)?.kind,
        )

        val topLeft = handles.topLeftKnobCenter
        assertNull(region(topLeft.x, topLeft.y))
        assertEquals(
            SelectionHandleKind.CELL_RANGE_TOP_LEFT,
            hitTestCalcHandleTarget(topLeft.x, topLeft.y, overlay, controller, hitRadiusPx)?.kind,
        )
    }

    @Test
    fun planCalcHeaderLabels_showsAllRowsAtNormalZoomWithBaseFontSize() {
        val baseText = 11f * DENSITY
        val minText = 7f * DENSITY
        val gap = 2f * DENSITY
        val rowHeight = 28.4f * DENSITY // 100% zoom
        val stripStart = colHeaderHeightPx
        val candidates = List(10) { idx ->
            CalcHeaderLabelCandidate(
                entryIndex = idx,
                text = (idx + 1).toString(),
                startPx = stripStart + idx * rowHeight,
                endPx = stripStart + (idx + 1) * rowHeight,
                isHighlighted = idx == 0,
                isActive = idx == 0,
            )
        }

        val placed = planCalcHeaderLabels(
            candidates = candidates,
            stripStartPx = stripStart,
            stripEndPx = 2_000f,
            baseTextSizePx = baseText,
            minTextSizePx = minText,
            minGapPx = gap,
            measurePrimarySpanPx = { _, textSize -> textSize * 1.15f },
        )

        assertEquals((0 until 10).toList(), placed.map { it.entryIndex })
        assertTrue(placed.all { it.textSizePx == baseText })
    }

    @Test
    fun planCalcHeaderLabels_shrinksTextAndSkipsDenseRowsAtLowZoomWithoutOverlap() {
        val baseText = 11f * DENSITY
        val minText = 7f * DENSITY
        val gap = 2f * DENSITY
        val rowHeight = 7.1f * DENSITY // 25% zoom on 256-twip default rows
        val stripStart = colHeaderHeightPx
        val candidates = List(20) { idx ->
            CalcHeaderLabelCandidate(
                entryIndex = idx,
                text = (idx + 1).toString(),
                startPx = stripStart + idx * rowHeight,
                endPx = stripStart + (idx + 1) * rowHeight,
                isHighlighted = false,
                isActive = false,
            )
        }

        val placed = planCalcHeaderLabels(
            candidates = candidates,
            stripStartPx = stripStart,
            stripEndPx = 2_000f,
            baseTextSizePx = baseText,
            minTextSizePx = minText,
            minGapPx = gap,
            measurePrimarySpanPx = { _, textSize -> textSize * 1.15f },
        )

        assertTrue("expected non-empty skipped row labels", placed.isNotEmpty())
        assertTrue("expected dense rows to skip intermediate labels", placed.size < candidates.size)
        assertEquals(0, placed.first().entryIndex)
        assertTrue(placed.all { it.textSizePx in minText..baseText })
        for (i in 1 until placed.size) {
            val prev = placed[i - 1]
            val curr = placed[i]
            val prevBottom = prev.centerPx + prev.textSizePx * 1.15f * 0.5f
            val currTop = curr.centerPx - curr.textSizePx * 1.15f * 0.5f
            assertTrue(
                "row ${prev.text} and ${curr.text} overlapped: prevBottom=$prevBottom currTop=$currTop",
                currTop >= prevBottom + gap - 0.01f,
            )
        }
    }

    @Test
    fun planCalcHeaderLabels_prioritizesActiveRowAtLowZoomWithoutOverlap() {
        val baseText = 11f * DENSITY
        val minText = 7f * DENSITY
        val gap = 2f * DENSITY
        val rowHeight = 7.1f * DENSITY
        val stripStart = colHeaderHeightPx
        val activeRowIndex = 1 // would normally be skipped right after row 0
        val candidates = List(12) { idx ->
            CalcHeaderLabelCandidate(
                entryIndex = idx,
                text = (idx + 1).toString(),
                startPx = stripStart + idx * rowHeight,
                endPx = stripStart + (idx + 1) * rowHeight,
                isHighlighted = idx == activeRowIndex,
                isActive = idx == activeRowIndex,
            )
        }

        val placed = planCalcHeaderLabels(
            candidates = candidates,
            stripStartPx = stripStart,
            stripEndPx = 2_000f,
            baseTextSizePx = baseText,
            minTextSizePx = minText,
            minGapPx = gap,
            measurePrimarySpanPx = { _, textSize -> textSize * 1.15f },
        )

        assertTrue("active row label must remain visible", placed.any { it.entryIndex == activeRowIndex })
        for (i in 1 until placed.size) {
            val prev = placed[i - 1]
            val curr = placed[i]
            val prevBottom = prev.centerPx + prev.textSizePx * 1.15f * 0.5f
            val currTop = curr.centerPx - curr.textSizePx * 1.15f * 0.5f
            assertTrue(currTop >= prevBottom + gap - 0.01f)
        }
    }

    @Test
    fun planCalcHeaderLabels_scalesDownWideRowNumberToFitRowHeaderStripWidth() {
        val baseText = 11f * DENSITY
        val minText = 7f * DENSITY
        val gap = 2f * DENSITY
        val maxWidth = 40f * DENSITY
        val stripStart = colHeaderHeightPx
        val candidates = listOf(
            CalcHeaderLabelCandidate(
                entryIndex = 1_048_575,
                text = "1048576",
                startPx = stripStart,
                endPx = stripStart + 30f * DENSITY,
                isHighlighted = false,
                isActive = false,
            ),
        )

        val placed = planCalcHeaderLabels(
            candidates = candidates,
            stripStartPx = stripStart,
            stripEndPx = 2_000f,
            baseTextSizePx = baseText,
            minTextSizePx = minText,
            minGapPx = gap,
            maxCrossSpanPx = maxWidth,
            measurePrimarySpanPx = { _, textSize -> textSize * 1.15f },
            measureCrossSpanPx = { text, textSize -> text.length * textSize * 0.65f },
        )

        assertEquals(1, placed.size)
        assertTrue(placed.single().textSizePx < baseText)
        assertTrue(placed.single().textSizePx >= minText)
    }

    private companion object {
        const val DENSITY = 2.75f
    }
}
