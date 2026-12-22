package com.libreproject.core.canvas

import android.graphics.Paint as AndroidPaint
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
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
    val baseTextSizePx = labelPaint.textSize
    val minTextSizePx = 7.dp.toPx().coerceAtMost(baseTextSizePx)
    val minLabelGapPx = 2.dp.toPx()
    val horizontalPaddingPx = 4.dp.toPx()
    val fm = labelPaint.fontMetrics
    val lineHeightRatio = if (baseTextSizePx > 0f) {
        ((fm.descent - fm.ascent) / baseTextSizePx).coerceIn(1.0f, 1.5f)
    } else {
        1.15f
    }

    drawFreezePaneLines(
        calcState = calcState,
        snapshot = snapshot,
        colLayoutIndex = colLayoutIndex,
        rowLayoutIndex = rowLayoutIndex,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        freezeLineColor = palette.freezeLineColor,
    )

    val visibleCols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, colLayoutIndex, viewportController)
    drawColumnHeaderStrip(
        visibleCols = visibleCols,
        snapshot = snapshot,
        activeCol = activeCol,
        selectionArea = selectionArea,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        borderStrokePx = borderStrokePx,
        palette = palette,
        labelPaint = labelPaint,
        baseTextSizePx = baseTextSizePx,
        minTextSizePx = minTextSizePx,
        minLabelGapPx = minLabelGapPx,
    )

    val visibleRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, rowLayoutIndex, viewportController)
    drawRowHeaderStrip(
        visibleRows = visibleRows,
        snapshot = snapshot,
        activeRow = activeRow,
        selectionArea = selectionArea,
        colHeaderHeightPx = colHeaderHeightPx,
        rowHeaderWidthPx = rowHeaderWidthPx,
        borderStrokePx = borderStrokePx,
        palette = palette,
        labelPaint = labelPaint,
        baseTextSizePx = baseTextSizePx,
        minTextSizePx = minTextSizePx,
        minLabelGapPx = minLabelGapPx,
        lineHeightRatio = lineHeightRatio,
        maxRowLabelWidthPx = (rowHeaderWidthPx - horizontalPaddingPx).coerceAtLeast(1f),
    )
    labelPaint.textSize = baseTextSizePx

    clipRect(left = rowHeaderWidthPx, bottom = colHeaderHeightPx) {
        for (marker in computeCalcHiddenMarkers(visibleCols, colLayoutIndex)) {
            val x = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, marker.atTwip, snapshot)
            drawHiddenMarker(Offset(x, 0f), Offset(x, colHeaderHeightPx), Offset(HIDDEN_MARKER_GAP.toPx(), 0f), palette)
        }
    }
    clipRect(top = colHeaderHeightPx, right = rowHeaderWidthPx) {
        for (marker in computeCalcHiddenMarkers(visibleRows, rowLayoutIndex)) {
            val y = twipToAxisScreenPx(CalcHeaderAxis.ROW, marker.atTwip, snapshot)
            drawHiddenMarker(Offset(0f, y), Offset(rowHeaderWidthPx, y), Offset(0f, HIDDEN_MARKER_GAP.toPx()), palette)
        }
    }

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

private val HIDDEN_MARKER_GAP = 2.dp

/** Two lines [gap] to either side of the edge, over the plain divider. */
private fun DrawScope.drawHiddenMarker(start: Offset, end: Offset, gap: Offset, palette: CalcHeaderPalette) {
    val strokePx = 1.5.dp.toPx()
    drawLine(palette.freezeLineColor, start - gap, end - gap, strokePx)
    drawLine(palette.freezeLineColor, start + gap, end + gap, strokePx)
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
    baseTextSizePx: Float,
    minTextSizePx: Float,
    minLabelGapPx: Float,
) {
    drawRect(
        color = palette.headerBgColor,
        topLeft = Offset(rowHeaderWidthPx, 0f),
        size = Size((size.width - rowHeaderWidthPx).coerceAtLeast(0f), colHeaderHeightPx),
    )
    val labelCandidates = ArrayList<CalcHeaderLabelCandidate>(visibleCols.size)
    for (col in visibleCols) {
        val leftPx = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, col.startTwip, snapshot)
        val rightPx = twipToAxisScreenPx(CalcHeaderAxis.COLUMN, col.endTwip, snapshot)
        if (rightPx <= rowHeaderWidthPx || leftPx >= size.width) continue
        val clippedLeft = leftPx.coerceAtLeast(rowHeaderWidthPx)
        val clippedRight = rightPx.coerceAtMost(size.width)
        val isActive = col.index == activeCol
        val isHighlighted = isActive || (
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
        labelCandidates += CalcHeaderLabelCandidate(
            entryIndex = col.index,
            text = col.label,
            startPx = leftPx,
            endPx = rightPx,
            isHighlighted = isHighlighted,
            isActive = isActive,
        )
    }
    val colPlacements = planCalcHeaderLabels(
        candidates = labelCandidates,
        stripStartPx = rowHeaderWidthPx,
        stripEndPx = size.width,
        baseTextSizePx = baseTextSizePx,
        minTextSizePx = minTextSizePx,
        minGapPx = minLabelGapPx,
        measurePrimarySpanPx = { text, textSize ->
            labelPaint.textSize = textSize
            labelPaint.measureText(text)
        },
    )
    clipRect(left = rowHeaderWidthPx, top = 0f, right = size.width, bottom = colHeaderHeightPx) {
        for (placement in colPlacements) {
            labelPaint.textSize = placement.textSizePx
            drawCenteredHeaderLabel(
                paint = labelPaint,
                text = placement.text,
                centerX = placement.centerPx,
                centerY = colHeaderHeightPx * 0.5f,
                colorArgb = if (placement.isHighlighted) palette.activeHeaderTextColorArgb else palette.headerTextColorArgb,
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
    baseTextSizePx: Float,
    minTextSizePx: Float,
    minLabelGapPx: Float,
    lineHeightRatio: Float,
    maxRowLabelWidthPx: Float,
) {
    drawRect(
        color = palette.headerBgColor,
        topLeft = Offset(0f, colHeaderHeightPx),
        size = Size(rowHeaderWidthPx, (size.height - colHeaderHeightPx).coerceAtLeast(0f)),
    )
    val labelCandidates = ArrayList<CalcHeaderLabelCandidate>(visibleRows.size)
    for (row in visibleRows) {
        val topPx = twipToAxisScreenPx(CalcHeaderAxis.ROW, row.startTwip, snapshot)
        val bottomPx = twipToAxisScreenPx(CalcHeaderAxis.ROW, row.endTwip, snapshot)
        if (bottomPx <= colHeaderHeightPx || topPx >= size.height) continue
        val clippedTop = topPx.coerceAtLeast(colHeaderHeightPx)
        val clippedBottom = bottomPx.coerceAtMost(size.height)
        val isActive = row.index == activeRow
        val isHighlighted = isActive || (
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
        labelCandidates += CalcHeaderLabelCandidate(
            entryIndex = row.index,
            text = row.label,
            startPx = topPx,
            endPx = bottomPx,
            isHighlighted = isHighlighted,
            isActive = isActive,
        )
    }
    val rowPlacements = planCalcHeaderLabels(
        candidates = labelCandidates,
        stripStartPx = colHeaderHeightPx,
        stripEndPx = size.height,
        baseTextSizePx = baseTextSizePx,
        minTextSizePx = minTextSizePx,
        minGapPx = minLabelGapPx,
        maxCrossSpanPx = maxRowLabelWidthPx,
        measurePrimarySpanPx = { _, textSize -> textSize * lineHeightRatio },
        measureCrossSpanPx = { text, textSize ->
            labelPaint.textSize = textSize
            labelPaint.measureText(text)
        },
    )
    clipRect(left = 0f, top = colHeaderHeightPx, right = rowHeaderWidthPx, bottom = size.height) {
        for (placement in rowPlacements) {
            labelPaint.textSize = placement.textSizePx
            drawCenteredHeaderLabel(
                paint = labelPaint,
                text = placement.text,
                centerX = rowHeaderWidthPx * 0.5f,
                centerY = placement.centerPx,
                colorArgb = if (placement.isHighlighted) palette.activeHeaderTextColorArgb else palette.headerTextColorArgb,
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
