package com.libreproject.core.canvas

import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasGestureHelpersTest {

    @Test
    fun dropGrant_isReleasedOnlyAfterTheHandlerAndEveryImageCopyLetGo() {
        var releases = 0
        val grant = SharedReleaseLatch { releases++ }
        val handlerHold = grant.acquire()
        val firstImage = grant.acquire()
        val secondImage = grant.acquire()

        handlerHold() // the drop callback returned; both copies still running
        firstImage()
        firstImage() // a duplicate release must not count twice
        assertEquals(0, releases)
        assertFalse(grant.isReleased)

        secondImage()
        assertEquals(1, releases)
        assertTrue(grant.isReleased)
    }

    @Test
    fun dividerSlop_shrinksForThinHeadersButKeepsTheFullSlopForNormalOnes() {
        assertEquals(12f, effectiveCalcDividerSlopPx(hitSlopPx = 12f, leadingSizePx = 200f, trailingSizePx = 200f), 0.001f)
        assertEquals(5f, effectiveCalcDividerSlopPx(hitSlopPx = 12f, leadingSizePx = 20f, trailingSizePx = 200f), 0.001f)
        assertEquals(2.5f, effectiveCalcDividerSlopPx(hitSlopPx = 12f, leadingSizePx = 200f, trailingSizePx = 10f), 0.001f)
        assertEquals(0f, effectiveCalcDividerSlopPx(hitSlopPx = 12f, leadingSizePx = -4f, trailingSizePx = 200f), 0.001f)
    }

    @Test
    fun thinColumn_middleSelectsTheColumnInsteadOfGrabbingADivider() {
        val controller = ViewportController(dpi = 144f).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(50_000L), Twip(50_000L)), partIndex = 0)
            updateViewportSize(widthPx = 1000, heightPx = 1000, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
        // Column B is 300 twips = 30 px wide at 144 dpi and 100 %.
        val calcState = CalcSpreadsheetState(sheetGeometry = sheetGeometry(columns = mapOf(1 to 300L)))
        val columns = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, controller)
        val columnB = columns.first { it.index == 1 }
        val bEndPx = controller.documentTwipPointToScreenPx(
            Twip(columnB.startTwip.value + columnB.sizeTwip.value),
            Twip.ZERO,
        ).first

        // 9 px inside B: the old fixed 12 px slop grabbed B's divider; now it is B's body.
        val inside = bEndPx - 9f
        assertNull(hitTestCalcHeaderDivider(inside, CalcHeaderAxis.COLUMN, columns, controller, hitSlopPx = 12f))
        assertEquals(1, hitTestCalcHeaderCell(inside, CalcHeaderAxis.COLUMN, columns, controller)?.index)

        // Right next to the divider it is still grabbed.
        assertEquals(1, hitTestCalcHeaderDivider(bEndPx - 3f, CalcHeaderAxis.COLUMN, columns, controller, hitSlopPx = 12f)?.index)
    }
}
