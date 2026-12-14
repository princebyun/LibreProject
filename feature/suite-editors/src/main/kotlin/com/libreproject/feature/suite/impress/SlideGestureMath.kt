package com.libreproject.feature.suite.impress

import android.view.KeyEvent
import kotlin.math.abs

enum class SlideshowRemoteAction {
    NEXT_SLIDE,
    PREVIOUS_SLIDE,
    EXIT_SLIDESHOW,
}

/** Pure gesture & remote-key decisions of the slideshow stage and slide sorter, kept testable off-device. */
object SlideGestureMath {

    /**
     * Maps hardware keyboard / Bluetooth presentation clicker [nativeKeyCode] events into
     * slideshow navigation actions. Dedicated clicker/media keys (`PAGE_DOWN`/`PAGE_UP`,
     * `VOLUME_DOWN`/`VOLUME_UP`, `ESCAPE`) work regardless of speaker-notes focus; typing keys
     * (`SPACE`, `ENTER`, `DPAD_*`, `DEL`) are passed through to the speaker notes field while focused.
     */
    fun remoteKeyAction(nativeKeyCode: Int, isTextFieldFocused: Boolean): SlideshowRemoteAction? {
        when (nativeKeyCode) {
            KeyEvent.KEYCODE_PAGE_DOWN,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_MEDIA_NEXT -> return SlideshowRemoteAction.NEXT_SLIDE
            KeyEvent.KEYCODE_PAGE_UP,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> return SlideshowRemoteAction.PREVIOUS_SLIDE
            KeyEvent.KEYCODE_ESCAPE -> return SlideshowRemoteAction.EXIT_SLIDESHOW
        }
        if (isTextFieldFocused) return null
        return when (nativeKeyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> SlideshowRemoteAction.NEXT_SLIDE
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DEL -> SlideshowRemoteAction.PREVIOUS_SLIDE
            else -> null
        }
    }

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
