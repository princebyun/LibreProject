package com.libreproject.core.canvas

import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportControllerTest {

    @Test
    fun updateViewportSize_fitsDocumentWidthAndComputesAlignedTileGrid() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.configureDocument(TwipRect.A4_PAGE, partIndex = 0)
        controller.updateViewportSize(widthPx = 820, heightPx = 1200)

        val snap = controller.currentSnapshot()
        assertTrue(snap.zoomMilli in ViewportController.MIN_ZOOM_MILLI..ViewportController.MAX_ZOOM_MILLI)

        val tiles = controller.computeTileGrid(ViewId(0), includePrefetchRing = true)
        assertTrue(tiles.isNotEmpty())
        assertTrue(tiles.any { !it.isPrefetch })
    }

    @Test
    fun zoomAt_preservesDocumentCoordinateUnderFocalPoint() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(24000), Twip(24000)), partIndex = 0)
        controller.updateViewportSize(widthPx = 800, heightPx = 800, fitWidthIfUnset = false)
        controller.panBy(deltaXPx = -200f, deltaYPx = -150f)

        val focalX = 320f
        val focalY = 260f
        val beforeTwips = controller.screenPointToDocumentTwips(focalX, focalY)

        controller.zoomAt(scaleFactor = 2.0f, focalXPx = focalX, focalYPx = focalY)
        val afterTwips = controller.screenPointToDocumentTwips(focalX, focalY)

        assertEquals(beforeTwips.first.value.toDouble(), afterTwips.first.value.toDouble(), 20.0)
        assertEquals(beforeTwips.second.value.toDouble(), afterTwips.second.value.toDouble(), 20.0)
    }

    @Test
    fun ensureVisible_scrollsTheCaretAboveTheShrunkViewportAndLeavesVisibleOnesAlone() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 0)
        controller.updateViewportSize(widthPx = 800, heightPx = 1200, fitWidthIfUnset = false)
        // At 96 dpi and 100 %, 15 twips = 1 px. A caret 900-920 px down is visible...
        val caret = TwipRect(Twip(1_500), Twip(13_500), Twip(15), Twip(300))
        val before = controller.currentSnapshot()
        assertEquals(before, controller.ensureVisible(caret, marginPx = 24f))

        // ...until the keyboard leaves only 600 px: scrolled just enough, margin included.
        controller.updateViewportSize(widthPx = 800, heightPx = 600, fitWidthIfUnset = false)
        val after = controller.ensureVisible(caret, marginPx = 24f)
        assertEquals(920f + 24f - 600f, after.scrollYPx, 0.5f)
        assertEquals(0f, after.scrollXPx, 0.01f)
        val onScreen = controller.documentTwipRectToScreenRect(caret)
        assertTrue(onScreen.top >= 0f && onScreen.bottom <= 600f)

        // A caret above the viewport scrolls up to it.
        val upper = TwipRect(Twip(1_500), Twip(1_500), Twip(15), Twip(300))
        assertEquals(100f - 24f, controller.ensureVisible(upper, marginPx = 24f).scrollYPx, 0.5f)
    }

    @Test
    fun zoomClampsWithinMinAndMaxBounds() {
        val controller = ViewportController(dpi = 96f)
        controller.updateViewportSize(1000, 1000, fitWidthIfUnset = false)

        assertEquals(ViewportController.MAX_ZOOM_MILLI, controller.setZoomMilli(99_999).zoomMilli)
        assertEquals(ViewportController.MIN_ZOOM_MILLI, controller.setZoomMilli(10).zoomMilli)
    }

    @Test
    fun documentTwipToScreenPx_roundTripsAccuratelyWithScrollAndZoom() {
        val controller = ViewportController(dpi = 144f)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(28800), Twip(28800)), partIndex = 0)
        controller.updateViewportSize(widthPx = 1000, heightPx = 1200, fitWidthIfUnset = false)
        controller.setZoomMilli(1500)
        controller.panBy(deltaXPx = -240f, deltaYPx = -180f)

        val originalScreenX = 415f
        val originalScreenY = 530f
        val (twipX, twipY) = controller.screenPointToDocumentTwips(originalScreenX, originalScreenY)
        val (roundTripX, roundTripY) = controller.documentTwipPointToScreenPx(twipX, twipY)

        assertEquals(originalScreenX, roundTripX, 0.5f)
        assertEquals(originalScreenY, roundTripY, 0.5f)

        val rect = TwipRect(twipX, twipY, Twip(1440), Twip(720))
        val screenRect = controller.documentTwipRectToScreenRect(rect)
        // 1440 twips = 1 inch -> at 144 dpi & 1.5x zoom = 216 px
        assertEquals(originalScreenX, screenRect.left, 0.5f)
        assertEquals(originalScreenY, screenRect.top, 0.5f)
        assertEquals(216f, screenRect.width, 0.5f)
        assertEquals(108f, screenRect.height, 0.5f)
    }
}
