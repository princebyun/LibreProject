package com.libreproject.core.canvas

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class PinchZoomAccumulatorTest {

    /** zoomAt as the viewport does it: whole per-mille steps, clamped. */
    private class FakeZoom(var milli: Int, private val min: Int = 250, private val max: Int = 4000) {
        fun zoomAt(factor: Float): Int {
            milli = (milli * factor).roundToInt().coerceIn(min, max)
            return milli
        }
    }

    @Test
    fun slowPinch_addsUpInsteadOfRoundingEveryFrameAway() {
        val zoom = FakeZoom(1000)
        val pinch = PinchZoomAccumulator()
        // 200 frames of +0.04 %: about +8.3 % in all, though no single frame reaches one per-mille.
        repeat(200) { pinch.apply(1.0004f, zoom.milli) { f -> zoom.zoomAt(f) } }
        assertTrue("zoom was ${zoom.milli}", zoom.milli in 1080..1086)
    }

    @Test
    fun pinchAtTheLimit_turnsBackImmediately() {
        val zoom = FakeZoom(4000)
        val pinch = PinchZoomAccumulator()
        repeat(50) { pinch.apply(1.05f, zoom.milli) { f -> zoom.zoomAt(f) } }
        assertEquals(4000, zoom.milli)
        // The first frame zooming out already moves; nothing banked beyond the maximum.
        assertTrue(pinch.apply(0.95f, zoom.milli) { f -> zoom.zoomAt(f) })
        assertEquals(3800, zoom.milli)
    }
}
