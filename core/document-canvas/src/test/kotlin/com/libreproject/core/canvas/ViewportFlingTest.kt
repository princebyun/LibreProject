package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewportFlingTest {

    @Test
    fun flingVelocity_requiresAOneFingerPanFastEnoughAndCapsTheSpeed() {
        assertEquals(
            Offset(0f, -3000f),
            ViewportFling.flingVelocity(Velocity(0f, -3000f), 150f, 8000f, multiTouch = false, zoomed = false),
        )
        // Too slow: the page just stops where the finger left it.
        assertNull(ViewportFling.flingVelocity(Velocity(60f, 80f), 150f, 8000f, multiTouch = false, zoomed = false))
        // Pinch or two-finger gestures never glide.
        assertNull(ViewportFling.flingVelocity(Velocity(0f, 5000f), 150f, 8000f, multiTouch = true, zoomed = false))
        assertNull(ViewportFling.flingVelocity(Velocity(0f, 5000f), 150f, 8000f, multiTouch = false, zoomed = true))
        assertNull(ViewportFling.flingVelocity(Velocity(Float.NaN, 5000f), 150f, 8000f, multiTouch = false, zoomed = false))

        // Capped at the platform maximum, keeping the direction.
        val capped = ViewportFling.flingVelocity(Velocity(12000f, 16000f), 150f, 8000f, multiTouch = false, zoomed = false)!!
        assertEquals(4800f, capped.x, 0.5f)
        assertEquals(6400f, capped.y, 0.5f)
    }

    @Test
    fun flingState_aDownThatStopsAGlideIsNotATap() {
        val state = ViewportFlingState()
        // Nothing gliding: an ordinary touch stays a tap.
        assertFalse(state.stopForDown(downUptimeMs = 100L))
        assertFalse(state.isFlingStoppingDown(100L))

        val glide = Job()
        state.job = glide
        assertTrue(state.stopForDown(downUptimeMs = 200L))
        assertTrue(glide.isCancelled)
        assertTrue(state.isFlingStoppingDown(200L))
        assertFalse(state.isFlingStoppingDown(300L))
    }
}
