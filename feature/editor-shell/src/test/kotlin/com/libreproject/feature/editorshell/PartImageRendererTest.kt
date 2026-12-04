package com.libreproject.feature.editorshell

import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartImageRendererTest {

    private fun size(w: Long, h: Long) = TwipRect(Twip.ZERO, Twip.ZERO, Twip(w), Twip(h))

    @Test
    fun plan_landscapeSlide_coversTheSlideWithOneSquareTileAndCropsTheBottom() {
        // 16:9 slide, 28cm x 15.75cm.
        val plan = PartImageRenderer.plan(size(15_875, 8_930), targetWidthPx = 1280)!!
        assertEquals(15_875L, plan.squareTwips)
        assertEquals(1280, plan.tilePixels)
        assertEquals(1280, plan.cropWidth)
        assertEquals(720, plan.cropHeight)
    }

    @Test
    fun plan_portraitPage_growsTheTileSoTheWidthStillMatches() {
        val plan = PartImageRenderer.plan(size(11_906, 16_838), targetWidthPx = 600)!!
        assertEquals(16_838L, plan.squareTwips)
        assertEquals(848, plan.tilePixels)
        assertEquals(599, plan.cropWidth)
        assertEquals(848, plan.cropHeight)
    }

    @Test
    fun plan_clampsHugeRequestsAndRejectsEmptySizes() {
        assertEquals(PartImageRenderer.MAX_PIXELS, PartImageRenderer.plan(size(10_000, 5_000), 10_000)!!.tilePixels)
        assertNull(PartImageRenderer.plan(size(0, 5_000), 500))
        assertNull(PartImageRenderer.plan(size(10_000, 5_000), 0))
    }
}
