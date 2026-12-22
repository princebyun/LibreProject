package com.libreproject.core.canvas

internal class TapHistoryTracker {
    var lastTapTimeMs: Long = 0L
        private set
    var lastTapX: Float = 0f
        private set
    var lastTapY: Float = 0f
        private set

    fun record(timeMs: Long, x: Float, y: Float) {
        lastTapTimeMs = timeMs
        lastTapX = x
        lastTapY = y
    }

    fun reset() {
        lastTapTimeMs = 0L
    }
}

/**
 * Pure double-tap matcher used alongside zero-delay single-tap dispatch so quick consecutive taps
 * within `[minIntervalMs, maxIntervalMs]` and [maxDistancePx] trigger double-tap cleanly.
 */
internal fun isDoubleTapMatch(
    previousTimeMs: Long,
    previousX: Float,
    previousY: Float,
    currentTimeMs: Long,
    currentX: Float,
    currentY: Float,
    minIntervalMs: Long,
    maxIntervalMs: Long,
    maxDistancePx: Float,
): Boolean {
    if (previousTimeMs <= 0L) return false
    val dt = currentTimeMs - previousTimeMs
    if (dt < minIntervalMs || dt > maxIntervalMs) return false
    val dx = currentX - previousX
    val dy = currentY - previousY
    return (dx * dx + dy * dy) <= (maxDistancePx * maxDistancePx)
}
