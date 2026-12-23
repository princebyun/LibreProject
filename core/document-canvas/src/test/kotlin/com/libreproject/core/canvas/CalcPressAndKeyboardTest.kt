package com.libreproject.core.canvas

import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.GraphicSelectionState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcPressAndKeyboardTest {

    private fun rect(x: Long, y: Long, width: Long, height: Long) = TwipRect(Twip(x), Twip(y), Twip(width), Twip(height))

    /** B is 3000 twips wide, C has no room beside a button. Rows are 256 twips (17 px) high, row 3 is 1500. */
    private fun layoutAt(zoomMilli: Int) = CalcSheetLayout(
        sheetGeometry(columns = mapOf(0 to 1500L, 1 to 3000L, 2 to 75L), rows = mapOf(2 to 1500L)),
    ).at(
        ViewportController(dpi = 96f).apply {
            updateViewportSize(1200, 800)
            setZoomMilli(zoomMilli)
        },
    )

    private val overlay = SelectionOverlayState(cellCursor = CellCursorState(rect(0, 0, 1500, 255), 0, 0, "A1", ""))

    private fun pressX(x: Long, y: Long, overlay: SelectionOverlayState = this.overlay, zoomMilli: Int = 1000): Long {
        val (pressX, pressY) = CalcCellButtons.pressPoint(layoutAt(zoomMilli), overlay, Twip(x), Twip(y))
        assertEquals("only sideways", y, pressY.value)
        return pressX.value
    }

    @Test
    fun aPressWhereAFilterButtonCanBe_movesBesideItWithinTheCell() {
        for (zoomMilli in listOf(500, 1000, 3000)) {
            val buttonTwips = 18L * maxOf(15L, 15_000L / zoomMilli)
            val moved = pressX(4400, 100, zoomMilli = zoomMilli)
            assertTrue("$zoomMilli: $moved", moved in 1500L + 300L until 4500L - buttonTwips)
            assertTrue("a short way", 4400 - moved < 2 * buttonTwips)
        }
        assertEquals("the middle of the cell", 3000, pressX(3000, 100))
        assertEquals("above the button of a tall cell", 4400, pressX(4400, 600))
    }

    @Test
    fun aPressWhereTheListButtonOfTheCurrentCellCanBe_movesBesideIt() {
        val moved = pressX(1520, 100)
        assertTrue("$moved", moved in 1500L + 270L..1500L + 400L)
        assertEquals("another row", 1520, pressX(1520, 300))
        assertEquals("no current cell", 1520, pressX(1520, 100, SelectionOverlayState()))
    }

    @Test
    fun aPressThatNeedsItsExactPlace_staysThere() {
        assertEquals("a cell without room beside the button", 4560, pressX(4560, 100))
        val editing = overlay.copy(isCaretVisible = true)
        assertEquals("inside the edited text", 1450, pressX(1450, 100, editing))
        assertTrue("another cell while editing", pressX(4400, 100, editing) < 4400)
        val shape = overlay.copy(graphicSelection = GraphicSelectionState(bounds = rect(4000, 0, 2000, 2000)))
        assertEquals("on the selected shape", 4400, pressX(4400, 100, shape))
    }

    @Test
    fun theFirstTapOnACell_onlySelectsIt() {
        fun opens(
            x: Long,
            y: Long,
            overlay: SelectionOverlayState = this.overlay,
            isKeyboardOpen: Boolean = false,
            family: DocumentFamily = DocumentFamily.CALC,
        ) = tapOpensKeyboard(family, overlay, isKeyboardOpen, Twip(x), Twip(y))

        assertFalse("another cell", opens(2000, 100))
        assertFalse("the edge belongs to the next cell", opens(1500, 100))
        assertFalse("no current cell", opens(100, 100, SelectionOverlayState()))
        assertTrue("the selected cell", opens(1499, 100))
        assertTrue("typing cell after cell", opens(2000, 100, isKeyboardOpen = true))
        assertTrue("while editing", opens(2000, 100, overlay.copy(isCaretVisible = true)))
        val shape = GraphicSelectionState(bounds = rect(0, 0, 900, 900))
        assertFalse("a selected shape takes no typing", opens(100, 100, overlay.copy(graphicSelection = shape)))
        for (family in DocumentFamily.entries - DocumentFamily.CALC) assertTrue("$family", opens(2000, 100, family = family))
    }
}
