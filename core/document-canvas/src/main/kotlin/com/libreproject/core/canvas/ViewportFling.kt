package com.libreproject.core.canvas

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDecay
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlin.math.hypot

/**
 * Inertial scrolling after a one-finger pan: the document keeps gliding with the lift-off
 * velocity and slows down on the platform's spline decay, like any Android scroll view.
 */
internal object ViewportFling {
    /** Android's `ViewConfiguration` minimum fling velocity. */
    const val MIN_FLING_VELOCITY_DP_PER_S = 50f

    /**
     * The fling velocity for a gesture that lifted at [velocity] (px/s), capped at [maxPxPerS]
     * keeping its direction; null when there is no fling (too slow, or two fingers were involved).
     */
    fun flingVelocity(
        velocity: Velocity,
        minPxPerS: Float,
        maxPxPerS: Float,
        multiTouch: Boolean,
        zoomed: Boolean,
    ): Offset? {
        if (multiTouch || zoomed) return null
        val vx = velocity.x
        val vy = velocity.y
        if (vx.isNaN() || vy.isNaN()) return null
        val speed = hypot(vx, vy)
        if (speed < minPxPerS || speed == 0f) return null
        val scale = if (maxPxPerS > 0f && speed > maxPxPerS) maxPxPerS / speed else 1f
        return Offset(vx * scale, vy * scale)
    }

    /**
     * Pans [controller] along a decay from [velocity] until it stops, the document edge holds it on
     * both axes, or the caller cancels (a new touch).
     */
    suspend fun run(
        controller: () -> ViewportController,
        velocity: Offset,
        decay: DecayAnimationSpec<Offset>,
    ) {
        var previous = Offset.Zero
        AnimationState(
            typeConverter = Offset.VectorConverter,
            initialValue = Offset.Zero,
            initialVelocityVector = AnimationVector2D(velocity.x, velocity.y),
        ).animateDecay(decay) {
            val delta = value - previous
            previous = value
            val viewport = controller()
            val before = viewport.currentSnapshot()
            val after = viewport.panBy(delta.x, delta.y)
            if (delta != Offset.Zero && after == before) cancelAnimation()
        }
    }
}

/**
 * The running fling of one canvas. A finger touching down stops it; that touch only stops the
 * glide and is not also a tap on the document.
 */
internal class ViewportFlingState {
    var job: Job? = null

    /** `uptimeMillis` of the down that stopped a fling; the tap detector ignores that touch. */
    var stoppingDownUptimeMs: Long = NO_DOWN
        private set

    /** Cancels a running fling; returns true when one was running. */
    fun stopForDown(downUptimeMs: Long): Boolean {
        val running = job?.isActive == true
        job?.cancel()
        job = null
        if (running) stoppingDownUptimeMs = downUptimeMs
        return running
    }

    fun isFlingStoppingDown(downUptimeMs: Long): Boolean = downUptimeMs == stoppingDownUptimeMs

    fun cancel() {
        job?.cancel()
        job = null
    }

    private companion object {
        const val NO_DOWN = Long.MIN_VALUE
    }
}
