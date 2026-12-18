package com.libreproject.core.canvas

import kotlin.math.roundToInt

/**
 * Carries the part of a pinch that the integer zoom ([ViewportSnapshot.zoomMilli]) could not take
 * yet over to the next frame. A slow pinch changes the scale by fractions of a per-mille each frame;
 * rounded on its own, every one of those frames would be lost and the page would not zoom at all.
 */
internal class PinchZoomAccumulator {
    private var pending = 1f

    fun reset() {
        pending = 1f
    }

    /**
     * Adds one frame's [frameFactor] and applies everything built up so far with [zoomAt] (which
     * returns the zoom it ended up at). Returns `true` when the zoom changed.
     */
    fun apply(frameFactor: Float, currentZoomMilli: Int, zoomAt: (factor: Float) -> Int): Boolean {
        if (frameFactor <= 0f || frameFactor.isNaN() || frameFactor.isInfinite()) return false
        pending *= frameFactor
        val after = zoomAt(pending)
        if (after == currentZoomMilli) {
            // Held at the minimum or maximum zoom: do not bank the pinch, or turning back would
            // first have to undo all of it before anything moves.
            if ((currentZoomMilli * pending).roundToInt() != currentZoomMilli) pending = 1f
            return false
        }
        pending /= after.toFloat() / currentZoomMilli.toFloat()
        return true
    }
}
