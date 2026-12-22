package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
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

    /** 12,000 x 60,000 twips at 96 dpi and 100 % = 800 x 4,000 px in an 800 x 1,200 px viewport. */
    private fun scrolledTallDocument(): ViewportController =
        ViewportController(dpi = 96f, tileSizePx = 256).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 0)
            updateViewportSize(widthPx = 800, heightPx = 1200, fitWidthIfUnset = false)
            panBy(deltaXPx = 0f, deltaYPx = -1_500f)
        }

    @Test
    fun configureDocument_keepsTheScrollPositionWhenOnlyTheSizeChanges() {
        val controller = scrolledTallDocument()
        assertEquals(1_500f, controller.currentSnapshot().scrollYPx, 0.01f)

        // Typing at the end grows the document by a page: the view stays where it was.
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(75_000)), partIndex = 0)
        assertEquals(1_500f, controller.currentSnapshot().scrollYPx, 0.01f)

        // The same size reported again (e.g. read-only toggled) changes nothing either.
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(75_000)), partIndex = 0)
        assertEquals(1_500f, controller.currentSnapshot().scrollYPx, 0.01f)
    }

    @Test
    fun configureDocument_clampsAKeptScrollPositionIntoAShrunkDocument() {
        val controller = scrolledTallDocument()

        // 30,000 twips = 2,000 px tall: the furthest scroll is 2,000 - 1,200 = 800 px.
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(30_000)), partIndex = 0)
        assertEquals(800f, controller.currentSnapshot().scrollYPx, 0.01f)
    }

    @Test
    fun configureDocument_startsAtTheTopForAnotherPartOrWhenAsked() {
        val controller = scrolledTallDocument()
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 1)
        assertEquals(0f, controller.currentSnapshot().scrollYPx, 0.01f)
        assertEquals(1, controller.currentSnapshot().partIndex)

        val other = scrolledTallDocument()
        other.configureDocument(
            TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)),
            partIndex = 0,
            resetScroll = true,
        )
        assertEquals(0f, other.currentSnapshot().scrollYPx, 0.01f)
    }

    @Test
    fun configureDocument_keepsTheTopLeftDocumentPointWhenFittingToWidthChangesTheZoom() {
        val controller = scrolledTallDocument()
        val topBefore = controller.screenPointToDocumentTwips(0f, 0f).second

        // Viewport 800 px, page 800 px at 100 %: fitting to width zooms out (24 px of side margin).
        controller.configureDocument(
            TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)),
            partIndex = 0,
            fitToWidth = true,
        )
        assertTrue(controller.currentSnapshot().zoomMilli < 1000)
        val topAfter = controller.screenPointToDocumentTwips(0f, 0f).second
        assertEquals(topBefore.value.toDouble(), topAfter.value.toDouble(), 20.0)
    }

    @Test
    fun revisionListener_hearsZoomThatBypassesGesturesSuchAsToolbarAndShortcuts() {
        val controller = scrolledTallDocument()
        var revisions = 0
        controller.setRevisionListener { revisions++ }

        // EditorRoute's zoom buttons and Ctrl+/Ctrl-/Ctrl+0 call only setZoomMilli: the listener is
        // what gets the surface to request tiles for the new zoom without waiting for a touch.
        controller.setZoomMilli(1_200)
        assertEquals(1, revisions)
        controller.setZoomMilli(1_000)
        assertEquals(2, revisions)

        // Keeping the caret in view and a new document size are viewport changes too.
        controller.ensureVisible(TwipRect(Twip(1_500), Twip(50_000), Twip(15), Twip(300)))
        assertEquals(3, revisions)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(75_000)), partIndex = 0)
        assertEquals(4, revisions)
    }

    @Test
    fun revisionListener_isNotToldAboutStepsThatChangeNothing() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 0)
            updateViewportSize(widthPx = 800, heightPx = 1200, fitWidthIfUnset = false)
            setZoomMilli(ViewportController.MAX_ZOOM_MILLI)
            panBy(deltaXPx = 1_000_000f, deltaYPx = 1_000_000f) // back to the top-left corner
        }
        var revisions = 0
        controller.setRevisionListener { revisions++ }

        controller.setZoomMilli(ViewportController.MAX_ZOOM_MILLI + 500) // already at the limit
        controller.panBy(deltaXPx = 300f, deltaYPx = 300f) // already at the top-left edge
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 0)
        controller.updateViewportSize(widthPx = 800, heightPx = 1200)
        assertEquals(0, revisions)

        controller.panBy(deltaXPx = 0f, deltaYPx = -300f)
        assertEquals(1, revisions)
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

    @Test
    fun contentInsets_shiftCalcOriginBelowHeadersAndPreserveCoordinateRoundTrip() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(24_000), Twip(24_000)), partIndex = 0)
        controller.updateViewportSize(widthPx = 1000, heightPx = 800, fitWidthIfUnset = false)
        controller.setContentInsets(leftPx = 88f, topPx = 52f)

        // Document origin (cell A1 top-left) starts right at (88, 52), never under headers
        val cellA1 = TwipRect(Twip.ZERO, Twip.ZERO, Twip(1280), Twip(256))
        val cellScreen = controller.documentTwipRectToScreenRect(cellA1)
        assertEquals(88f, cellScreen.left, 0.01f)
        assertEquals(52f, cellScreen.top, 0.01f)

        // First tile aligns to (88, 52) as well
        val firstTile = controller.computeTileGrid(ViewId(0), includePrefetchRing = false).first()
        assertEquals(88f, firstTile.screenLeftPx, 0.01f)
        assertEquals(52f, firstTile.screenTopPx, 0.01f)

        // Round-trip screen -> twip -> screen with insets + scroll + zoom
        controller.panBy(deltaXPx = -120f, deltaYPx = -90f)
        val focalX = 400f
        val focalY = 300f
        val beforeTwip = controller.screenPointToDocumentTwips(focalX, focalY)
        controller.zoomAt(scaleFactor = 1.5f, focalXPx = focalX, focalYPx = focalY)
        val afterTwip = controller.screenPointToDocumentTwips(focalX, focalY)
        assertEquals(beforeTwip.first.value.toDouble(), afterTwip.first.value.toDouble(), 20.0)
        assertEquals(beforeTwip.second.value.toDouble(), afterTwip.second.value.toDouble(), 20.0)

        // Scrolling back to cell A1 via ensureVisible lands clear of headers (>= inset)
        controller.ensureVisible(cellA1, marginPx = 0f)
        val a1AfterEnsure = controller.documentTwipRectToScreenRect(cellA1)
        assertTrue(a1AfterEnsure.left >= 88f - 0.1f)
        assertTrue(a1AfterEnsure.top >= 52f - 0.1f)
    }

    @Test
    fun computeTileGrid_nonIntegerTwipSpanPerTile_neverAccumulatesDriftAcrossColumnsAndRows() {
        // At 440 dpi and zoomMilli = 1137, 256 px = 736.86735... twips (fractional!)
        val dpi = 440f
        val zoomMilli = 1137
        val tilePx = 256
        val controller = ViewportController(dpi = dpi, tileSizePx = tilePx)
        val hugeDoc = TwipRect(Twip.ZERO, Twip.ZERO, Twip(1_000_000L), Twip(5_000_000L))
        controller.configureDocument(hugeDoc, partIndex = 0)
        controller.updateViewportSize(widthPx = 1080, heightPx = 1920, fitWidthIfUnset = false)
        controller.setZoomMilli(zoomMilli)
        // Pan deep into the sheet (~500 tiles across, ~4000 tiles down)
        controller.panBy(deltaXPx = -(500f * tilePx), deltaYPx = -(4_000f * tilePx))

        val placements = controller.computeTileGrid(ViewId(0), includePrefetchRing = false)
        assertTrue(placements.isNotEmpty())

        val s = controller.currentSnapshot()
        for (placement in placements) {
            val col = ((placement.screenLeftPx + s.scrollXPx) / tilePx).toLong()
            val row = ((placement.screenTopPx + s.scrollYPx) / tilePx).toLong()
            val expectedX = com.libreproject.core.common.TwipConverter.pxToTwip(col.toDouble() * tilePx, dpi, zoomMilli)
            val expectedY = com.libreproject.core.common.TwipConverter.pxToTwip(row.toDouble() * tilePx, dpi, zoomMilli)
            val expectedNextX = com.libreproject.core.common.TwipConverter.pxToTwip((col + 1).toDouble() * tilePx, dpi, zoomMilli)
            val expectedNextY = com.libreproject.core.common.TwipConverter.pxToTwip((row + 1).toDouble() * tilePx, dpi, zoomMilli)

            // Exact boundary match (old multiplication formula drifted by > 500 twips here!)
            assertEquals(expectedX.value, placement.key.tileTwipRect.x.value)
            assertEquals(expectedY.value, placement.key.tileTwipRect.y.value)
            assertEquals(expectedNextX.value, placement.key.tileTwipRect.right.value)
            assertEquals(expectedNextY.value, placement.key.tileTwipRect.bottom.value)
        }
    }

    @Test
    fun updateDpi_rescalesScrollToPreserveTopLeftDocumentPointAndNotifiesRevisionListener() {
        val controller = scrolledTallDocument() // dpi=96, scrollY=1500 px (=22,500 twips)
        val topLeftBefore = controller.screenPointToDocumentTwips(0f, 0f).second
        var revisions = 0
        controller.setRevisionListener { revisions++ }

        // Moving to a 2x density display (DeX/external monitor) updates DPI in place on the same controller.
        val updated = controller.updateDpi(192f)
        assertEquals(192f, updated.dpi, 0.01f)
        assertEquals(3_000f, updated.scrollYPx, 0.5f)
        assertEquals(1, revisions)
        val topLeftAfter = controller.screenPointToDocumentTwips(0f, 0f).second
        assertEquals(topLeftBefore.value.toDouble(), topLeftAfter.value.toDouble(), 20.0)

        // Repeating the same DPI or passing an invalid DPI does nothing and does not notify.
        controller.updateDpi(192f)
        controller.updateDpi(0f)
        controller.updateDpi(Float.NaN)
        assertEquals(1, revisions)
    }

    @Test
    fun configureDocument_fitToWidthRefitsToRealSizeWhenSurfaceWasSizedFirst() {
        // The surface reports its size before the session arrives: the first fit uses the A4 default.
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.updateViewportSize(widthPx = 1080, heightPx = 1800)
        val a4FitZoom = controller.currentSnapshot().zoomMilli

        // A 16:9 slide (28 cm = 15,875 twips) then arrives for a newly shown document.
        val slide = TwipRect(Twip.ZERO, Twip.ZERO, Twip(15_875), Twip(8_930))
        controller.configureDocument(slide, partIndex = 0, fitToWidth = true, resetScroll = true)

        val snap = controller.currentSnapshot()
        assertTrue(snap.zoomMilli < a4FitZoom)
        val slideWidthPx = controller.documentTwipRectToScreenRect(slide).width
        assertTrue("slide must fit the viewport, was $slideWidthPx px", slideWidthPx <= 1080f)
    }

    @Test
    fun configureDocument_fitToWidthBeforeSurfaceSizeFitsOnFirstViewportSize() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        val page = TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_808), Twip(16_408))
        controller.configureDocument(page, partIndex = 0, fitToWidth = true, resetScroll = true)
        controller.updateViewportSize(widthPx = 1080, heightPx = 1800)

        val pageWidthPx = controller.documentTwipRectToScreenRect(page).width
        assertTrue("page must fit the viewport, was $pageWidthPx px", pageWidthPx <= 1080f)
        assertTrue(pageWidthPx >= 1000f)
    }

    @Test
    fun configureDocument_initialZoomIsKeptWhenSurfaceIsSizedAfterwards() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        val sheet = TwipRect(Twip.ZERO, Twip.ZERO, Twip(14_000), Twip(16_000))
        controller.configureDocument(sheet, partIndex = 0, resetScroll = true, initialZoomMilli = 1_000)
        controller.updateViewportSize(widthPx = 1080, heightPx = 1800)
        assertEquals(1_000, controller.currentSnapshot().zoomMilli)

        // With the surface already sized, an explicit starting zoom applies immediately too.
        controller.configureDocument(sheet, partIndex = 0, resetScroll = true, initialZoomMilli = 50_000)
        assertEquals(ViewportController.MAX_ZOOM_MILLI, controller.currentSnapshot().zoomMilli)
    }

    @Test
    fun scrollToTop_putsTheRectBelowTheTopEdgeEvenWhenItWasVisible() {
        val controller = scrolledTallDocument()
        val heading = TwipRect(Twip(1_500), Twip(30_000), Twip(15), Twip(300))
        assertTrue(controller.isVisible(heading))
        assertEquals(2_000f - FOCUS_MARGIN_DP, controller.scrollToTop(heading).scrollYPx, 0.5f)
        // The end of the document cannot be scrolled up that far.
        val last = TwipRect(Twip(1_500), Twip(59_000), Twip(15), Twip(300))
        assertEquals(4_000f - 1_200f, controller.scrollToTop(last).scrollYPx, 0.5f)
    }

    private fun session(family: DocumentFamily, runtimeMode: EngineRuntimeMode) = DocumentSession(
        sessionId = SessionId("s"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///a"),
        workingFilePath = "/a",
        displayName = "a",
        mimeType = "",
        family = family,
        pageOrPartCount = 9,
        currentPartIndex = 0,
        parts = emptyList(),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
        runtimeMode = runtimeMode,
    )

    @Test
    fun canvasPartIndex_treatsAllPagesOfATextAsOneCanvas() {
        val text = session(DocumentFamily.WRITER, EngineRuntimeMode.FULL_LIBREOFFICE_KIT)
        assertEquals(0, canvasPartIndex(text, 7))
        assertEquals(7, canvasPartIndex(session(DocumentFamily.IMPRESS, EngineRuntimeMode.FULL_LIBREOFFICE_KIT), 7))
        // The preview engine has no such canvas: page 8 is only seen as part 7.
        assertEquals(7, canvasPartIndex(session(DocumentFamily.WRITER, EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE), 7))

        val controller = scrolledTallDocument()
        val document = TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000))
        controller.configureDocument(document, partIndex = canvasPartIndex(text, 3))
        assertEquals("the cursor went to page 4", 1_500f, controller.currentSnapshot().scrollYPx, 0.01f)
    }
}
