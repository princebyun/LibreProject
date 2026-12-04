package com.libreproject.feature.suite.impress

import org.junit.Assert.assertEquals
import org.junit.Test

class SlideGestureMathTest {

    @Test
    fun stageGestureStep_swipesAndTapsLikeAClicker() {
        // Swipe left -> next, swipe right -> previous.
        assertEquals(1, SlideGestureMath.stageGestureStep(true, -200f, 10f, 100f, 1000, 96f))
        assertEquals(-1, SlideGestureMath.stageGestureStep(true, 200f, -10f, 900f, 1000, 96f))
        // Too short, or mostly vertical: no step.
        assertEquals(0, SlideGestureMath.stageGestureStep(true, -50f, 0f, 500f, 1000, 96f))
        assertEquals(0, SlideGestureMath.stageGestureStep(true, -120f, 400f, 500f, 1000, 96f))
        // Taps: left third goes back, the rest forward.
        assertEquals(-1, SlideGestureMath.stageGestureStep(false, 0f, 0f, 200f, 1000, 96f))
        assertEquals(1, SlideGestureMath.stageGestureStep(false, 0f, 0f, 600f, 1000, 96f))
    }

    @Test
    fun steppedIndex_staysInsideTheDeck() {
        assertEquals(0, SlideGestureMath.steppedIndex(0, -1, 4))
        assertEquals(4, SlideGestureMath.steppedIndex(4, 1, 4))
        assertEquals(3, SlideGestureMath.steppedIndex(2, 1, 4))
        assertEquals(0, SlideGestureMath.steppedIndex(0, 1, -1))
    }

    @Test
    fun reorderTarget_picksTheItemNearestTheDraggedCentre() {
        // Three 100px items with 10px gaps.
        val spans = listOf(Triple(0, 0f, 100f), Triple(1, 110f, 210f), Triple(2, 220f, 320f))
        assertEquals(0, SlideGestureMath.reorderTarget(0, 50f, spans))
        assertEquals(2, SlideGestureMath.reorderTarget(0, 50f + 230f, spans))
        // In a gap: the closer centre wins.
        assertEquals(1, SlideGestureMath.reorderTarget(2, 212f, spans))
        // Dragged past the ends.
        assertEquals(0, SlideGestureMath.reorderTarget(2, -400f, spans))
        assertEquals(2, SlideGestureMath.reorderTarget(0, 2000f, spans))
        assertEquals(5, SlideGestureMath.reorderTarget(5, 10f, emptyList()))
    }
}
