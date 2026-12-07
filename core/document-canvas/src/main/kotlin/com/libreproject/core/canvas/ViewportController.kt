package com.libreproject.core.canvas

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class TilePlacement(
    val key: TileKey,
    val screenLeftPx: Float,
    val screenTopPx: Float,
    val isPrefetch: Boolean,
)

data class ScreenRectPx(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(0f)
    val height: Float get() = (bottom - top).coerceAtLeast(0f)
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f
}

data class ViewportSnapshot(
    val scrollXPx: Float,
    val scrollYPx: Float,
    val zoomMilli: Int,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val dpi: Float,
    val partIndex: Int,
    val documentSizeTwips: TwipRect,
)

/**
 * High-frequency viewport math controller separated from Compose UiState so 60/120fps
 * pan and pinch-zoom gestures trigger zero Compose recompositions.
 */
class ViewportController(
    private val dpi: Float = TwipConverter.DEFAULT_BASE_DPI,
    private val tileSizePx: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE,
) {
    @Volatile
    private var snapshot = ViewportSnapshot(
        scrollXPx = 0f,
        scrollYPx = 0f,
        zoomMilli = TwipConverter.ZOOM_100_MILLI,
        viewportWidthPx = 0,
        viewportHeightPx = 0,
        dpi = dpi,
        partIndex = 0,
        documentSizeTwips = TwipRect.A4_PAGE,
    )

    @Volatile
    private var revisionListener: (() -> Unit)? = null

    fun setRevisionListener(listener: (() -> Unit)?) {
        revisionListener = listener
    }

    fun currentSnapshot(): ViewportSnapshot = snapshot

    /**
     * Publishes [next] and tells the listener, which repaints and re-requests tiles; a step that
     * changed nothing (a pan held at the edge, a zoom already at its limit) does not notify.
     */
    private fun updateSnapshot(next: ViewportSnapshot): ViewportSnapshot {
        if (next == snapshot) return next
        snapshot = next
        revisionListener?.invoke()
        return next
    }

    /**
     * Sets the document size and the shown part. Only another part (or [resetScroll], for another
     * document) starts again at the top-left: the engine reports a new size whenever the content
     * grows or shrinks, e.g. on every line typed at the end of a page, and that must not throw the
     * view back to the start. The kept position is clamped to the new bounds.
     */
    fun configureDocument(
        documentSizeTwips: TwipRect,
        partIndex: Int,
        fitToWidth: Boolean = false,
        resetScroll: Boolean = false,
    ) {
        val current = snapshot
        val safeDoc = if (documentSizeTwips.isEmpty) TwipRect.A4_PAGE else documentSizeTwips
        var nextZoom = current.zoomMilli
        if (fitToWidth && current.viewportWidthPx > 0) {
            nextZoom = computeFitWidthZoomMilli(safeDoc, current.viewportWidthPx, current.dpi)
        }
        val startOver = resetScroll || partIndex != current.partIndex
        // Scroll is in pixels at the current zoom: rescale it so the same document point stays at
        // the top-left when fitting to width changes the zoom.
        val zoomRatio = nextZoom.toFloat() / current.zoomMilli.toFloat()
        updateSnapshot(
            current.copy(
                documentSizeTwips = safeDoc,
                partIndex = partIndex,
                zoomMilli = nextZoom,
                scrollXPx = if (startOver) 0f else current.scrollXPx * zoomRatio,
                scrollYPx = if (startOver) 0f else current.scrollYPx * zoomRatio,
            ).clamped(),
        )
    }

    fun updateViewportSize(widthPx: Int, heightPx: Int, fitWidthIfUnset: Boolean = true) {
        if (widthPx <= 0 || heightPx <= 0) return
        val current = snapshot
        val wasUnset = current.viewportWidthPx == 0
        val nextZoom = if (wasUnset && fitWidthIfUnset) {
            computeFitWidthZoomMilli(current.documentSizeTwips, widthPx, current.dpi)
        } else {
            current.zoomMilli
        }
        updateSnapshot(
            current.copy(
                viewportWidthPx = widthPx,
                viewportHeightPx = heightPx,
                zoomMilli = nextZoom,
            ).clamped(),
        )
    }

    fun panBy(deltaXPx: Float, deltaYPx: Float): ViewportSnapshot {
        val current = snapshot
        return updateSnapshot(
            current.copy(
                scrollXPx = current.scrollXPx - deltaXPx,
                scrollYPx = current.scrollYPx - deltaYPx,
            ).clamped(),
        )
    }

    fun zoomAt(scaleFactor: Float, focalXPx: Float, focalYPx: Float): ViewportSnapshot {
        if (scaleFactor <= 0f || scaleFactor.isNaN()) return snapshot
        val current = snapshot
        val targetZoom = (current.zoomMilli * scaleFactor)
            .roundToInt()
            .coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI)
        if (targetZoom == current.zoomMilli) return current

        val ratio = targetZoom.toFloat() / current.zoomMilli.toFloat()
        val docFocalX = current.scrollXPx + focalXPx
        val docFocalY = current.scrollYPx + focalYPx
        val nextScrollX = (docFocalX * ratio) - focalXPx
        val nextScrollY = (docFocalY * ratio) - focalYPx

        return updateSnapshot(
            current.copy(
                zoomMilli = targetZoom,
                scrollXPx = nextScrollX,
                scrollYPx = nextScrollY,
            ).clamped(),
        )
    }

    fun setZoomMilli(zoomMilli: Int): ViewportSnapshot {
        val current = snapshot
        val centerX = current.viewportWidthPx / 2f
        val centerY = current.viewportHeightPx / 2f
        val factor = zoomMilli.coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI).toFloat() / current.zoomMilli.toFloat()
        return zoomAt(factor, centerX, centerY)
    }

    /**
     * Scrolls as little as possible so [rect] (plus [marginPx] around it) is inside the viewport;
     * a rect taller/wider than the viewport is aligned to its top/left. Used to keep the caret or
     * the active cell visible when the keyboard shrinks the canvas.
     */
    fun ensureVisible(rect: TwipRect, marginPx: Float = 0f): ViewportSnapshot {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return s
        val left = TwipConverter.twipToPx(rect.x, s.dpi, s.zoomMilli)
        val top = TwipConverter.twipToPx(rect.y, s.dpi, s.zoomMilli)
        val right = left + TwipConverter.twipToPx(Twip(rect.width.value.coerceAtLeast(0L)), s.dpi, s.zoomMilli)
        val bottom = top + TwipConverter.twipToPx(Twip(rect.height.value.coerceAtLeast(0L)), s.dpi, s.zoomMilli)
        var scrollX = s.scrollXPx
        var scrollY = s.scrollYPx
        if (bottom + marginPx > scrollY + s.viewportHeightPx) scrollY = bottom + marginPx - s.viewportHeightPx
        if (top - marginPx < scrollY) scrollY = top - marginPx
        if (right + marginPx > scrollX + s.viewportWidthPx) scrollX = right + marginPx - s.viewportWidthPx
        if (left - marginPx < scrollX) scrollX = left - marginPx
        if (scrollX == s.scrollXPx && scrollY == s.scrollYPx) return s
        return updateSnapshot(s.copy(scrollXPx = scrollX, scrollYPx = scrollY).clamped())
    }

    fun screenPointToDocumentTwips(screenXPx: Float, screenYPx: Float): Pair<Twip, Twip> {
        val s = snapshot
        val docPxX = s.scrollXPx + screenXPx
        val docPxY = s.scrollYPx + screenYPx
        return TwipConverter.pxToTwip(docPxX, s.dpi, s.zoomMilli) to
            TwipConverter.pxToTwip(docPxY, s.dpi, s.zoomMilli)
    }

    fun documentTwipPointToScreenPx(xTwip: Twip, yTwip: Twip): Pair<Float, Float> {
        val s = snapshot
        val screenX = TwipConverter.twipToPx(xTwip, s.dpi, s.zoomMilli) - s.scrollXPx
        val screenY = TwipConverter.twipToPx(yTwip, s.dpi, s.zoomMilli) - s.scrollYPx
        return screenX to screenY
    }

    fun documentTwipRectToScreenRect(rect: TwipRect): ScreenRectPx {
        val s = snapshot
        val left = TwipConverter.twipToPx(rect.x, s.dpi, s.zoomMilli) - s.scrollXPx
        val top = TwipConverter.twipToPx(rect.y, s.dpi, s.zoomMilli) - s.scrollYPx
        val width = TwipConverter.twipToPx(rect.width, s.dpi, s.zoomMilli)
        val height = TwipConverter.twipToPx(rect.height, s.dpi, s.zoomMilli)
        return ScreenRectPx(
            left = left,
            top = top,
            right = left + width,
            bottom = top + height,
        )
    }

    fun visibleDocumentTwipRect(): TwipRect {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return TwipRect.EMPTY
        return TwipConverter.pxRectToTwipRect(
            leftPx = s.scrollXPx.coerceAtLeast(0f),
            topPx = s.scrollYPx.coerceAtLeast(0f),
            widthPx = s.viewportWidthPx.toFloat(),
            heightPx = s.viewportHeightPx.toFloat(),
            dpi = s.dpi,
            zoomMilli = s.zoomMilli,
        )
    }

    /**
     * Computes aligned 256x256 tiles covering the visible viewport plus an optional
     * 1-tile speculative prefetch ring.
     */
    fun computeTileGrid(viewId: ViewId, includePrefetchRing: Boolean = true): List<TilePlacement> {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return emptyList()

        val docWidthPx = TwipConverter.twipToPx(s.documentSizeTwips.width, s.dpi, s.zoomMilli)
        val docHeightPx = TwipConverter.twipToPx(s.documentSizeTwips.height, s.dpi, s.zoomMilli)
        val maxCol = maxOf(0, ceil(docWidthPx / tileSizePx).toInt() - 1)
        val maxRow = maxOf(0, ceil(docHeightPx / tileSizePx).toInt() - 1)

        val visStartCol = floor(s.scrollXPx / tileSizePx).toInt().coerceIn(0, maxCol)
        val visEndCol = floor((s.scrollXPx + s.viewportWidthPx) / tileSizePx).toInt().coerceIn(0, maxCol)
        val visStartRow = floor(s.scrollYPx / tileSizePx).toInt().coerceIn(0, maxRow)
        val visEndRow = floor((s.scrollYPx + s.viewportHeightPx) / tileSizePx).toInt().coerceIn(0, maxRow)

        val ring = if (includePrefetchRing) 1 else 0
        val startCol = (visStartCol - ring).coerceAtLeast(0)
        val endCol = (visEndCol + ring).coerceAtMost(maxCol)
        val startRow = (visStartRow - ring).coerceAtLeast(0)
        val endRow = (visEndRow + ring).coerceAtMost(maxRow)

        val tileTwipSpan = TwipConverter.pixelSizeToTwipSpan(tileSizePx, s.dpi, s.zoomMilli)
        val placements = ArrayList<TilePlacement>((endCol - startCol + 1) * (endRow - startRow + 1))

        for (row in startRow..endRow) {
            for (col in startCol..endCol) {
                val isPrefetch = col < visStartCol || col > visEndCol || row < visStartRow || row > visEndRow
                val tileXTwips = Twip(col.toLong() * tileTwipSpan.value)
                val tileYTwips = Twip(row.toLong() * tileTwipSpan.value)
                val key = TileKey(
                    viewId = viewId,
                    partIndex = s.partIndex,
                    zoomMilli = s.zoomMilli,
                    tileTwipRect = TwipRect(tileXTwips, tileYTwips, tileTwipSpan, tileTwipSpan),
                    pixelSize = tileSizePx,
                )
                placements += TilePlacement(
                    key = key,
                    screenLeftPx = (col * tileSizePx) - s.scrollXPx,
                    screenTopPx = (row * tileSizePx) - s.scrollYPx,
                    isPrefetch = isPrefetch,
                )
            }
        }
        return placements
    }

    private fun computeFitWidthZoomMilli(docSize: TwipRect, viewportWidthPx: Int, dpi: Float): Int {
        val baseDocWidthPx = TwipConverter.twipToPx(docSize.width, dpi, TwipConverter.ZOOM_100_MILLI)
        if (baseDocWidthPx <= 0f) return TwipConverter.ZOOM_100_MILLI
        val usableWidth = (viewportWidthPx - 24f).coerceAtLeast(120f)
        val rawZoom = ((usableWidth / baseDocWidthPx) * 1000f).roundToInt()
        return rawZoom.coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI)
    }

    private fun ViewportSnapshot.clamped(): ViewportSnapshot {
        val docWidthPx = TwipConverter.twipToPx(documentSizeTwips.width, dpi, zoomMilli)
        val docHeightPx = TwipConverter.twipToPx(documentSizeTwips.height, dpi, zoomMilli)

        val clampedX = if (docWidthPx <= viewportWidthPx) {
            -((viewportWidthPx - docWidthPx) / 2f)
        } else {
            scrollXPx.coerceIn(0f, (docWidthPx - viewportWidthPx).coerceAtLeast(0f))
        }

        val clampedY = if (docHeightPx <= viewportHeightPx) {
            -((viewportHeightPx - docHeightPx) / 2f)
        } else {
            scrollYPx.coerceIn(0f, (docHeightPx - viewportHeightPx).coerceAtLeast(0f))
        }

        return copy(scrollXPx = clampedX, scrollYPx = clampedY)
    }

    companion object {
        const val MIN_ZOOM_MILLI = 250
        const val MAX_ZOOM_MILLI = 4000
    }
}
