package com.libreproject.core.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TwipRect
import kotlin.math.roundToInt

/**
 * Pure Compose Draw-Phase 3-pass tile compositor (ADR-04).
 * Reads [viewportRevisionProvider] and [tileRevisionProvider] strictly inside [Canvas] draw scope
 * so 60/120fps pan/zoom and streaming tile completions trigger zero Compose recompositions and
 * stay strictly clipped inside the canvas bounds (`Modifier.clipToBounds()`).
 */
@Composable
internal fun DocumentTilesCanvas(
    session: DocumentSession,
    viewportController: ViewportController,
    tileCache: HardwareBufferTileCache,
    tileScheduler: TileRenderScheduler,
    canvasColors: DocumentCanvasColors,
    viewportRevisionProvider: () -> Long,
    tileRevisionProvider: () -> Long,
    scratchExactPlacements: ArrayList<TilePlacement>,
    scratchExactTiles: ArrayList<HardwareBufferTileCache.CachedTile>,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        // Subscribe strictly in draw phase (ADR-02: zero recompositions).
        viewportRevisionProvider()
        tileRevisionProvider()

        // Bounded desk fill (never unbounded native canvas.drawColor).
        drawRect(color = canvasColors.desk, topLeft = Offset.Zero, size = size)

        val snapshot = viewportController.currentSnapshot()
        if (snapshot.viewportWidthPx <= 0 || snapshot.viewportHeightPx <= 0) return@Canvas

        var needsTileDispatch = false
        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = false)
        val panes = snapshot.panes()
        val hasInsets = snapshot.contentInsetLeftPx > 0f || snapshot.contentInsetTopPx > 0f
        for ((index, pane) in panes.withIndex()) {
            val panePlacements = if (panes.size == 1) placements else placements.filter { it.paneIndex == index }
            val drawPane: DrawScope.() -> Unit = {
                val missing = drawThreePassDocumentTiles(
                    session = session,
                    snapshot = snapshot,
                    pane = pane,
                    placements = panePlacements,
                    tileCache = tileCache,
                    tileScheduler = tileScheduler,
                    canvasColors = canvasColors,
                    exactPlacements = scratchExactPlacements,
                    exactTiles = scratchExactTiles,
                )
                if (missing) needsTileDispatch = true
            }
            if (hasInsets || panes.size > 1) {
                clipRect(left = pane.left, top = pane.top, right = pane.right, bottom = pane.bottom, block = drawPane)
            } else {
                drawPane()
            }
        }

        // Self-heal if the OS evicted tiles (e.g. TRIM_MEMORY_BACKGROUND) and resumed straight into draw.
        if (needsTileDispatch) {
            tileScheduler.scheduleDispatch()
        }
    }
}

/** Draws one pane; `true` when a tile it shows is missing and should be requested. */
private fun DrawScope.drawThreePassDocumentTiles(
    session: DocumentSession,
    snapshot: ViewportSnapshot,
    pane: ViewportPane,
    placements: List<TilePlacement>,
    tileCache: HardwareBufferTileCache,
    tileScheduler: TileRenderScheduler,
    canvasColors: DocumentCanvasColors,
    exactPlacements: ArrayList<TilePlacement>,
    exactTiles: ArrayList<HardwareBufferTileCache.CachedTile>,
): Boolean {
    exactPlacements.clear()
    exactTiles.clear()
    var hasMissingVisible = false
    var needsTileDispatch = false

    // Pass 1: partition cached exact tiles and paint placeholders for missing tiles.
    for (i in placements.indices) {
        val placement = placements[i]
        val cached = tileCache.get(placement.key)
        val image = cached?.imageBitmap
        if (cached != null && image != null && cached.bitmap?.isRecycled != true) {
            exactPlacements.add(placement)
            exactTiles.add(cached)
        } else {
            hasMissingVisible = true
            if (tileScheduler.shouldRequestTile(placement.key)) {
                needsTileDispatch = true
            }
            val tileSize = placement.key.pixelSize.toFloat()
            val topLeft = Offset(placement.screenLeftPx, placement.screenTopPx)
            val tileBoxSize = Size(tileSize, tileSize)
            drawRect(color = canvasColors.tilePlaceholder, topLeft = topLeft, size = tileBoxSize)
            drawRect(color = canvasColors.tileBorder, topLeft = topLeft, size = tileBoxSize, style = Stroke(width = 1f))
        }
    }

    // Pass 2: draw prior-zoom cached tiles scaled into place so pinch-zoom never flickers placeholders.
    if (hasMissingVisible) {
        val visibleBounds = snapshot.documentRectOf(pane)
        val fallbacks = tileCache.findFallbackTiles(
            viewId = session.primaryViewId,
            partIndex = snapshot.partIndex,
            bounds = visibleBounds,
            currentZoomMilli = snapshot.zoomMilli,
        )
        if (fallbacks.isNotEmpty()) {
            val docRect = snapshot.screenRectIn(pane, snapshot.documentSizeTwips)
            clipRect(
                left = docRect.left,
                top = docRect.top,
                right = docRect.right,
                bottom = docRect.bottom,
            ) {
                for (i in fallbacks.indices) {
                    val fallback = fallbacks[i]
                    val image = fallback.imageBitmap ?: continue
                    if (fallback.bitmap?.isRecycled == true) continue
                    val mapped = snapshot.screenRectIn(pane, fallback.key.tileTwipRect)
                    val dstLeft = mapped.left.roundToInt()
                    val dstTop = mapped.top.roundToInt()
                    val dstW = mapped.right.roundToInt() - dstLeft
                    val dstH = mapped.bottom.roundToInt() - dstTop
                    if (dstW > 0 && dstH > 0) {
                        drawImage(
                            image = image,
                            dstOffset = IntOffset(dstLeft, dstTop),
                            dstSize = IntSize(dstW, dstH),
                            filterQuality = FilterQuality.Low,
                        )
                    }
                }
            }
        }
    }

    // Pass 3: crisp pixel-aligned exact-zoom tiles paint over any fallback backdrop.
    for (i in exactPlacements.indices) {
        val placement = exactPlacements[i]
        val cached = exactTiles[i]
        val image = cached.imageBitmap ?: continue
        if (cached.bitmap?.isRecycled == true) continue
        val tilePx = placement.key.pixelSize
        drawImage(
            image = image,
            dstOffset = IntOffset(placement.screenLeftPx.roundToInt(), placement.screenTopPx.roundToInt()),
            dstSize = IntSize(tilePx, tilePx),
            filterQuality = FilterQuality.None,
        )
    }
    // Kept until the next draw, they would hold tiles the cache dropped (memory trim, hidden window).
    exactPlacements.clear()
    exactTiles.clear()

    return needsTileDispatch
}

/** Where [rect] lies when all of the document scrolls with [pane]; the caller clips to the pane. */
private fun ViewportSnapshot.screenRectIn(pane: ViewportPane, rect: TwipRect): ScreenRectPx {
    val left = TwipConverter.twipToPx(rect.x, dpi, zoomMilli) - pane.scrollXPx + contentInsetLeftPx
    val top = TwipConverter.twipToPx(rect.y, dpi, zoomMilli) - pane.scrollYPx + contentInsetTopPx
    return ScreenRectPx(
        left = left,
        top = top,
        right = left + TwipConverter.twipToPx(rect.width, dpi, zoomMilli),
        bottom = top + TwipConverter.twipToPx(rect.height, dpi, zoomMilli),
    )
}
