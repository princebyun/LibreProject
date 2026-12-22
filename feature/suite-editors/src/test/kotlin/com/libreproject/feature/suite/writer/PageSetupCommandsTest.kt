package com.libreproject.feature.suite.writer

import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageSetupCommandsTest {

    @Test
    fun commands_turnThePageBeforeSizingIt() {
        val commands = PageSetupCommands.commands(
            landscape = true,
            currentLandscape = false,
            size = PaperSize.A5,
            margins = PageMargins(top = 100, bottom = 200, left = 300, right = 400),
        )
        assertEquals(
            listOf(
                UnoCommand.PAGE_ORIENTATION to mapOf("isLandscape" to UnoArgValue.Bool(true)),
                UnoCommand.PAGE_SIZE to mapOf(
                    "AttributePageSize.Width" to UnoArgValue.Int32(21_000),
                    "AttributePageSize.Height" to UnoArgValue.Int32(14_800),
                ),
                UnoCommand.PAGE_LEFT_RIGHT_MARGIN to mapOf(
                    "Page.Left" to UnoArgValue.Int32(300),
                    "Page.Right" to UnoArgValue.Int32(400),
                ),
                UnoCommand.PAGE_TOP_BOTTOM_MARGIN to mapOf(
                    "Page.Upper" to UnoArgValue.Int32(100),
                    "Page.Lower" to UnoArgValue.Int32(200),
                ),
            ),
            commands,
        )
    }

    @Test
    fun commands_leaveOutWhatDoesNotChange() {
        assertTrue(PageSetupCommands.commands(landscape = true, currentLandscape = true, size = null, margins = null).isEmpty())
        val kept = PageSetupCommands.commands(landscape = true, currentLandscape = true, size = PaperSize.A4, margins = null)
        assertEquals(UnoArgValue.Int32(29_700), kept.single().second["AttributePageSize.Width"])
    }

    @Test
    fun margins_mustLeaveRoomForText() {
        assertEquals(1_270, PageSetupCommands.parseMillimetres("12,7"))
        assertNull(PageSetupCommands.parseMillimetres("-1"))
        assertNull(PageSetupCommands.parseMillimetres("NaN"))
        val wide = PageMargins(top = 2_000, bottom = 2_000, left = 9_000, right = 9_000)
        assertTrue(PageSetupCommands.fits(wide, PaperSize.A4, landscape = false))
        assertFalse(PageSetupCommands.fits(wide, PaperSize.A5, landscape = false))
        assertTrue(PageSetupCommands.fits(wide, PaperSize.A5, landscape = true))
        assertFalse(PageSetupCommands.fits(wide, size = null, landscape = true))
    }
}
