package com.libreproject.core.canvas

import android.graphics.Paint as AndroidPaint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcHeaderEntry
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip

internal data class CalcHeaderPalette(
    val headerBgColor: Color,
    val activeHeaderBgColor: Color,
    val borderColor: Color,
    val freezeLineColor: Color,
    val resizeGuideColor: Color,
    val headerTextColorArgb: Int,
    val activeHeaderTextColorArgb: Int,
)

internal data class ActiveHeaderResizeGuide(
    val axis: CalcHeaderAxis,
    val entry: CalcHeaderEntry,
    val guideScreenPx: Float,
)

internal fun DrawScope.drawCalcHeaders(
    calcState: CalcSpreadsheetState,
    selectionOverlay: SelectionOverlayState,
    viewportController: ViewportController,
    colLayoutIndex: CalcAxisLayoutIndex,
    rowLayoutIndex: CalcAxisLayoutIndex,
    colHeaderHeightPx: Float,
    rowHeaderWidthPx: Float,
    palette: CalcHeaderPalette,
    labelPaint: AndroidPaint,
    resizeDashEffect: PathEffect,
    activeResizeGuide: ActiveHeaderResizeGuide?,
) {
    val snapshot = viewportController.currentSnapshot()
    val activeCol = selectionOverlay.cellCursor?.column
    val activeRow = selectionOverlay.cellCursor?.row
    val selectionArea = selectionOverlay.cellSelectionArea
    val borderStrokePx = 1.dp.toPx()

    drawFreezePaneLines(
        calcState = calcState,
        snapshot = snapshot,
        colLayoutIndex = colLayoutIndex,
        rowLayoutIndex = rowLayoutIndex,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        freezeLineColor = palette.freezeLineColor,
    )

    drawColumnHeaderStrip(
        visibleCols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, colLayoutIndex, viewportController),
        snapshot = snapshot,
        activeCol = activeCol,
        selectionArea = selectionArea,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        borderStrokePx = borderStrokePx,
        palette = palette,
        labelPaint = labelPaint,
    )

    drawRowHeaderStrip(
        visibleRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, rowLayoutIndex, viewportController),
        snapshot = snapshot,
        activeRow = activeRow,
        selectionArea = selectionArea,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        borderStrokePx = borderStrokePx,
        palette = palette,
        labelPaint = labelPaint,
    )

    drawSelectAllCorner(
        rowHeaderWidthPx = rowHeaderWidthPx,
        colHeaderHeightPx = colHeaderHeightPx,
        borderStrokePx = borderStrokePx,
        palette = palette,
    )

    if (activeResizeGuide != null) {
        drawHeaderResizeGuide(
            guide = activeResizeGuide,
            resizeGuideColor = palette.resizeGuideColor,
            resizeDashEffect = resizeDashEffect,
        )
    }
}

private fun DrawScope.drawFreezePaneLines(
    calcState: CalcSpreadsheetState,
    snapshot: ViewportSnapshot,
    colLayoutIndex: CalcAxisLayoutIndex,
    rowLayoutIndex: CalcAxisLayoutIndex,
    colHeaderHeightPx: Float,
    rowHeaderWidthPx: Float,
    freezeLineColor: Color,
) {
    if (!calcState.isFrozenPanes) return
    val strokePx = 2.5.dp.toPx()
    if (calcState.frozenColumnCount > 0) {
        val freezeXTwip = colLayoutIndex.startTwipOf(calcState.frozenColumnCount)
        val freezeXPx = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, Twip(freezeXTwip), snapshot)
        if (freezeXPx > rowHeaderWidthPx && freezeXPx < size.width) {
            drawLine(
                color = freezeLineColor,
                start = Offset(freezeXPx, colHeaderHeightPx),
                end = Offset(freezeXPx, size.height),
                strokeWidth = strokePx,
            )
        }
    }
    if (calcState.frozenRowCount > 0) {
        val freezeYTwip = rowLayoutIndex.startTwipOf(calcState.frozenRowCount)
        val freezeYPx = twipToAxisScreenPx(CalcHeaderAxis.ROW, Twip(freezeYTwip), snapshot)
        if (freezeYPx > colHeaderHeightPx && freezeYPx < size.height) {
            drawLine(
                color = freezeLineColor,
                start = Offset(rowHeaderWidthPx, freezeYPx),
                end = Offset(size.width, freezeYPx),
                strokeWidth = strokePx,
            )
        }
    }
}

private fun DrawScope.drawColumnHeaderStrip(
    visibleCols: List<CalcHeaderEntry>,
    snapshot: ViewportSnapshot,
    activeCol: Int?,
    selectionArea: com.libreproject.core.model.TwipRect?,
    colHeaderHeightPx: Float,
    rowHeaderWidthPx: Float,
    borderStrokePx: Float,
    palette: CalcHeaderPalette,
    labelPaint: AndroidPaint,
) {
    drawRect(
        color = palette.headerBgColor,
        topLeft = Offset(rowHeaderWidthPx, 0f),
        size = Size((size.width - rowHeaderWidthPx).coerceAtLeast(0f), colHeaderHeightPx),
    )
    for (col in visibleCols) {
        val leftPx = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, col.startTwip, snapshot)
        val rightPx = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, col.endTwip, snapshot)
        if (rightPx <= rowHeaderWidthPx || leftPx >= size.width) continue
        val clippedLeft = leftPx.coerceAtLeast(rowHeaderWidthPx)
        val clippedRight = rightPx.coerceAtMost(size.width)
        val isHighlighted = col.index == activeCol || (
            selectionArea != null &&
                col.endTwip.value > selectionArea.x.value &&
                col.startTwip.value < selectionArea.right.value
            )
        if (isHighlighted) {
            drawRect(
                color = palette.activeHeaderBgColor,
                topLeft = Offset(clippedLeft, 0f),
                size = Size((clippedRight - clippedLeft).coerceAtLeast(0f), colHeaderHeightPx),
            )
        }
        drawLine(
            color = palette.borderColor,
            start = Offset(rightPx, 0f),
            end = Offset(rightPx, colHeaderHeightPx),
            strokeWidth = borderStrokePx,
        )
        if (clippedRight - clippedLeft >= 16f) {
            drawCenteredHeaderLabel(
                paint = labelPaint,
                text = col.label,
                centerX = (clippedLeft + clippedRight) * 0.5f,
                centerY = colHeaderHeightPx * 0.5f,
                colorArgb = if (isHighlighted) palette.activeHeaderTextColorArgb else palette.headerTextColorArgb,
            )
        }
    }
    drawLine(
        color = palette.borderColor,
        start = Offset(rowHeaderWidthPx, colHeaderHeightPx),
        end = Offset(size.width, colHeaderHeightPx),
        strokeWidth = borderStrokePx,
    )
}

private fun DrawScope.drawRowHeaderStrip(
    visibleRows: List<CalcHeaderEntry>,
    snapshot: ViewportSnapshot,
    activeRow: Int?,
    selectionArea: com.libreproject.core.model.TwipRect?,
    colHeaderHeightPx: Float,
    rowHeaderWidthPx: Float,
    borderStrokePx: Float,
    palette: CalcHeaderPalette,
    labelPaint: AndroidPaint,
) {
    drawRect(
        color = palette.headerBgColor,
        topLeft = Offset(0f, colHeaderHeightPx),
        size = Size(rowHeaderWidthPx, (size.height - colHeaderHeightPx).coerceAtLeast(0f)),
    )
    for (row in visibleRows) {
        val topPx = twipToAxisScreenPx(CalcHeaderAxis.ROW, row.startTwip, snapshot)
        val bottomPx = twipToAxisScreenPx(CalcHeaderAxis.ROW, row.endTwip, snapshot)
        if (bottomPx <= colHeaderHeightPx || topPx >= size.height) continue
        val clippedTop = topPx.coerceAtLeast(colHeaderHeightPx)
        val clippedBottom = bottomPx.coerceAtMost(size.height)
        val isHighlighted = row.index == activeRow || (
            selectionArea != null &&
                row.endTwip.value > selectionArea.y.value &&
                row.startTwip.value < selectionArea.bottom.value
            )
        if (isHighlighted) {
            drawRect(
                color = palette.activeHeaderBgColor,
                topLeft = Offset(0f, clippedTop),
                size = Size(rowHeaderWidthPx, (clippedBottom - clippedTop).coerceAtLeast(0f)),
            )
        }
        drawLine(
            color = palette.borderColor,
            start = Offset(0f, bottomPx),
            end = Offset(rowHeaderWidthPx, bottomPx),
            strokeWidth = borderStrokePx,
        )
        if (clippedBottom - clippedTop >= 12f) {
            drawCenteredHeaderLabel(
                paint = labelPaint,
                text = row.label,
                centerX = rowHeaderWidthPx * 0.5f,
                centerY = (clippedTop + clippedBottom) * 0.5f,
                colorArgb = if (isHighlighted) palette.activeHeaderTextColorArgb else palette.headerTextColorArgb,
            )
        }
    }
    drawLine(
        color = palette.borderColor,
        start = Offset(rowHeaderWidthPx, colHeaderHeightPx),
        end = Offset(rowHeaderWidthPx, size.height),
        strokeWidth = borderStrokePx,
    )
}

private fun DrawScope.drawSelectAllCorner(
    rowHeaderWidthPx: Float,
    colHeaderHeightPx: Float,
    borderStrokePx: Float,
    palette: CalcHeaderPalette,
) {
    drawRect(
        color = palette.headerBgColor,
        topLeft = Offset.Zero,
        size = Size(rowHeaderWidthPx, colHeaderHeightPx),
    )
    drawLine(
        color = palette.borderColor,
        start = Offset(rowHeaderWidthPx, 0f),
        end = Offset(rowHeaderWidthPx, colHeaderHeightPx),
        strokeWidth = borderStrokePx,
    )
    drawLine(
        color = palette.borderColor,
        start = Offset(0f, colHeaderHeightPx),
        end = Offset(rowHeaderWidthPx, colHeaderHeightPx),
        strokeWidth = borderStrokePx,
    )
}

private fun DrawScope.drawHeaderResizeGuide(
    guide: ActiveHeaderResizeGuide,
    resizeGuideColor: Color,
    resizeDashEffect: PathEffect,
) {
    val strokePx = 2.dp.toPx()
    if (guide.axis == CalcHeaderAxis.COLUMN) {
        drawLine(
            color = resizeGuideColor,
            start = Offset(guide.guideScreenPx, 0f),
            end = Offset(guide.guideScreenPx, size.height),
            strokeWidth = strokePx,
            pathEffect = resizeDashEffect,
        )
    } else {
        drawLine(
            color = resizeGuideColor,
            start = Offset(0f, guide.guideScreenPx),
            end = Offset(size.width, guide.guideScreenPx),
            strokeWidth = strokePx,
            pathEffect = resizeDashEffect,
        )
    }
}

private fun DrawScope.drawCenteredHeaderLabel(
    paint: AndroidPaint,
    text: String,
    centerX: Float,
    centerY: Float,
    colorArgb: Int,
) {
    paint.color = colorArgb
    val baseline = centerY - (paint.descent() + paint.ascent()) * 0.5f
    drawContext.canvas.nativeCanvas.drawText(text, centerX, baseline, paint)
}
