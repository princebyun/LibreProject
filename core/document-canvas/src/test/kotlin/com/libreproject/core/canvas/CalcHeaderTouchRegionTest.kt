package com.libreproject.core.canvas

import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
            hitTestCalcHandle(autoFill.x, autoFill.y, overlay, controller, hitRadiusPx),
        )

        val topLeft = handles.topLeftKnobCenter
        assertNull(region(topLeft.x, topLeft.y))
        assertEquals(
            SelectionHandleKind.CELL_RANGE_TOP_LEFT,
            hitTestCalcHandle(topLeft.x, topLeft.y, overlay, controller, hitRadiusPx),
        )
    }

    private companion object {
        const val DENSITY = 2.75f
    }
}
