package com.libreproject.core.canvas

import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/**
 * The engine puts buttons on the grid that open a list: AutoFilter and pivot fields at the lower right
 * of their own cell, a validity list at the left of the cell after it. The bundled engine has no
 * layout for these lists and does not survive the attempt, and it does not tell where the buttons are.
 * A press is therefore moved out of the places they can be in, within the cell it is on.
 */
internal object CalcCellButtons {
    private const val TWIPS_PER_PX_AT_100_PERCENT = 15.0
    private const val MAX_BUTTON_PX = 18

    /** For the engine's rounding of points and sizes to whole pixels. */
    private const val MARGIN_PX = 2.0

    /** Where to press for a press at the given point; the text being edited and a selected shape need it as it is. */
    fun pressPoint(
        layout: CalcSheetLayout.Scaled,
        overlay: SelectionOverlayState,
        xTwip: Twip,
        yTwip: Twip,
    ): Pair<Twip, Twip> {
        val cell = overlay.cellCursor?.bounds
        val isExact = overlay.graphicSelection?.bounds?.containsPoint(xTwip, yTwip) == true ||
            (overlay.isCaretVisible && cell?.containsPoint(xTwip, yTwip) == true)
        return if (isExact) xTwip to yTwip else pointBeside(layout, cell, xTwip, yTwip)
    }

    /** [cellCursor] is the current cell, the only one that can have a validity list button. */
    fun pointBeside(
        layout: CalcSheetLayout.Scaled,
        cellCursor: TwipRect?,
        xTwip: Twip,
        yTwip: Twip,
    ): Pair<Twip, Twip> {
        val point = xTwip to yTwip
        if (xTwip.value < 0L || yTwip.value < 0L) return point
        val column = layout.columns.firstVisibleIndex(xTwip.value)
        val row = layout.rows.firstVisibleIndex(yTwip.value)
        val left = layout.columns.startTwipOf(column)
        val top = layout.rows.startTwipOf(row)
        val pixelsPerTwip = layout.pixelsPerTwip
        val widthPx = (layout.columns.startTwipOf(column + 1) - left) * pixelsPerTwip
        val heightPx = (layout.rows.startTwipOf(row + 1) - top) * pixelsPerTwip
        val xPx = (xTwip.value - left) * pixelsPerTwip
        val yPx = (yTwip.value - top) * pixelsPerTwip

        val zoom = maxOf(pixelsPerTwip * TWIPS_PER_PX_AT_100_PERCENT, 1.0)
        val filterLeftPx = widthPx - minOf(widthPx / 2, MAX_BUTTON_PX.toDouble()) * zoom - MARGIN_PX
        val filterTopPx = heightPx - MAX_BUTTON_PX * zoom - MARGIN_PX
        val listRightPx = MAX_BUTTON_PX * zoom + MARGIN_PX
        val isAfterCursor = cellCursor != null &&
            (left - cellCursor.right.value) * pixelsPerTwip in -MARGIN_PX..MARGIN_PX &&
            yTwip.value in cellCursor.y.value..cellCursor.bottom.value

        val movedPx = when {
            // A cell of a few pixels has no place beside the button.
            xPx >= filterLeftPx && yPx >= filterTopPx && filterLeftPx > 1.0 -> filterLeftPx - 1.0
            isAfterCursor && xPx <= listRightPx && listRightPx + 1.0 < filterLeftPx -> listRightPx + 1.0
            else -> return point
        }
        return Twip(left + (movedPx / pixelsPerTwip).toLong()) to yTwip
    }
}
