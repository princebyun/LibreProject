package com.libreproject.feature.suite.impress

import com.libreproject.feature.suite.math.insertStarMathToken
import org.junit.Assert.assertEquals
import org.junit.Test

class ImpressAndMathHelpersTest {

    @Test
    fun unreadableInkColor_isTheDefaultRed() {
        assertEquals(0x1976D2, slideshowInkRgb("#1976D2"))
        assertEquals(0xD32F2F, slideshowInkRgb("not-a-color"))
    }

    @Test
    fun formatPresentationTimer_formatsMinutesSecondsHoursAndNegativeBoundary() {
        assertEquals("00:00", formatPresentationTimer(0L))
        assertEquals("00:00", formatPresentationTimer(-12L))
        assertEquals("03:05", formatPresentationTimer(185L))
        assertEquals("01:01:01", formatPresentationTimer(3661L))
    }

    @Test
    fun insertStarMathToken_insertsWithSpacingAndClampsCursorBounds() {
        val (s1, c1) = insertStarMathToken("", 0, "{a} over {b}")
        assertEquals("{a} over {b}", s1)
        assertEquals(12, c1)

        val (s2, c2) = insertStarMathToken("a + b", 5, "%pi")
        assertEquals("a + b %pi", s2)
        assertEquals(9, c2)

        val (s3, c3) = insertStarMathToken("x=1", 1, "<>")
        assertEquals("x <> =1", s3)
        assertEquals(5, c3)

        val (s4, c4) = insertStarMathToken("x", 99, "   ")
        assertEquals("x", s4)
        assertEquals(1, c4)
    }
}
