package com.libreproject.core.canvas

import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** At 96 dpi and 100 % one pixel is 15 twips. */
class ViewportPanesTest {

    private fun controller(frozenWidthPx: Int = 200, frozenHeightPx: Int = 100) = ViewportController(dpi = 96f).apply {
        configureDocument(rect(0, 0, 8_000, 8_000), partIndex = 0, fitToWidth = false)
        updateViewportSize(widthPx = 800, heightPx = 600, fitWidthIfUnset = false)
        setZoomMilli(1000)
        setFrozenArea(px(frozenWidthPx), px(frozenHeightPx))
    }

    private fun px(value: Int) = Twip(value * 15L)
    private fun rect(x: Int, y: Int, width: Int, height: Int) = TwipRect(px(x), px(y), px(width), px(height))

    @Test
    fun frozenArea_keepsItsPlaceWhileTheRestScrolls() {
        val controller = controller()
        controller.panBy(deltaXPx = -500f, deltaYPx = -1000f)

        assertEquals(px(50) to px(50), controller.screenPointToDocumentTwips(50f, 50f))
        assertEquals("above the split only columns scroll", px(800) to px(50), controller.screenPointToDocumentTwips(300f, 50f))
        assertEquals("left of it only rows do", px(50) to px(1300), controller.screenPointToDocumentTwips(50f, 300f))
        assertEquals(px(800) to px(1300), controller.screenPointToDocumentTwips(300f, 300f))

        assertEquals(50f to 50f, controller.documentTwipPointToScreenPx(px(50), px(50)))
        assertEquals(300f to 300f, controller.documentTwipPointToScreenPx(px(800), px(1300)))
    }

    @Test
    fun highlights_areSkippedOnlyWhenNothingOfThemIsOnTheCanvas() {
        fun ViewportController.draws(x: Int, y: Int, width: Int, height: Int) =
            documentTwipRectToScreenRect(rect(x, y, width, height)).isOnCanvas(800f, 600f)

        val plain = controller(frozenWidthPx = 0, frozenHeightPx = 0)
        plain.panBy(deltaXPx = -500f, deltaYPx = -1000f)
        assertTrue("its end is still in view", plain.draws(450, 1000, 60, 20))
        assertFalse("ends at the left edge", plain.draws(440, 1000, 60, 20))
        assertTrue(plain.draws(1299, 1000, 10, 10))
        assertFalse(plain.draws(1300, 1000, 10, 10))
        assertFalse("above", plain.draws(600, 970, 50, 20))
        assertFalse("below", plain.draws(600, 1600, 50, 20))
        assertTrue("larger than the canvas", plain.draws(400, 900, 2000, 2000))
        assertFalse("empty", plain.draws(600, 1100, 0, 20))

        val frozen = controller()
        frozen.panBy(deltaXPx = -500f, deltaYPx = -1000f)
        assertTrue("frozen cells stay in view", frozen.draws(10, 10, 50, 20))
        assertTrue(frozen.draws(800, 10, 50, 20))
        assertFalse("scrolled under the frozen columns", frozen.draws(300, 10, 100, 20))
    }

    @Test
    fun hiddenColumns_areMarkedWhereTheyWereAndCanBeTouched() {
        val controller = controller(frozenWidthPx = 0, frozenHeightPx = 0)
        val layout = CalcAxisLayoutIndex(
            CalcHeaderAxis.COLUMN,
            listOf(
                CalcSizeSpan(0, 0L),
                CalcSizeSpan(2, 1_500L),
                CalcSizeSpan(4, 0L),
                CalcSizeSpan(5, 0L, isFiltered = true),
                CalcSizeSpan(6, 1_500L),
                CalcSizeSpan(7, 0L, isFiltered = true),
                CalcSizeSpan(9, 1_500L),
            ),
        )
        val headers = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, layout, controller)
        val markers = computeCalcHiddenMarkers(headers, layout)
        assertEquals(listOf(0..0 to px(0), 3..4 to px(200)), markers.map { it.hidden to it.atTwip })

        fun touched(xPx: Float) =
            hitTestCalcHiddenMarker(xPx, CalcHeaderAxis.COLUMN, markers, controller, hitSlopPx = 12f)?.hidden
        assertEquals(3..4, touched(210f))
        assertEquals(null, touched(230f))

        // The edge of what is scrolled half out of sight cannot be seen.
        controller.panBy(deltaXPx = -250f, deltaYPx = 0f)
        val scrolled = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, layout, controller)
        assertEquals(emptyList<CalcHiddenMarker>(), computeCalcHiddenMarkers(scrolled, layout))
    }

    @Test
    fun whatIsScrolledUnderTheFrozenArea_endsAtItsEdge() {
        val controller = controller()
        controller.panBy(deltaXPx = -500f, deltaYPx = 0f)

        // Document pixels 650-750 would be at 150-250 on screen; the first 50 lie under the frozen columns.
        val partly = controller.documentTwipRectToScreenRect(rect(650, 0, 100, 20))
        assertEquals(200f, partly.left, 0.01f)
        assertEquals(250f, partly.right, 0.01f)
        val hidden = controller.documentTwipRectToScreenRect(rect(300, 0, 100, 20))
        assertEquals(hidden.left, hidden.right, 0.01f)

        val snapshot = controller.currentSnapshot()
        assertTrue(snapshot.isUnderFrozenPanes(px(400), px(0)))
        assertFalse(snapshot.isUnderFrozenPanes(px(100), px(0)))
        assertFalse(snapshot.isUnderFrozenPanes(px(750), px(0)))
    }

    @Test
    fun tileGrid_coversEveryPaneWithItsOwnPartOfTheSheet() {
        val controller = controller()
        controller.panBy(deltaXPx = -1500f, deltaYPx = -2500f)

        val snapshot = controller.currentSnapshot()
        val panes = snapshot.panes()
        assertEquals(4, panes.size)
        val tiles = controller.computeTileGrid(ViewId(0), includePrefetchRing = false)
        val tileSize = controller.tileSizePx
        panes.forEachIndexed { index, pane ->
            val own = tiles.filter { it.paneIndex == index }
            for (x in listOf(pane.left, pane.right - 1f)) for (y in listOf(pane.top, pane.bottom - 1f)) {
                val tile = own.single { x >= it.screenLeftPx && x < it.screenLeftPx + tileSize && y >= it.screenTopPx && y < it.screenTopPx + tileSize }
                val (docX, docY) = controller.screenPointToDocumentTwips(x, y)
                assertTrue("pane $index at $x,$y", tile.key.tileTwipRect.intersects(TwipRect(docX, docY, Twip(1), Twip(1))))
            }
        }
        assertTrue(controller.isVisible(rect(10, 10, 5, 5)))
        assertTrue(controller.isVisible(rect(1_800, 2_700, 5, 5)))
        assertFalse("scrolled away", controller.isVisible(rect(500, 500, 5, 5)))
    }

    @Test
    fun withoutFrozenPanes_thereIsOnePaneAndTheRingIsFetchedAhead() {
        val controller = controller(frozenWidthPx = 0, frozenHeightPx = 0)
        controller.panBy(deltaXPx = -500f, deltaYPx = -1000f)

        assertEquals(1, controller.currentSnapshot().panes().size)
        val tiles = controller.computeTileGrid(ViewId(0))
        assertTrue(tiles.all { it.paneIndex == 0 })
        assertTrue(tiles.any { it.isPrefetch })
        assertEquals(px(550) to px(1050), controller.screenPointToDocumentTwips(50f, 50f))
    }

    @Test
    fun frozenAreaThatWouldFillTheScreen_isNotKept() {
        // On a narrow phone wide frozen columns would leave nothing to scroll.
        val controller = controller(frozenWidthPx = 700)
        controller.panBy(deltaXPx = -500f, deltaYPx = 0f)

        assertEquals(px(550), controller.screenPointToDocumentTwips(50f, 50f).first)
        assertEquals("rows still are", px(50), controller.screenPointToDocumentTwips(50f, 50f).second)
    }

    @Test
    fun ensureVisible_bringsACellOutFromUnderTheFrozenRows() {
        val controller = controller()
        controller.panBy(deltaXPx = 0f, deltaYPx = -1000f)

        val after = controller.ensureVisible(rect(300, 1_020, 60, 20), marginPx = 10f)
        assertEquals(1_020f - 10f - 100f, after.scrollYPx, 0.5f)

        // A cell in the frozen rows is on screen wherever the rest is scrolled to.
        assertEquals(after.scrollYPx, controller.ensureVisible(rect(300, 20, 60, 20), marginPx = 10f).scrollYPx, 0.01f)
    }

    @Test
    fun headers_showTheFrozenColumnsFirstAndSkipHiddenOnes() {
        val controller = ViewportController(dpi = 96f).apply {
            configureDocument(rect(0, 0, 8_000, 8_000), partIndex = 0, fitToWidth = false)
            updateViewportSize(widthPx = 800, heightPx = 600, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
        // Columns of 100 px; C to E are hidden.
        val geometry = CalcSheetGeometry(
            columns = listOf(CalcSizeSpan(1, 1_500L), CalcSizeSpan(4, 0L), CalcSizeSpan(16_383, 1_500L)),
            rows = listOf(CalcSizeSpan(1_048_575, 300L)),
        )
        val calcState = CalcSpreadsheetState(sheetGeometry = geometry).withFrozenPanes(columns = 1, rows = 0)
        val layout = CalcSheetLayout(geometry)
        layout.applyFrozenPanes(calcState, controller)

        assertEquals(listOf("A", "B", "F", "G"), headers(calcState, controller).take(4))
        // One and a half columns further A stays, B is gone and F is half covered.
        controller.panBy(deltaXPx = -150f, deltaYPx = 0f)
        assertEquals(listOf("A", "F", "G"), headers(calcState, controller).take(3))

        assertEquals(rect(200, 20, 100, 20), layout.cellRect(CalcCell(column = 5, row = 1), controller))
        assertEquals(px(0), layout.cellRect(CalcCell(column = 3, row = 1), controller).width)
    }

    private fun headers(calcState: CalcSpreadsheetState, controller: ViewportController) =
        computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, controller).map { it.label }

    @Test
    fun layout_addsUpWholePixelsLikeTheEngineAndFollowsTheZoom() {
        val controller = controller(frozenWidthPx = 0, frozenHeightPx = 0)
        val layout = CalcSheetLayout(sheetGeometry())

        // 256 twips are 17.07 px: the engine paints rows of 17 px, 255 twips.
        assertEquals(255_000L, layout.at(controller).rows.startTwipOf(1_000))
        controller.setZoomMilli(2000)
        // At 200 % they are 34.13 px, cut to 34.
        assertEquals(255_000L, layout.at(controller).rows.startTwipOf(1_000))
        controller.setZoomMilli(500)
        // At 50 % 8.53 px, cut to 8: 240 twips.
        assertEquals(240_000L, layout.at(controller).rows.startTwipOf(1_000))
    }
}
