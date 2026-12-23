package com.libreproject.core.canvas

import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/**
 * The engine puts buttons on the grid that open a list: AutoFilter and pivot fields at the lower right
 * of their own cell, a validity list at the left of the cell after it. The bundled engine has no
 * layout for these lists and does not survive the attempt, and it does not tell where the filter
 * buttons are. A press is therefore moved out of the places they can be in, within the cell it is on.
 *
 * What this costs: a small shape in such a place cannot be selected by pressing it, and a narrow cell
 * after one with a list may have no place to press at all until another cell was selected. And in a
 * merged cell whose last column is narrower than a filter button, a press on the button still opens
 * its list.
 */
internal object CalcCellButtons {
    private const val TWIPS_PER_PX_AT_100_PERCENT = 15.0
    private const val MAX_BUTTON_PX = 18

    /** For the engine's rounding of points and sizes to whole pixels. */
    private const val MARGIN_PX = 2.0

    /**
     * Where to press for a press at the given point, `null` where nothing but the buttons is. The text
     * being edited ([editedCells], see [EditedCellArea]) and a selected shape need the point as it is.
     */
    fun pressPoint(
        layout: CalcSheetLayout.Scaled,
        overlay: SelectionOverlayState,
        editedCells: TwipRect?,
        xTwip: Twip,
        yTwip: Twip,
    ): Pair<Twip, Twip>? {
        val isExact = overlay.graphicSelection?.bounds?.containsPoint(xTwip, yTwip) == true ||
            (editedCells != null && layout.isOnCellOf(editedCells, xTwip, yTwip))
        return if (isExact) xTwip to yTwip else pointBeside(layout, overlay, xTwip, yTwip)
    }

    private fun CalcSheetLayout.Scaled.isOnCellOf(area: TwipRect, xTwip: Twip, yTwip: Twip): Boolean {
        fun CalcAxisLayoutIndex.isOnSame(point: Twip, start: Twip, end: Twip): Boolean {
            val last = (end.value - 1).coerceAtLeast(start.value)
            return point.value >= 0L &&
                firstVisibleIndex(point.value) in firstVisibleIndex(start.value.coerceAtLeast(0L))..firstVisibleIndex(last.coerceAtLeast(0L))
        }
        return columns.isOnSame(xTwip, area.x, area.right) && rows.isOnSame(yTwip, area.y, area.bottom)
    }

    private fun pointBeside(
        layout: CalcSheetLayout.Scaled,
        overlay: SelectionOverlayState,
        xTwip: Twip,
        yTwip: Twip,
    ): Pair<Twip, Twip>? {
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

        val filterLeftPx = filterLeftPx(widthPx, zoom = maxOf(pixelsPerTwip * TWIPS_PER_PX_AT_100_PERCENT, 1.0))
        val filterTopPx = heightPx - MAX_BUTTON_PX * maxOf(pixelsPerTwip * TWIPS_PER_PX_AT_100_PERCENT, 1.0) - MARGIN_PX
        // Only the current cell has a list button, which does not grow with the zoom.
        val listRightPx = MAX_BUTTON_PX + MARGIN_PX
        val cellCursor = overlay.cellCursor
        val cursorBounds = cellCursor?.bounds
        val isAfterCursor = cursorBounds != null &&
            (left - cursorBounds.right.value) * pixelsPerTwip in -MARGIN_PX..MARGIN_PX &&
            yTwip.value in cursorBounds.y.value..cursorBounds.bottom.value
        val hasListButton = isAfterCursor && overlay.isListButtonShown

        // A cell of a few pixels has no place beside the button.
        val isFilterHeight = yPx >= filterTopPx && filterLeftPx > 1.0
        val isOnFilter = isFilterHeight && xPx >= filterLeftPx
        val isOnList = isAfterCursor && xPx <= listRightPx
        val beforeFilterPx = filterLeftPx - 1.0
        val afterListPx = listRightPx + 1.0
        val movedPx = when {
            // The list button is there for certain, so what avoids the other one must avoid it too.
            hasListButton && (isOnFilter || isOnList) -> {
                val beside = when {
                    isOnFilter -> beforeFilterPx
                    isFilterHeight -> minOf(afterListPx, beforeFilterPx)
                    else -> afterListPx
                }
                if (beside <= MAX_BUTTON_PX || beside >= widthPx) return null
                beside
            }
            isOnFilter -> beforeFilterPx
            isOnList && afterListPx < filterLeftPx -> afterListPx
            else -> return point
        }
        return Twip(left + (movedPx / pixelsPerTwip).toLong()) to yTwip
    }

    /**
     * The button is up to half of its cell wide. The column may be the last one of a merged cell,
     * whose button is wider: that is allowed for where the column has room beside it.
     */
    private fun filterLeftPx(widthPx: Double, zoom: Double): Double {
        val besideFullWidth = widthPx - MAX_BUTTON_PX * zoom - MARGIN_PX
        if (besideFullWidth > 1.0) return besideFullWidth
        return widthPx - minOf(widthPx / 2, MAX_BUTTON_PX.toDouble()) * zoom - MARGIN_PX
    }
}

/**
 * The cells the text being edited reaches over, as far as the text cursor has shown it. The engine
 * widens the edited area over the cells beside it as the text grows, and does not narrow it again.
 */
internal class EditedCellArea {
    private var cell: TwipRect? = null

    /** `null` while no cell is being edited. */
    var bounds: TwipRect? = null
        private set

    fun update(overlay: SelectionOverlayState) {
        // A shape has a text cursor of its own while the cell cursor stays where it was.
        val edited = overlay.cellCursor?.bounds?.takeIf { overlay.isCaretVisible && overlay.graphicSelection == null }
        if (edited == null || edited != cell) bounds = edited
        cell = edited
        val area = bounds ?: return
        val caret = overlay.caretRect ?: return
        if (caret.y.value > area.bottom.value || caret.bottom.value < area.y.value) return
        val x = minOf(area.x.value, caret.x.value)
        val y = minOf(area.y.value, caret.y.value)
        bounds = TwipRect(
            x = Twip(x),
            y = Twip(y),
            width = Twip(maxOf(area.right.value, caret.right.value) - x),
            height = Twip(maxOf(area.bottom.value, caret.bottom.value) - y),
        )
    }
}
