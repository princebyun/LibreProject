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
    /** Which of [ViewportSnapshot.panes] the tile is drawn in. */
    val paneIndex: Int = 0,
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

/** Whether filling this rect leaves a mark on a canvas of the given size; an outline reaches further out. */
internal fun ScreenRectPx.isOnCanvas(canvasWidthPx: Float, canvasHeightPx: Float): Boolean =
    width > 0f && height > 0f && right > 0f && bottom > 0f && left < canvasWidthPx && top < canvasHeightPx

data class ViewportSnapshot(
    val scrollXPx: Float,
    val scrollYPx: Float,
    val zoomMilli: Int,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val dpi: Float,
    val partIndex: Int,
    val documentSizeTwips: TwipRect,
    val contentInsetLeftPx: Float = 0f,
    val contentInsetTopPx: Float = 0f,
    /** Size of the frozen Calc columns and rows, zero when nothing is frozen. */
    val frozenWidthTwips: Twip = Twip.ZERO,
    val frozenHeightTwips: Twip = Twip.ZERO,
)

/**
 * High-frequency viewport math controller separated from Compose UiState so 60/120fps
 * pan and pinch-zoom gestures trigger zero Compose recompositions.
 */
class ViewportController(
    private val dpi: Float = TwipConverter.DEFAULT_BASE_DPI,
    val tileSizePx: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE,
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

    /**
     * Set when [configureDocument] chose an explicit starting zoom: the first [updateViewportSize]
     * then keeps it instead of fitting the width.
     */
    @Volatile
    private var explicitInitialZoom = false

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
     * Updates the base display DPI in place (e.g. when moving between phone, external display or
     * Samsung DeX without recreating the Activity) so the same controller instance survives and
     * the top-left document point stays anchored.
     */
    fun updateDpi(newDpi: Float): ViewportSnapshot {
        if (newDpi <= 0f || newDpi.isNaN()) return snapshot
        val current = snapshot
        if (current.dpi == newDpi) return current
        val ratio = newDpi / current.dpi
        return updateSnapshot(
            current.copy(
                dpi = newDpi,
                scrollXPx = current.scrollXPx * ratio,
                scrollYPx = current.scrollYPx * ratio,
            ).clamped(),
        )
    }

    /**
     * Reserves leading/top chrome space (e.g. Calc row/column headers) so document coordinate (0, 0)
     * begins below/beside the headers instead of underneath them.
     */
    fun setContentInsets(leftPx: Float, topPx: Float): ViewportSnapshot {
        val safeLeft = leftPx.coerceAtLeast(0f)
        val safeTop = topPx.coerceAtLeast(0f)
        val current = snapshot
        if (current.contentInsetLeftPx == safeLeft && current.contentInsetTopPx == safeTop) return current
        return updateSnapshot(
            current.copy(
                contentInsetLeftPx = safeLeft,
                contentInsetTopPx = safeTop,
            ).clamped(),
        )
    }

    /** Keeps the first [width] and [height] of the sheet in place while the rest scrolls. */
    fun setFrozenArea(width: Twip, height: Twip): ViewportSnapshot =
        updateSnapshot(snapshot.copy(frozenWidthTwips = width, frozenHeightTwips = height))

    /**
     * Sets the document size and the shown part. Only another part (or [resetScroll], for another
     * document) starts again at the top-left: the engine reports a new size whenever the content
     * grows or shrinks, e.g. on every line typed at the end of a page, and that must not throw the
     * view back to the start. The kept position is clamped to the new bounds.
     *
     * A newly shown document passes either [fitToWidth] or [initialZoomMilli]. Fitting needs the
     * viewport width: before the surface reports it, the fit happens in the first [updateViewportSize]
     * against this document's real size, while an [initialZoomMilli] is kept there instead.
     */
    fun configureDocument(
        documentSizeTwips: TwipRect,
        partIndex: Int,
        fitToWidth: Boolean = false,
        resetScroll: Boolean = false,
        initialZoomMilli: Int? = null,
    ) {
        val current = snapshot
        val safeDoc = if (documentSizeTwips.isEmpty) TwipRect.A4_PAGE else documentSizeTwips
        var nextZoom = current.zoomMilli
        if (initialZoomMilli != null) {
            nextZoom = initialZoomMilli.coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI)
            explicitInitialZoom = true
        } else if (fitToWidth) {
            explicitInitialZoom = false
            if (current.viewportWidthPx > 0) {
                nextZoom = computeFitWidthZoomMilli(safeDoc, current.viewportWidthPx, current.contentInsetLeftPx, current.dpi)
            }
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
        val nextZoom = if (wasUnset && fitWidthIfUnset && !explicitInitialZoom) {
            computeFitWidthZoomMilli(current.documentSizeTwips, widthPx, current.contentInsetLeftPx, current.dpi)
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

    /** Scrolls vertically to [fraction] in `0f..1f` of the scrollable height (used by fast scrollbar, G14). */
    fun scrollToVerticalFraction(fraction: Float): ViewportSnapshot {
        val current = snapshot
        val docHeightPx = TwipConverter.twipToPx(current.documentSizeTwips.height, current.dpi, current.zoomMilli)
        val contentHeight = (current.viewportHeightPx - current.contentInsetTopPx).coerceAtLeast(0f)
        val maxScrollY = (docHeightPx - contentHeight).coerceAtLeast(0f)
        if (maxScrollY <= 0f) return current
        val targetY = fraction.coerceIn(0f, 1f) * maxScrollY
        return updateSnapshot(current.copy(scrollYPx = targetY).clamped())
    }

    fun zoomAt(scaleFactor: Float, focalXPx: Float, focalYPx: Float): ViewportSnapshot {
        if (scaleFactor <= 0f || scaleFactor.isNaN()) return snapshot
        val current = snapshot
        val targetZoom = (current.zoomMilli * scaleFactor)
            .roundToInt()
            .coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI)
        if (targetZoom == current.zoomMilli) return current

        val ratio = targetZoom.toFloat() / current.zoomMilli.toFloat()
        val relFocalX = focalXPx - current.contentInsetLeftPx
        val relFocalY = focalYPx - current.contentInsetTopPx
        val docFocalX = current.scrollXPx + relFocalX
        val docFocalY = current.scrollYPx + relFocalY
        val nextScrollX = (docFocalX * ratio) - relFocalX
        val nextScrollY = (docFocalY * ratio) - relFocalY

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
        val centerX = current.contentInsetLeftPx + (current.viewportWidthPx - current.contentInsetLeftPx) / 2f
        val centerY = current.contentInsetTopPx + (current.viewportHeightPx - current.contentInsetTopPx) / 2f
        val factor = zoomMilli.coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI).toFloat() / current.zoomMilli.toFloat()
        return zoomAt(factor, centerX, centerY)
    }

    /**
     * Scrolls as little as possible so [rect] (plus [marginPx] around it) is inside the usable
     * content area (excluding header insets); a rect taller/wider than the viewport is aligned to
     * its top/left. Used to keep the caret or the active cell visible when the keyboard shrinks
     * the canvas.
     */
    fun ensureVisible(rect: TwipRect, marginPx: Float = 0f): ViewportSnapshot {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return s
        val contentWidth = (s.viewportWidthPx - s.contentInsetLeftPx).coerceAtLeast(1f)
        val contentHeight = (s.viewportHeightPx - s.contentInsetTopPx).coerceAtLeast(1f)
        val left = TwipConverter.twipToPx(rect.x, s.dpi, s.zoomMilli)
        val top = TwipConverter.twipToPx(rect.y, s.dpi, s.zoomMilli)
        val right = left + TwipConverter.twipToPx(Twip(rect.width.value.coerceAtLeast(0L)), s.dpi, s.zoomMilli)
        val bottom = top + TwipConverter.twipToPx(Twip(rect.height.value.coerceAtLeast(0L)), s.dpi, s.zoomMilli)
        var scrollX = s.scrollXPx
        var scrollY = s.scrollYPx
        val frozenWidth = s.frozenWidthPx
        val frozenHeight = s.frozenHeightPx
        // What lies in the frozen area is always on screen; the rest must also clear that area.
        if (frozenHeight <= 0f || bottom > frozenHeight + 1f) {
            if (bottom + marginPx > scrollY + contentHeight) scrollY = bottom + marginPx - contentHeight
            if (top - marginPx < scrollY + frozenHeight) scrollY = top - marginPx - frozenHeight
        }
        if (frozenWidth <= 0f || right > frozenWidth + 1f) {
            if (right + marginPx > scrollX + contentWidth) scrollX = right + marginPx - contentWidth
            if (left - marginPx < scrollX + frozenWidth) scrollX = left - marginPx - frozenWidth
        }
        if (scrollX == s.scrollXPx && scrollY == s.scrollYPx) return s
        return updateSnapshot(s.copy(scrollXPx = scrollX, scrollYPx = scrollY).clamped())
    }

    /** Scrolls so [rect] is just below the top edge, with what follows it on screen. */
    fun scrollToTop(rect: TwipRect): ViewportSnapshot {
        val s = scrollIntoView(rect)
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return s
        val top = TwipConverter.twipToPx(rect.y, s.dpi, s.zoomMilli)
        return updateSnapshot(s.copy(scrollYPx = top - focusMarginPx - s.frozenHeightPx).clamped())
    }

    /** [ensureVisible] with some room around [rect]. */
    fun scrollIntoView(rect: TwipRect): ViewportSnapshot = ensureVisible(rect, focusMarginPx)

    private val focusMarginPx: Float get() = FOCUS_MARGIN_DP * snapshot.dpi / BASE_DPI

    fun screenPointToDocumentTwips(screenXPx: Float, screenYPx: Float): Pair<Twip, Twip> {
        val s = snapshot
        return TwipConverter.pxToTwip(s.toDocumentX(screenXPx), s.dpi, s.zoomMilli) to
            TwipConverter.pxToTwip(s.toDocumentY(screenYPx), s.dpi, s.zoomMilli)
    }

    fun documentTwipPointToScreenPx(xTwip: Twip, yTwip: Twip): Pair<Float, Float> {
        val s = snapshot
        return s.toScreenX(TwipConverter.twipToPx(xTwip, s.dpi, s.zoomMilli)) to
            s.toScreenY(TwipConverter.twipToPx(yTwip, s.dpi, s.zoomMilli))
    }

    fun documentTwipRectToScreenRect(rect: TwipRect): ScreenRectPx {
        val s = snapshot
        val left = TwipConverter.twipToPx(rect.x, s.dpi, s.zoomMilli)
        val top = TwipConverter.twipToPx(rect.y, s.dpi, s.zoomMilli)
        return ScreenRectPx(
            left = s.toScreenX(left),
            top = s.toScreenY(top),
            right = s.toScreenX(left + TwipConverter.twipToPx(rect.width, s.dpi, s.zoomMilli)),
            bottom = s.toScreenY(top + TwipConverter.twipToPx(rect.height, s.dpi, s.zoomMilli)),
        )
    }

    fun visibleDocumentTwipRect(): TwipRect {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return TwipRect.EMPTY
        val contentWidth = (s.viewportWidthPx - s.contentInsetLeftPx).coerceAtLeast(0f)
        val contentHeight = (s.viewportHeightPx - s.contentInsetTopPx).coerceAtLeast(0f)
        return TwipConverter.pxRectToTwipRect(
            leftPx = s.scrollXPx.coerceAtLeast(0f),
            topPx = s.scrollYPx.coerceAtLeast(0f),
            widthPx = contentWidth,
            heightPx = contentHeight,
            dpi = s.dpi,
            zoomMilli = s.zoomMilli,
        )
    }

    /**
     * What each pane shows, expanded by [ringTiles] tiles on every edge so pending speculative
     * prefetch tiles stay queued while panning instead of cancelling every frame.
     */
    fun prefetchDocumentTwipRects(ringTiles: Int = 1): List<TwipRect> {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return emptyList()
        val padPx = (ringTiles.coerceAtLeast(0) * tileSizePx).toFloat()
        return s.panes().map { s.documentRectOf(it, padPx) }
    }

    /** Whether any pane shows a part of [rect]. */
    fun isVisible(rect: TwipRect): Boolean {
        val s = snapshot
        return s.panes().any { rect.intersects(s.documentRectOf(it)) }
    }

    /**
     * Computes aligned 256x256 tiles covering the visible viewport plus an optional
     * 1-tile speculative prefetch ring.
     *
     * Each tile's twip boundaries are computed directly from its absolute pixel edges via Double
     * precision so rounding error never accumulates across columns or rows (zero overlay/tap drift).
     */
    fun computeTileGrid(viewId: ViewId, includePrefetchRing: Boolean = true): List<TilePlacement> {
        val s = snapshot
        if (s.viewportWidthPx <= 0 || s.viewportHeightPx <= 0) return emptyList()
        val placements = ArrayList<TilePlacement>(64)
        s.panes().forEachIndexed { index, pane ->
            // The corner of frozen rows and columns never scrolls: nothing to fetch ahead.
            val ring = if (includePrefetchRing && index < 3) 1 else 0
            addPaneTiles(placements, s, pane, index, viewId, ring)
        }
        return placements
    }

    private fun addPaneTiles(
        placements: ArrayList<TilePlacement>,
        s: ViewportSnapshot,
        pane: ViewportPane,
        paneIndex: Int,
        viewId: ViewId,
        ring: Int,
    ) {
        val startXPx = pane.left - s.contentInsetLeftPx + pane.scrollXPx
        val startYPx = pane.top - s.contentInsetTopPx + pane.scrollYPx
        val docWidthPx = TwipConverter.twipToPx(s.documentSizeTwips.width, s.dpi, s.zoomMilli)
        val docHeightPx = TwipConverter.twipToPx(s.documentSizeTwips.height, s.dpi, s.zoomMilli)
        val maxCol = maxOf(0, ceil(docWidthPx / tileSizePx).toInt() - 1)
        val maxRow = maxOf(0, ceil(docHeightPx / tileSizePx).toInt() - 1)

        val visStartCol = floor(startXPx / tileSizePx).toInt().coerceIn(0, maxCol)
        val visEndCol = floor((startXPx + pane.right - pane.left) / tileSizePx).toInt().coerceIn(0, maxCol)
        val visStartRow = floor(startYPx / tileSizePx).toInt().coerceIn(0, maxRow)
        val visEndRow = floor((startYPx + pane.bottom - pane.top) / tileSizePx).toInt().coerceIn(0, maxRow)

        val startCol = (visStartCol - ring).coerceAtLeast(0)
        val endCol = (visEndCol + ring).coerceAtMost(maxCol)
        val startRow = (visStartRow - ring).coerceAtLeast(0)
        val endRow = (visEndRow + ring).coerceAtMost(maxRow)

        for (row in startRow..endRow) {
            val tileYTwips = TwipConverter.pxToTwip(row.toDouble() * tileSizePx, s.dpi, s.zoomMilli)
            val nextYTwips = TwipConverter.pxToTwip((row + 1).toDouble() * tileSizePx, s.dpi, s.zoomMilli)
            val tileHeightTwips = Twip((nextYTwips.value - tileYTwips.value).coerceAtLeast(1L))
            val screenTopPx = (row * tileSizePx) - pane.scrollYPx + s.contentInsetTopPx
            for (col in startCol..endCol) {
                val isPrefetch = col < visStartCol || col > visEndCol || row < visStartRow || row > visEndRow
                val tileXTwips = TwipConverter.pxToTwip(col.toDouble() * tileSizePx, s.dpi, s.zoomMilli)
                val nextXTwips = TwipConverter.pxToTwip((col + 1).toDouble() * tileSizePx, s.dpi, s.zoomMilli)
                val tileWidthTwips = Twip((nextXTwips.value - tileXTwips.value).coerceAtLeast(1L))
                val key = TileKey(
                    viewId = viewId,
                    partIndex = s.partIndex,
                    zoomMilli = s.zoomMilli,
                    tileTwipRect = TwipRect(tileXTwips, tileYTwips, tileWidthTwips, tileHeightTwips),
                    pixelSize = tileSizePx,
                )
                placements += TilePlacement(
                    key = key,
                    screenLeftPx = (col * tileSizePx) - pane.scrollXPx + s.contentInsetLeftPx,
                    screenTopPx = screenTopPx,
                    isPrefetch = isPrefetch,
                    paneIndex = paneIndex,
                )
            }
        }
    }

    private fun computeFitWidthZoomMilli(
        docSize: TwipRect,
        viewportWidthPx: Int,
        contentInsetLeftPx: Float,
        dpi: Float,
    ): Int {
        val baseDocWidthPx = TwipConverter.twipToPx(docSize.width, dpi, TwipConverter.ZOOM_100_MILLI)
        if (baseDocWidthPx <= 0f) return TwipConverter.ZOOM_100_MILLI
        val usableWidth = (viewportWidthPx - contentInsetLeftPx - 24f).coerceAtLeast(120f)
        val rawZoom = ((usableWidth / baseDocWidthPx) * 1000f).roundToInt()
        return rawZoom.coerceIn(MIN_ZOOM_MILLI, MAX_ZOOM_MILLI)
    }

    private fun ViewportSnapshot.clamped(): ViewportSnapshot {
        val docWidthPx = TwipConverter.twipToPx(documentSizeTwips.width, dpi, zoomMilli)
        val docHeightPx = TwipConverter.twipToPx(documentSizeTwips.height, dpi, zoomMilli)
        val contentWidth = (viewportWidthPx - contentInsetLeftPx).coerceAtLeast(0f)
        val contentHeight = (viewportHeightPx - contentInsetTopPx).coerceAtLeast(0f)

        val clampedX = if (docWidthPx <= contentWidth) {
            if (contentInsetLeftPx > 0f) 0f else -((contentWidth - docWidthPx) / 2f)
        } else {
            scrollXPx.coerceIn(0f, (docWidthPx - contentWidth).coerceAtLeast(0f))
        }

        val clampedY = if (docHeightPx <= contentHeight) {
            if (contentInsetTopPx > 0f) 0f else -((contentHeight - docHeightPx) / 2f)
        } else {
            scrollYPx.coerceIn(0f, (docHeightPx - contentHeight).coerceAtLeast(0f))
        }

        return copy(scrollXPx = clampedX, scrollYPx = clampedY)
    }

    companion object {
        const val MIN_ZOOM_MILLI = 250
        const val MAX_ZOOM_MILLI = 4000

        /** The DPI at which one dp is one pixel here, see [rememberViewportController]. */
        private const val BASE_DPI = 96f
    }
}
