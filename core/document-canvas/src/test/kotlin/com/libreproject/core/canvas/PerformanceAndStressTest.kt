package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceAndStressTest {

    @Test
    fun writer1000Pages_rapidScrubAndZoom_keepsTileGridBoundedAndFast() {
        val pageHeightTwips = TwipRect.A4_PAGE.height.value // 16,838 twips
        val doc1000Pages = TwipRect(
            x = Twip.ZERO,
            y = Twip.ZERO,
            width = TwipRect.A4_PAGE.width,
            height = Twip(pageHeightTwips * 1_000L), // 16,838,000 twips
        )
        val controller = ViewportController(dpi = 160f)
        controller.configureDocument(doc1000Pages, partIndex = 0, fitToWidth = false)
        controller.updateViewportSize(widthPx = 1440, heightPx = 2560, fitWidthIfUnset = true)

        val viewId = ViewId(0)
        var maxVisibleTiles = 0
        var maxTotalTiles = 0

        val startNanos = System.nanoTime()
        for (step in 0 until 120) {
            // Scrub rapidly across all 1,000 pages while pinching between 50% and 220% zoom
            val zoomMilli = 500 + ((step * 37) % 1700)
            controller.setZoomMilli(zoomMilli)
            controller.panBy(deltaXPx = 0f, deltaYPx = -18_000f)

            val placements = controller.computeTileGrid(viewId, includePrefetchRing = true)
            val visibleCount = placements.count { !it.isPrefetch }
            maxVisibleTiles = maxOf(maxVisibleTiles, visibleCount)
            maxTotalTiles = maxOf(maxTotalTiles, placements.size)

            assertTrue("Visible tile grid should be non-empty", visibleCount > 0)
            for (p in placements) {
                assertTrue(p.key.tileTwipRect.x.value >= 0L)
                assertTrue(p.key.tileTwipRect.y.value >= 0L)
                assertTrue(p.key.tileTwipRect.width.value > 0L)
                assertTrue(p.key.tileTwipRect.height.value > 0L)
            }
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue("Visible tiles per frame must stay bounded (was $maxVisibleTiles)", maxVisibleTiles <= 96)
        assertTrue("Total tiles with prefetch ring must stay bounded (was $maxTotalTiles)", maxTotalTiles <= 144)
        assertTrue("1,000-page scrub loop should finish well under 500ms (was ${elapsedMs}ms)", elapsedMs < 500L)
    }

    @Test
    fun calc100000Rows_headerLayoutAndCustomHeights_staysFastAndExact() {
        // 50 custom row heights distributed across 100,000 rows + 30 custom column widths
        val customRows = (0 until 50).associate { i -> (i * 1999) to (420L + (i % 5) * 40L) }
        val customCols = (0 until 30).associate { i -> (i * 15) to (1800L + (i % 4) * 120L) }
        val calcState = CalcSpreadsheetState(
            sheetGeometry = sheetGeometry(customCols, customRows),
        )

        val controller = ViewportController(dpi = 96f)
        val layout = CalcSheetLayout(calcState.sheetGeometry).at(controller)
        val totalHeight = layout.rows.startTwipOf(100_000)
        val totalWidth = layout.columns.startTwipOf(500)
        controller.configureDocument(
            documentSizeTwips = TwipRect(Twip.ZERO, Twip.ZERO, Twip(totalWidth), Twip(totalHeight)),
            partIndex = 0,
            fitToWidth = false,
        )
        controller.updateViewportSize(widthPx = 1280, heightPx = 800, fitWidthIfUnset = false)
        controller.setZoomMilli(1000)

        val startNanos = System.nanoTime()
        // Inspect top, middle (~50,000), and bottom (~100,000) of 100,000-row sheet
        val topRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, calcState, controller)
        assertEquals("1", topRows.first().label)

        // Pan down ~50,000 rows (each 256 twips ≈ 17.07px at 96dpi => ~853,333px)
        controller.panBy(deltaXPx = 0f, deltaYPx = -855_000f)
        val midRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, calcState, controller)
        assertTrue("Expected row index near 50,000 (was ${midRows.first().index})", midRows.first().index in 49_500..50_500)

        // Pan all the way to the bottom near row 100,000
        controller.panBy(deltaXPx = 0f, deltaYPx = -1_500_000f)
        val bottomRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, calcState, controller)
        val bottomCols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, controller)
        assertTrue("Expected bottom rows reaching >= 99,900 (was ${bottomRows.last().index})", bottomRows.last().index >= 99_900)
        assertTrue(bottomCols.isNotEmpty())

        // Repeat 50 rapid scroll ticks near row 100,000 to verify O(customized + visible) speed
        repeat(50) {
            controller.panBy(deltaXPx = -64f, deltaYPx = 32f)
            val rows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, calcState, controller)
            val cols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, controller)
            assertTrue(rows.size <= 160 && cols.size <= 160)
        }
        val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        assertTrue("100,000-row Calc header stress should complete under 250ms (was ${elapsedMs}ms)", elapsedMs < 250L)
    }

    @Test
    fun boundedTilePool_enforcesVramCapEvictionAndTrimMemoryReclamation() {
        val releasedTokens = mutableListOf<Int>()
        val pool = BoundedTilePool<Int>(
            maxTiles = HardwareBufferTileCache.DEFAULT_MAX_TILES,
            onRelease = { releasedTokens += it },
        )

        val keys = (0 until 500).map { i ->
            TileKey(
                viewId = ViewId(0),
                partIndex = i / 100,
                zoomMilli = 1000,
                tileTwipRect = TwipRect(Twip(0L), Twip(i * 3840L), Twip(3840L), Twip(3840L)),
                pixelSize = 256,
            )
        }

        keys.forEachIndexed { idx, key -> pool.put(key, idx) }

        val bytesPerTile = 256L * 256L * 4L // 262,144 bytes
        val afterFill = pool.metrics()
        assertEquals(96, afterFill.cachedTileCount)
        assertEquals(96L * bytesPerTile, afterFill.estimatedVramBytes) // 24 MiB cap
        assertEquals(404L, afterFill.evictionCount)
        assertEquals(404, releasedTokens.size)

        // UI hidden / running low keeps only the 12 visible tiles
        val visibleKeys = keys.takeLast(12).toSet()
        assertEquals(TileTrimAction.KEEP_VISIBLE_ONLY, TileMemoryTrimPolicy.decideAction(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertEquals(TileTrimAction.KEEP_VISIBLE_ONLY, TileMemoryTrimPolicy.decideAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        val reclaimedUiHidden = pool.trimForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, visibleKeys)
        assertEquals(84, reclaimedUiHidden)

        val afterTrimVisible = pool.metrics()
        assertEquals(12, afterTrimVisible.cachedTileCount)
        assertEquals(12L * bytesPerTile, afterTrimVisible.estimatedVramBytes)
        assertEquals(84L, afterTrimVisible.trimReclaimedCount)

        // Critical / background memory pressure clears all remaining GPU buffers immediately
        assertEquals(TileTrimAction.CLEAR_ALL, TileMemoryTrimPolicy.decideAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertEquals(TileTrimAction.CLEAR_ALL, TileMemoryTrimPolicy.decideAction(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        val reclaimedCritical = pool.trimForMemoryLevel(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL, visibleKeys)
        assertEquals(12, reclaimedCritical)

        val afterCritical = pool.metrics()
        assertEquals(0, afterCritical.cachedTileCount)
        assertEquals(0L, afterCritical.estimatedVramBytes)
        assertEquals(96L, afterCritical.trimReclaimedCount)
        assertEquals(500, releasedTokens.size)
    }

    @Test
    fun adaptiveTilePool_coversQhdAnd4kGridsWithoutThrashingAndRespectsCeiling() {
        // QHD+ phone (1440x3120): visible 7x14 = 98 tiles, with 1-tile prefetch ring = 9x16 = 144 tiles
        val qhdCap = HardwareBufferTileCache.recommendedCapacityForViewport(1440, 3120, 256)
        assertTrue("QHD+ capacity ($qhdCap) must exceed 144 visible+prefetch tiles", qhdCap >= 144)
        assertTrue("QHD+ capacity ($qhdCap) must stay bounded", qhdCap <= HardwareBufferTileCache.MAX_ADAPTIVE_TILES)

        // 4K external monitor (3840x2160) stays safely capped at MAX_ADAPTIVE_TILES (256)
        val uhdCap = HardwareBufferTileCache.recommendedCapacityForViewport(3840, 2160, 256)
        assertTrue(uhdCap in 216..HardwareBufferTileCache.MAX_ADAPTIVE_TILES)

        // Resizing pool to QHD+ capacity allows caching all 144 tiles with zero evictions
        val released = mutableListOf<Int>()
        val pool = BoundedTilePool<Int>(
            maxTiles = HardwareBufferTileCache.DEFAULT_MAX_TILES,
            onRelease = { released += it },
        )
        pool.resize(qhdCap)
        repeat(144) { idx ->
            val key = TileKey(
                viewId = ViewId(0),
                partIndex = 0,
                zoomMilli = 1000,
                tileTwipRect = TwipRect(Twip((idx % 9) * 2000L), Twip((idx / 9) * 2000L), Twip(2000L), Twip(2000L)),
                pixelSize = 256,
            )
            pool.put(key, idx)
        }
        assertEquals(144, pool.metrics().cachedTileCount)
        assertEquals(0L, pool.metrics().evictionCount)

        // Shrinking pool evicts eldest entries cleanly
        val evicted = pool.resize(HardwareBufferTileCache.DEFAULT_MAX_TILES)
        assertEquals(48, evicted)
        assertEquals(96, pool.metrics().cachedTileCount)
        assertEquals(48, released.size)
    }

    @Test
    fun boundedTilePool_invalidatedTilesStayDrawableUntilTheirReRenderReplacesThem() {
        val released = mutableListOf<Int>()
        val pool = BoundedTilePool<Int>(onRelease = { released += it })
        fun key(part: Int, y: Long) = TileKey(
            viewId = ViewId(0),
            partIndex = part,
            zoomMilli = 1000,
            tileTwipRect = TwipRect(Twip(0L), Twip(y), Twip(3840L), Twip(3840L)),
            pixelSize = 256,
        )
        val typedLine = key(0, 0L)
        val untouched = key(0, 3840L * 4)
        val otherPart = key(1, 0L)
        pool.put(typedLine, 1)
        pool.put(untouched, 2)
        pool.put(otherPart, 3)

        assertEquals(1, pool.invalidate(0, TwipRect(Twip(100L), Twip(100L), Twip(500L), Twip(200L)), sequence = 1L))
        // Still drawn (no placeholder flash) but due for a re-render.
        assertEquals(1, pool.get(typedLine))
        assertFalse(pool.isFresh(typedLine))
        assertTrue(pool.isFresh(untouched))
        assertTrue(pool.isFresh(otherPart))
        assertTrue(released.isEmpty())

        // The fresh render replaces the stale tile.
        pool.put(typedLine, 4, paintedAt = 1L)
        assertTrue(pool.isFresh(typedLine))
        assertEquals(listOf(1), released)

        // A whole-part invalidation marks every tile of that part only.
        assertEquals(2, pool.invalidate(0, null, sequence = 2L))
        assertFalse(pool.isFresh(untouched))
        assertTrue(pool.isFresh(otherPart))
        assertEquals(3, pool.metrics().cachedTileCount)
    }

    @Test
    fun boundedTilePool_invalidationReportedLateSparesTilesThatAlreadyShowTheChange() {
        val pool = BoundedTilePool<Int>(maxTiles = 2, onRelease = {})
        fun key(y: Long) = TileKey(
            viewId = ViewId(0),
            partIndex = 0,
            zoomMilli = 1000,
            tileTwipRect = TwipRect(Twip(0L), Twip(y), Twip(3840L), Twip(3840L)),
            pixelSize = 256,
        )
        val paintedBefore = key(0L)
        val paintedAfter = key(3840L)
        pool.put(paintedBefore, 1, paintedAt = 6L)
        pool.put(paintedAfter, 2, paintedAt = 7L)

        assertEquals(1, pool.invalidate(0, null, sequence = 7L))
        assertFalse(pool.isFresh(paintedBefore))
        assertTrue(pool.isFresh(paintedAfter))

        // The next change makes it stale as usual, and an evicted tile is not fresh either.
        assertEquals(1, pool.invalidate(0, null, sequence = 8L))
        assertFalse(pool.isFresh(paintedAfter))
        pool.put(paintedAfter, 3, paintedAt = 8L)
        pool.put(key(3840L * 2), 4, paintedAt = 8L)
        pool.put(key(3840L * 3), 5, paintedAt = 8L)
        assertFalse(pool.isFresh(paintedAfter))
    }
}
