package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/**
 * Rules of selecting with a mouse or a trackpad: the primary button goes to the engine as the mouse
 * press, moves and release a desktop would send, where a finger pans the page instead.
 */
internal object MouseSelection {
    /** A mouse is steadier than a finger. The Calc knobs use the same slop, or both would take one drag. */
    const val DRAG_SLOP_DP = 3f

    /** Hit radius of a Calc knob under a pointer; a finger gets [CALC_HANDLE_HIT_RADIUS_DP]. */
    const val HANDLE_HIT_RADIUS_DP = 6f

    /** How near the edge of the canvas a drag starts scrolling, and how fast it does there. */
    const val SCROLL_EDGE_DP = 12f
    const val SCROLL_DP_PER_S = 400f

    /** The furthest a pointer beyond the edge speeds the scrolling up. */
    private const val MAX_SCROLL_STEPS = 4f

    /**
     * A trackpad click has the type Touch like a finger, but unlike one it reports a button. A
     * stylus reports one too and keeps its touch behaviour.
     */
    fun isPrimaryPress(type: PointerType, isPrimaryPressed: Boolean, isSecondaryPressed: Boolean): Boolean =
        isPrimaryPressed && !isSecondaryPressed && type != PointerType.Stylus && type != PointerType.Eraser

    /** The preview engine takes no mouse input, and a presentation that cannot be edited has nothing to drag. */
    fun isSupported(session: DocumentSession): Boolean =
        session.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT && when (session.family) {
            DocumentFamily.WRITER, DocumentFamily.CALC -> true
            DocumentFamily.IMPRESS, DocumentFamily.DRAW -> !session.isReadOnly
            DocumentFamily.BASE, DocumentFamily.MATH -> false
        }

    /** Outside a text, a double click opens what is under it for editing. */
    fun clickCount(clicks: Int, session: DocumentSession): Int =
        if (session.isReadOnly && session.family != DocumentFamily.WRITER) 1 else clicks

    /** A drag in a sheet is always a plain one, and so is one right after a double click, which may open something. */
    fun dragClickCount(clicks: Int, session: DocumentSession): Int =
        if (clicks == 2 || session.family == DocumentFamily.CALC) 1 else clickCount(clicks, session)

    /**
     * Whether a drag from this point first has to clear the selection with a click. The engine takes a
     * press inside a selection for the start of a drag and drop, and would select nothing new. A
     * selected shape is not meant: a click would open its text.
     */
    fun startsInsideSelection(overlay: SelectionOverlayState, xTwip: Twip, yTwip: Twip): Boolean =
        overlay.textSelectionRects.any { it.contains(xTwip, yTwip) } ||
            overlay.cellSelectionArea?.contains(xTwip, yTwip) == true

    /** Whether ([xTwip], [yTwip]) lies inside any active text, cell-range, or graphic selection (#29). */
    fun isInsideAnySelection(overlay: SelectionOverlayState, xTwip: Twip, yTwip: Twip): Boolean =
        startsInsideSelection(overlay, xTwip, yTwip) ||
            overlay.graphicSelection?.bounds?.takeUnless { it.isEmpty }?.contains(xTwip, yTwip) == true

    private fun TwipRect.contains(xTwip: Twip, yTwip: Twip): Boolean =
        xTwip.value in x.value..right.value && yTwip.value in y.value..bottom.value

    /**
     * Where the points of a drag that began at [press] may lie. A drag from the scrolling part of a
     * sheet stays out of the frozen rows and columns until that part is back at its start; it would
     * jump over everything scrolled away in between.
     */
    fun contentBounds(viewport: ViewportSnapshot, press: Offset): Rect {
        val splitX = viewport.contentInsetLeftPx + viewport.frozenWidthPx
        val splitY = viewport.contentInsetTopPx + viewport.frozenHeightPx
        val left = if (press.x >= splitX && viewport.scrollXPx > 0f) splitX else viewport.contentInsetLeftPx
        val top = if (press.y >= splitY && viewport.scrollYPx > 0f) splitY else viewport.contentInsetTopPx
        return Rect(
            left = left,
            top = top,
            right = (viewport.viewportWidthPx - 1f).coerceAtLeast(left),
            bottom = (viewport.viewportHeightPx - 1f).coerceAtLeast(top),
        )
    }

    fun clamp(point: Offset, bounds: Rect): Offset =
        Offset(point.x.coerceIn(bounds.left, bounds.right), point.y.coerceIn(bounds.top, bounds.bottom))

    /**
     * What to pan by per second (as in [ViewportController.panBy]) while the pointer of a drag from
     * [press] is at [point]. A drag that began near an edge scrolls only once it moves towards it:
     * one along the first or last visible row must not take other rows in. The start of the frozen
     * rows and columns is always on screen, so a drag from there never scrolls back to it.
     */
    fun scrollVelocity(
        viewport: ViewportSnapshot,
        press: Offset,
        point: Offset,
        edgePx: Float,
        slopPx: Float,
        pxPerS: Float,
    ): Offset {
        val bounds = contentBounds(viewport, press)
        val x = axisVelocity(point.x, press.x, bounds.left, bounds.right, edgePx, slopPx)
        val y = axisVelocity(point.y, press.y, bounds.top, bounds.bottom, edgePx, slopPx)
        val isFrozenX = press.x < viewport.contentInsetLeftPx + viewport.frozenWidthPx
        val isFrozenY = press.y < viewport.contentInsetTopPx + viewport.frozenHeightPx
        return Offset(
            x = (if (isFrozenX) x.coerceAtMost(0f) else x) * pxPerS,
            y = (if (isFrozenY) y.coerceAtMost(0f) else y) * pxPerS,
        )
    }

    private fun axisVelocity(
        position: Float,
        press: Float,
        start: Float,
        end: Float,
        edgePx: Float,
        slopPx: Float,
    ): Float {
        val scrollsBefore = minOf(start + edgePx, press - slopPx)
        val scrollsPast = maxOf(end - edgePx, press + slopPx)
        val beforeStart = ((scrollsBefore - position) / edgePx).coerceIn(0f, MAX_SCROLL_STEPS)
        val pastEnd = ((position - scrollsPast) / edgePx).coerceIn(0f, MAX_SCROLL_STEPS)
        return beforeStart - pastEnd
    }
}

/** Counts quick presses at one place: 1 to 4 (the engine knows no more), then from 1 again. */
internal class MouseClickCounter {
    private var clicks = 0
    private var lastTimeMs = 0L
    private var lastPosition = Offset.Zero

    fun press(timeMs: Long, position: Offset, timeoutMs: Long, slopPx: Float): Int {
        val continues = clicks in 1 until MAX_CLICKS &&
            timeMs - lastTimeMs <= timeoutMs &&
            (position - lastPosition).getDistance() <= slopPx
        clicks = if (continues) clicks + 1 else 1
        lastTimeMs = timeMs
        lastPosition = position
        return clicks
    }

    fun reset() {
        clicks = 0
    }

    private companion object {
        const val MAX_CLICKS = 4
    }
}
