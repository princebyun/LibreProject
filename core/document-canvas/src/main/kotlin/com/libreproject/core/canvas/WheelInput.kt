package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import kotlin.math.pow

/**
 * Mouse wheel (and touchpad scroll) steps as canvas movements. Compose reports a wheel turned
 * towards the user, and one tilted to the right, as positive.
 */
internal object WheelInput {
    /** The wheel has no "end" event: the zoom counts as finished after this pause. */
    const val ZOOM_SETTLE_MS = 250L

    private const val ZOOM_PER_NOTCH = 1.1f

    /** The [ViewportController.panBy] delta in pixels. With Shift a plain wheel scrolls sideways. */
    fun panDelta(scroll: Offset, isShiftPressed: Boolean, horizontalFactorPx: Float, verticalFactorPx: Float): Offset {
        val steps = if (isShiftPressed && scroll.x == 0f) Offset(scroll.y, 0f) else scroll
        return Offset(-steps.x * horizontalFactorPx, -steps.y * verticalFactorPx)
    }

    /** Away from the user zooms in; the same number of notches back returns to the same zoom. */
    fun zoomFactor(scrollY: Float): Float = ZOOM_PER_NOTCH.pow(-scrollY)
}
