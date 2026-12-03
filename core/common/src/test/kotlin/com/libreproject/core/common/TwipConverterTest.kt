package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.Twip
import org.junit.Assert.assertEquals
import org.junit.Test

class TwipConverterTest {

    @Test
    fun oneInchInTwips_equalsBaseDpiAt100PercentZoom() {
        val px = TwipConverter.twipToPx(Twip(1440L), dpi = 96f, zoomMilli = 1000)
        assertEquals(96f, px, 0.001f)
    }

    @Test
    fun zoom200Percent_doublesPixelProjectionAndHalvesTwipSpan() {
        val px = TwipConverter.twipToPx(Twip(1440L), dpi = 96f, zoomMilli = 2000)
        assertEquals(192f, px, 0.001f)

        val tileTwipSpan = TwipConverter.pixelSizeToTwipSpan(256, dpi = 96f, zoomMilli = 2000)
        assertEquals(1920L, tileTwipSpan.value)
    }

    @Test
    fun roundTripConversion_preservesCoordinatesWithinOneTwip() {
        val original = Twip(11906L) // A4 width
        val px = TwipConverter.twipToPx(original, dpi = 160f, zoomMilli = 1250)
        val restored = TwipConverter.pxToTwip(px, dpi = 160f, zoomMilli = 1250)
        assertEquals(original.value.toDouble(), restored.value.toDouble(), 1.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroZoom_throwsIllegalArgumentException() {
        TwipConverter.twipToPx(Twip(100L), dpi = 96f, zoomMilli = 0)
    }

    @Test
    fun inferDocumentFamily_mapsAllSixLibreOfficeSuitesCorrectly() {
        assertEquals(DocumentFamily.WRITER, TwipConverter.inferDocumentFamily("report.docx", null))
        assertEquals(DocumentFamily.CALC, TwipConverter.inferDocumentFamily("budget.xlsx", null))
        assertEquals(DocumentFamily.IMPRESS, TwipConverter.inferDocumentFamily("deck.odp", null))
        assertEquals(DocumentFamily.DRAW, TwipConverter.inferDocumentFamily("diagram.odg", null))
        assertEquals(DocumentFamily.MATH, TwipConverter.inferDocumentFamily("formula.odf", null))
        assertEquals(DocumentFamily.BASE, TwipConverter.inferDocumentFamily("inventory.odb", null))
        assertEquals(
            DocumentFamily.CALC,
            TwipConverter.inferDocumentFamily("unknown_blob", "application/vnd.oasis.opendocument.spreadsheet"),
        )
    }
}
