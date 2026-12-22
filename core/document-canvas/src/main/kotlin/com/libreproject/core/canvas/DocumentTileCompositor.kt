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
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.model.DocumentSession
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

        val hasInsets = snapshot.contentInsetLeftPx > 0f || snapshot.contentInsetTopPx > 0f
        if (hasInsets) {
            clipRect(
                left = snapshot.contentInsetLeftPx,
                top = snapshot.contentInsetTopPx,
                right = size.width,
                bottom = size.height,
            ) {
                drawThreePassDocumentTiles(
                    session = session,
                    snapshot = snapshot,
                    viewportController = viewportController,
                    tileCache = tileCache,
                    tileScheduler = tileScheduler,
                    canvasColors = canvasColors,
                    exactPlacements = scratchExactPlacements,
                    exactTiles = scratchExactTiles,
                )
            }
        } else {
            drawThreePassDocumentTiles(
                session = session,
                snapshot = snapshot,
                viewportController = viewportController,
                tileCache = tileCache,
                tileScheduler = tileScheduler,
                canvasColors = canvasColors,
                exactPlacements = scratchExactPlacements,
                exactTiles = scratchExactTiles,
            )
        }
    }
}

private fun DrawScope.drawThreePassDocumentTiles(
    session: DocumentSession,
    snapshot: ViewportSnapshot,
    viewportController: ViewportController,
    tileCache: HardwareBufferTileCache,
    tileScheduler: TileRenderScheduler,
    canvasColors: DocumentCanvasColors,
    exactPlacements: ArrayList<TilePlacement>,
    exactTiles: ArrayList<HardwareBufferTileCache.CachedTile>,
) {
    val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = false)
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
        val visibleBounds = viewportController.visibleDocumentTwipRect()
        val fallbacks = tileCache.findFallbackTiles(
            viewId = session.primaryViewId,
            partIndex = snapshot.partIndex,
            bounds = visibleBounds,
            currentZoomMilli = snapshot.zoomMilli,
        )
        if (fallbacks.isNotEmpty()) {
            val docRect = viewportController.documentTwipRectToScreenRect(snapshot.documentSizeTwips)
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
                    val mapped = viewportController.documentTwipRectToScreenRect(fallback.key.tileTwipRect)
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

    // Self-heal if the OS evicted tiles (e.g. TRIM_MEMORY_BACKGROUND) and resumed straight into draw.
    if (needsTileDispatch) {
        tileScheduler.scheduleDispatch()
    }
}
