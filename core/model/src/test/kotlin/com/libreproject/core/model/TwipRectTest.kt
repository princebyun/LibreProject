package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwipRectTest {

    @Test
    fun intersects_returnsTrueForOverlappingRects_andFalseForDisjointOrEmpty() {
        val a = TwipRect(Twip(100), Twip(100), Twip(200), Twip(200))
        val overlapping = TwipRect(Twip(250), Twip(250), Twip(100), Twip(100))
        val touchingEdge = TwipRect(Twip(300), Twip(100), Twip(100), Twip(100))

        assertTrue(a.intersects(overlapping))
        assertFalse(a.intersects(touchingEdge))
        assertFalse(a.intersects(TwipRect.EMPTY))
    }

    @Test
    fun union_computesBoundingBoxAndHandlesEmptyInput() {
        val a = TwipRect(Twip(100), Twip(200), Twip(300), Twip(400))
        val b = TwipRect(Twip(200), Twip(50), Twip(500), Twip(100))

        val merged = a.union(b)
        assertEquals(Twip(100), merged.x)
        assertEquals(Twip(50), merged.y)
        assertEquals(Twip(600), merged.width)
        assertEquals(Twip(550), merged.height)
        assertEquals(a, a.union(TwipRect.EMPTY))
        assertEquals(b, TwipRect.EMPTY.union(b))
    }
}
