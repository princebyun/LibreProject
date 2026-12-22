package com.libreproject.feature.editorshell

import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.feature.editorshell.PartImageRenderer.PixelSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartImageRendererTest {

    private fun size(w: Long, h: Long) = TwipRect(Twip.ZERO, Twip.ZERO, Twip(w), Twip(h))

    @Test
    fun pixelSize_keepsTheShapeOfTheSlideOrPage() {
        // 16:9 slide, 28cm x 15.75cm: no pixels are rendered only to be cut off.
        assertEquals(PixelSize(1280, 720), PartImageRenderer.pixelSize(size(15_875, 8_930), 1280))
        assertEquals(PixelSize(600, 849), PartImageRenderer.pixelSize(size(11_906, 16_838), 600))
    }

    @Test
    fun pixelSize_limitsTheLongerSideAndRejectsEmptySizes() {
        assertEquals(PixelSize(3840, 1920), PartImageRenderer.pixelSize(size(10_000, 5_000), 10_000))
        assertEquals(PixelSize(1920, 3840), PartImageRenderer.pixelSize(size(5_000, 10_000), 10_000))
        assertEquals(PixelSize(64, 32), PartImageRenderer.pixelSize(size(10_000, 5_000), 10))
        assertNull(PartImageRenderer.pixelSize(size(0, 5_000), 500))
        assertNull(PartImageRenderer.pixelSize(size(10_000, 5_000), 0))
    }
}
