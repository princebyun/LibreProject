package com.libreproject.core.canvas

import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasR4EnhancementsTest {

    @Test
    fun viewportController_prefetchDocumentTwipRects_expandsByOneTileRingAndClampsAtZero() {
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        controller.updateViewportSize(512, 512, fitWidthIfUnset = false)
        controller.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(40_000L), Twip(40_000L)), partIndex = 0)
        controller.panBy(deltaXPx = -512f, deltaYPx = -512f)

        val visible = controller.visibleDocumentTwipRect()
        val prefetch = controller.prefetchDocumentTwipRects(ringTiles = 1).single()
        assertTrue(prefetch.x.value < visible.x.value)
        assertTrue(prefetch.y.value < visible.y.value)
        assertTrue(prefetch.right.value > visible.right.value)
        assertTrue(prefetch.bottom.value > visible.bottom.value)

        // At scroll (0, 0), origin clamps cleanly at 0 without going negative.
        controller.panBy(deltaXPx = 50_000f, deltaYPx = 50_000f)
        val clamped = controller.prefetchDocumentTwipRects(ringTiles = 1).single()
        assertEquals(0L, clamped.x.value)
        assertEquals(0L, clamped.y.value)
    }

    @Test
    fun boundedTilePool_findIntersectingFallbackTiles_ordersFarthestToClosestAndTieBreaksHigherZoomLast() {
        val pool = BoundedTilePool<String>(maxTiles = 16, onRelease = {})
        val rect = TwipRect(Twip(0L), Twip(0L), Twip(4000L), Twip(4000L))
        val farRect = TwipRect(Twip(20_000L), Twip(20_000L), Twip(4000L), Twip(4000L))

        val kZoom500 = TileKey(ViewId(0), 0, zoomMilli = 500, tileTwipRect = rect, pixelSize = 256)
        val kZoom800 = TileKey(ViewId(0), 0, zoomMilli = 800, tileTwipRect = rect, pixelSize = 256)
        val kZoom1200 = TileKey(ViewId(0), 0, zoomMilli = 1200, tileTwipRect = rect, pixelSize = 256)
        val kZoom1000Same = TileKey(ViewId(0), 0, zoomMilli = 1000, tileTwipRect = rect, pixelSize = 256)
        val kOtherPart = TileKey(ViewId(0), 1, zoomMilli = 800, tileTwipRect = rect, pixelSize = 256)
        val kNonIntersecting = TileKey(ViewId(0), 0, zoomMilli = 800, tileTwipRect = farRect, pixelSize = 256)

        pool.put(kZoom500, "z500")
        pool.put(kZoom800, "z800")
        pool.put(kZoom1200, "z1200")
        pool.put(kZoom1000Same, "z1000")
        pool.put(kOtherPart, "part1")
        pool.put(kNonIntersecting, "far")

        val fallbacks = pool.findIntersectingFallbackTiles(
            viewId = ViewId(0),
            partIndex = 0,
            currentZoomMilli = 1000,
            bounds = rect,
        )
        // Expected painter's order for currentZoom=1000:
        // 500 (delta=500, drawn first) -> 800 (delta=200, lower zoom) -> 1200 (delta=200, higher zoom last = sharpest)
        assertEquals(listOf("z500", "z800", "z1200"), fallbacks.map { it.second })
    }

    @Test
    fun isDoubleTapMatch_enforcesTimeWindowAndDistanceSlop() {
        assertTrue(
            isDoubleTapMatch(
                previousTimeMs = 1_000L,
                previousX = 100f,
                previousY = 100f,
                currentTimeMs = 1_180L,
                currentX = 112f,
                currentY = 105f,
                minIntervalMs = 40L,
                maxIntervalMs = 300L,
                maxDistancePx = 48f,
            ),
        )
        assertFalse(
            "Too slow (> maxIntervalMs) must not match",
            isDoubleTapMatch(1_000L, 100f, 100f, 1_450L, 102f, 102f, 40L, 300L, 48f),
        )
        assertFalse(
            "Too far (> maxDistancePx) must not match",
            isDoubleTapMatch(1_000L, 100f, 100f, 1_150L, 200f, 100f, 40L, 300L, 48f),
        )
        assertFalse(
            "No prior tap (previousTimeMs == 0) must not match",
            isDoubleTapMatch(0L, 0f, 0f, 100L, 0f, 0f, 40L, 300L, 48f),
        )
    }

    @Test
    fun calcAxisLayoutIndex_matchesLinearPrefixSumsAndBinarySearchesLargeRowCounts() {
        val custom = mapOf(2 to 500L, 5 to 100L, 50 to 900L, 10_000 to 1200L)
        val defaultSize = 256L
        val index = CalcAxisLayoutIndex(CalcHeaderAxis.ROW, sizeSpans(custom, defaultSize, lastIndex = 1_048_575))

        for (i in listOf(0, 1, 2, 3, 5, 6, 49, 50, 51, 9_999, 10_000, 10_001, 50_000)) {
            assertEquals(
                "startTwipOf($i) mismatch",
                i * defaultSize + custom.filterKeys { it < i }.values.sumOf { it - defaultSize },
                index.startTwipOf(i),
            )
        }
        val row50Start = index.startTwipOf(50)
        assertEquals(50, index.firstVisibleIndex(row50Start))
        assertEquals(50, index.firstVisibleIndex(row50Start + 899L))
        assertEquals(51, index.firstVisibleIndex(row50Start + 900L))

        val row50kStart = index.startTwipOf(50_000)
        assertEquals(50_000, index.firstVisibleIndex(row50kStart + 10L))

        assertEquals(
            CalcHeaderGestureOutcome.SELECT_HEADER,
            decideCalcHeaderGestureOutcome(completedCleanly = true, isResizing = false, movedBeyondTapSlop = false),
        )
        assertEquals(
            CalcHeaderGestureOutcome.IGNORE,
            decideCalcHeaderGestureOutcome(completedCleanly = true, isResizing = false, movedBeyondTapSlop = true),
        )
        assertEquals(
            CalcHeaderGestureOutcome.RESIZE_HEADER,
            decideCalcHeaderGestureOutcome(completedCleanly = true, isResizing = true, movedBeyondTapSlop = true),
        )
        assertEquals(
            CalcHeaderGestureOutcome.IGNORE,
            decideCalcHeaderGestureOutcome(completedCleanly = false, isResizing = false, movedBeyondTapSlop = false),
        )
    }

    @Test
    fun imeSelectionSnapshot_andCursorAnchorGeometry_preserveHangulCompositionAndClampVisibility() {
        val composing = computeImeSelectionSnapshot("한", isComposing = true)
        assertEquals(ImeSelectionSnapshot(1, 1, 0, 1), composing)

        val idle = computeImeSelectionSnapshot("", isComposing = false)
        assertEquals(ImeSelectionSnapshot(0, 0, -1, -1), idle)

        val onScreen = computeCursorAnchorGeometry(
            screenRect = ScreenRectPx(left = 120f, top = 80f, right = 122f, bottom = 84f),
            viewWidthPx = 1080,
            viewHeightPx = 1920,
            minHeightPx = 24f,
        )
        assertEquals(120f, onScreen.horizontalPx, 0.01f)
        assertEquals(80f, onScreen.topPx, 0.01f)
        assertEquals(104f, onScreen.bottomPx, 0.01f)
        assertTrue(onScreen.isVisible)

        val offScreen = computeCursorAnchorGeometry(
            screenRect = ScreenRectPx(left = -40f, top = 80f, right = -38f, bottom = 104f),
            viewWidthPx = 1080,
            viewHeightPx = 1920,
            minHeightPx = 24f,
        )
        assertFalse(offScreen.isVisible)
    }
}
