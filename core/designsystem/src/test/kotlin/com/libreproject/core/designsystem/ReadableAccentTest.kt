package com.libreproject.core.designsystem

import androidx.compose.ui.graphics.Color
import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadableAccentTest {

    @Test
    fun readableAccent_isLegibleOnLightAndDarkBackgrounds() {
        val backgrounds = listOf(Color.White, Color(0xFFF3EDF7), Color(0xFF777777), Color(0xFF1D1B20), Color.Black)
        for (family in DocumentFamily.entries) {
            for (background in backgrounds) {
                val accent = DocumentFamilyTokens.readableAccent(family, background)
                val contrast = DocumentFamilyTokens.contrast(accent, background)
                assertTrue("$family on $background: $contrast", contrast >= DocumentFamilyTokens.MIN_TEXT_CONTRAST)
            }
        }
    }

    @Test
    fun readableAccent_keepsAColorThatIsLegibleAlready() {
        assertEquals(
            DocumentFamilyTokens.BaseAccent,
            DocumentFamilyTokens.readableAccent(DocumentFamily.BASE, Color.White),
        )
    }
}
