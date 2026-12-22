package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WheelInputTest {

    private fun viewport() = ViewportController().apply {
        configureDocument(TwipRect(Twip(0), Twip(0), Twip(60_000), Twip(60_000)), partIndex = 0)
        updateViewportSize(400, 400, fitWidthIfUnset = false)
    }

    private fun ViewportController.wheel(scroll: Offset, shift: Boolean = false) {
        val pan = WheelInput.panDelta(scroll, shift, horizontalFactorPx = 50f, verticalFactorPx = 100f)
        panBy(pan.x, pan.y)
    }

    @Test
    fun wheelTowardsTheUser_movesDownTheDocumentAndBack() {
        val viewport = viewport()
        viewport.wheel(Offset(0f, 2f))
        assertEquals(200f, viewport.currentSnapshot().scrollYPx, 0.01f)
        assertEquals(0f, viewport.currentSnapshot().scrollXPx, 0.01f)
        viewport.wheel(Offset(0f, -1f))
        assertEquals(100f, viewport.currentSnapshot().scrollYPx, 0.01f)
    }

    @Test
    fun shiftOrATiltedWheel_scrollsSideways() {
        val viewport = viewport()
        viewport.wheel(Offset(0f, 2f), shift = true)
        assertEquals(100f, viewport.currentSnapshot().scrollXPx, 0.01f)
        viewport.wheel(Offset(1f, 0f))
        assertEquals(150f, viewport.currentSnapshot().scrollXPx, 0.01f)
        // A device that already turned Shift+wheel into a sideways scroll is not turned twice.
        viewport.wheel(Offset(1f, 0f), shift = true)
        assertEquals(200f, viewport.currentSnapshot().scrollXPx, 0.01f)
        assertEquals(0f, viewport.currentSnapshot().scrollYPx, 0.01f)
    }

    @Test
    fun ctrlWheelAwayFromTheUser_zoomsInAndTheSameWayBack() {
        assertTrue(WheelInput.zoomFactor(-1f) > 1f)
        assertEquals(1f, WheelInput.zoomFactor(-3f) * WheelInput.zoomFactor(3f), 0.0001f)
    }
}
