package com.libreproject.feature.suite.impress

import kotlin.math.abs

/** Pure gesture decisions of the slideshow stage and the slide sorter, kept testable off-device. */
object SlideGestureMath {

    /**
     * Slide step for a finished stage gesture: a horizontal swipe of at least [swipeThresholdPx]
     * goes to the next (leftwards) or previous slide; a tap goes back on the left third of the
     * stage and forward elsewhere, like a clicker. Anything else (a short or vertical drag) is 0.
     */
    fun stageGestureStep(
        moved: Boolean,
        totalDx: Float,
        totalDy: Float,
        upX: Float,
        stageWidthPx: Int,
        swipeThresholdPx: Float,
    ): Int {
        if (moved) {
            if (abs(totalDx) < swipeThresholdPx || abs(totalDx) < abs(totalDy)) return 0
            return if (totalDx < 0f) 1 else -1
        }
        return if (upX < stageWidthPx / 3f) -1 else 1
    }

    /** The slide index after a step, staying inside `0..lastIndex`. */
    fun steppedIndex(current: Int, step: Int, lastIndex: Int): Int =
        (current + step).coerceIn(0, lastIndex.coerceAtLeast(0))

    /**
     * Where a dragged sorter item lands: the visible item whose centre is closest to the dragged
     * item's centre. [itemSpans] lists the visible items as (index, top, bottom) at their resting
     * positions (the dragged one included), in the same coordinates as [draggedCenterY].
     */
    fun reorderTarget(fromIndex: Int, draggedCenterY: Float, itemSpans: List<Triple<Int, Float, Float>>): Int =
        itemSpans.minByOrNull { (_, top, bottom) -> abs((top + bottom) / 2f - draggedCenterY) }?.first ?: fromIndex
}
