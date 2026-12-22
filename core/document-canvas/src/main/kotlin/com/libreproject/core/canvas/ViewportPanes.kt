package com.libreproject.core.canvas

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.roundToInt

/**
 * A part of the canvas that scrolls on its own. Without frozen rows or columns there is one; with
 * them the frozen area stays at the start of the sheet while the rest scrolls under its edge. The
 * engine only remembers how much is frozen, it lays the sheet out as one plane.
 */
internal data class ViewportPane(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val scrollXPx: Float,
    val scrollYPx: Float,
)

/** The largest share of the canvas frozen rows or columns may take; beyond it nothing else would fit. */
private const val MAX_FROZEN_FRACTION = 0.7f

internal val ViewportSnapshot.frozenWidthPx: Float
    get() = frozenPx(frozenWidthTwips, viewportWidthPx - contentInsetLeftPx)

internal val ViewportSnapshot.frozenHeightPx: Float
    get() = frozenPx(frozenHeightTwips, viewportHeightPx - contentInsetTopPx)

private fun ViewportSnapshot.frozenPx(frozen: Twip, contentPx: Float): Float {
    if (frozen.value <= 0L) return 0f
    // Whole pixels, so the panes meet without a seam.
    val px = TwipConverter.twipToPx(frozen, dpi, zoomMilli).roundToInt().toFloat()
    return if (px > contentPx * MAX_FROZEN_FRACTION) 0f else px
}

/** The panes, the scrolling one first. */
internal fun ViewportSnapshot.panes(): List<ViewportPane> {
    val splitX = contentInsetLeftPx + frozenWidthPx
    val splitY = contentInsetTopPx + frozenHeightPx
    val right = viewportWidthPx.toFloat().coerceAtLeast(splitX)
    val bottom = viewportHeightPx.toFloat().coerceAtLeast(splitY)
    return buildList(4) {
        add(ViewportPane(splitX, splitY, right, bottom, scrollXPx, scrollYPx))
        if (frozenHeightPx > 0f) add(ViewportPane(splitX, contentInsetTopPx, right, splitY, scrollXPx, 0f))
        if (frozenWidthPx > 0f) add(ViewportPane(contentInsetLeftPx, splitY, splitX, bottom, 0f, scrollYPx))
        if (frozenWidthPx > 0f && frozenHeightPx > 0f) {
            add(ViewportPane(contentInsetLeftPx, contentInsetTopPx, splitX, splitY, 0f, 0f))
        }
    }
}

/** Screen position of the document pixel [docPx]; one scrolled under the frozen area maps to its edge. */
internal fun ViewportSnapshot.toScreenX(docPx: Float): Float =
    contentInsetLeftPx + paneOffset(docPx, frozenWidthPx, scrollXPx)

internal fun ViewportSnapshot.toScreenY(docPx: Float): Float =
    contentInsetTopPx + paneOffset(docPx, frozenHeightPx, scrollYPx)

private fun paneOffset(docPx: Float, frozenPx: Float, scrollPx: Float): Float = when {
    frozenPx <= 0f -> docPx - scrollPx
    docPx <= frozenPx -> docPx
    else -> (docPx - scrollPx).coerceAtLeast(frozenPx)
}

internal fun ViewportSnapshot.toDocumentX(screenPx: Float): Float =
    documentOffset(screenPx - contentInsetLeftPx, frozenWidthPx, scrollXPx)

internal fun ViewportSnapshot.toDocumentY(screenPx: Float): Float =
    documentOffset(screenPx - contentInsetTopPx, frozenHeightPx, scrollYPx)

private fun documentOffset(paneX: Float, frozenPx: Float, scrollPx: Float): Float =
    if (frozenPx > 0f && paneX < frozenPx) paneX else scrollPx + paneX

/** The document point is scrolled under the frozen rows or columns. */
internal fun ViewportSnapshot.isUnderFrozenPanes(x: Twip, y: Twip): Boolean =
    isUnderFrozen(TwipConverter.twipToPx(x, dpi, zoomMilli), frozenWidthPx, scrollXPx) ||
        isUnderFrozen(TwipConverter.twipToPx(y, dpi, zoomMilli), frozenHeightPx, scrollYPx)

// Half a pixel of tolerance: the frozen edge itself is rounded to a whole one.
private fun isUnderFrozen(docPx: Float, frozenPx: Float, scrollPx: Float): Boolean =
    frozenPx > 0f && docPx > frozenPx + 0.5f && docPx - scrollPx < frozenPx - 0.5f

/** The document area [pane] shows, widened by [paddingPx] on every side but never beyond the start. */
internal fun ViewportSnapshot.documentRectOf(pane: ViewportPane, paddingPx: Float = 0f): TwipRect {
    val left = (pane.left - contentInsetLeftPx + pane.scrollXPx - paddingPx).coerceAtLeast(0f)
    val top = (pane.top - contentInsetTopPx + pane.scrollYPx - paddingPx).coerceAtLeast(0f)
    return TwipConverter.pxRectToTwipRect(
        leftPx = left,
        topPx = top,
        widthPx = (pane.right - contentInsetLeftPx + pane.scrollXPx + paddingPx - left).coerceAtLeast(0f),
        heightPx = (pane.bottom - contentInsetTopPx + pane.scrollYPx + paddingPx - top).coerceAtLeast(0f),
        dpi = dpi,
        zoomMilli = zoomMilli,
    )
}
