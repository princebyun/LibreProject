package com.libreproject.core.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcHeaderEntry
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import android.graphics.Paint as AndroidPaint

/**
 * Computes the cumulative start twip coordinate of header [index] in O(customizedCount),
 * avoiding O(N) iteration even at row 100,000+ in large spreadsheets.
 */
fun computeCalcHeaderStartTwip(
    index: Int,
    defaultSizeTwips: Long,
    customSizesTwips: Map<Int, Long>,
): Long {
    if (index <= 0) return 0L
    var offset = index.toLong() * defaultSizeTwips
    for ((customIdx, customSize) in customSizesTwips) {
        if (customIdx in 0 until index) {
            offset += (customSize - defaultSizeTwips)
        }
    }
    return offset.coerceAtLeast(0L)
}

/**
 * Computes strictly the visible column or row headers intersecting [viewportController]'s
 * current visible document rectangle.
 */
fun computeVisibleCalcHeaders(
    axis: CalcHeaderAxis,
    calcState: CalcSpreadsheetState,
    viewportController: ViewportController,
    maxVisibleCount: Int = 160,
): List<CalcHeaderEntry> {
    val visibleRect = viewportController.visibleDocumentTwipRect()
    val defaultSize = when (axis) {
        CalcHeaderAxis.COLUMN -> CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS
        CalcHeaderAxis.ROW -> CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS
    }
    val customSizes = when (axis) {
        CalcHeaderAxis.COLUMN -> calcState.columnWidthsTwips
        CalcHeaderAxis.ROW -> calcState.rowHeightsTwips
    }
    val visibleStart = when (axis) {
        CalcHeaderAxis.COLUMN -> visibleRect.x.value.coerceAtLeast(0L)
        CalcHeaderAxis.ROW -> visibleRect.y.value.coerceAtLeast(0L)
    }
    val visibleEnd = when (axis) {
        CalcHeaderAxis.COLUMN -> visibleRect.right.value.coerceAtLeast(visibleStart + defaultSize)
        CalcHeaderAxis.ROW -> visibleRect.bottom.value.coerceAtLeast(visibleStart + defaultSize)
    }

    var idx = (visibleStart / defaultSize).toInt().coerceAtLeast(0)
    var start = computeCalcHeaderStartTwip(idx, defaultSize, customSizes)

    // Adjust back if custom widths shifted the starting index earlier
    while (idx > 0 && start > visibleStart) {
        idx -= 1
        val prevSize = customSizes[idx] ?: defaultSize
        start = (start - prevSize).coerceAtLeast(0L)
    }
    // Adjust forward if custom widths pushed start before visibleStart
    while (idx < MAX_CALC_INDEX) {
        val curSize = customSizes[idx] ?: defaultSize
        if (start + curSize > visibleStart) break
        start += curSize
        idx += 1
    }

    val result = ArrayList<CalcHeaderEntry>(32)
    var cursor = start
    while (cursor <= visibleEnd && idx <= MAX_CALC_INDEX && result.size < maxVisibleCount) {
        val size = customSizes[idx] ?: defaultSize
        val label = when (axis) {
            CalcHeaderAxis.COLUMN -> CalcSpreadsheetState.columnIndexToLabel(idx)
            CalcHeaderAxis.ROW -> (idx + 1).toString()
        }
        result += CalcHeaderEntry(
            index = idx,
            label = label,
            startTwip = Twip(cursor),
            sizeTwip = Twip(size),
        )
        cursor += size
        idx += 1
    }
    return result
}

/** Largest share of the narrower header beside a divider that the divider's grab zone may cover. */
const val CALC_DIVIDER_SLOP_FRACTION = 0.25f

/**
 * Grab distance for the divider between two headers [leadingSizePx] and [trailingSizePx] wide: the
 * full [hitSlopPx] for normal headers, but never more than [CALC_DIVIDER_SLOP_FRACTION] of the
 * narrower one, so a header that is thin on screen (zoomed out, or narrow) still has a middle that
 * selects it instead of starting a resize.
 */
fun effectiveCalcDividerSlopPx(hitSlopPx: Float, leadingSizePx: Float, trailingSizePx: Float): Float =
    minOf(hitSlopPx, minOf(leadingSizePx, trailingSizePx).coerceAtLeast(0f) * CALC_DIVIDER_SLOP_FRACTION)

/**
 * Hit-tests whether a touch at [pointerPx] (X for COLUMN, Y for ROW) landed near the
 * trailing resize divider of a visible header entry.
 */
fun hitTestCalcHeaderDivider(
    pointerPx: Float,
    axis: CalcHeaderAxis,
    visibleHeaders: List<CalcHeaderEntry>,
    viewportController: ViewportController,
    hitSlopPx: Float,
): CalcHeaderEntry? {
    var bestEntry: CalcHeaderEntry? = null
    var bestDistance = Float.MAX_VALUE
    for ((position, entry) in visibleHeaders.withIndex()) {
        val edgePx = headerEndScreenPx(axis, entry, viewportController)
        val leadingSizePx = edgePx - headerStartScreenPx(axis, entry, viewportController)
        val next = visibleHeaders.getOrNull(position + 1)
        val trailingSizePx = if (next != null) {
            headerEndScreenPx(axis, next, viewportController) - headerStartScreenPx(axis, next, viewportController)
        } else {
            leadingSizePx
        }
        val slopPx = effectiveCalcDividerSlopPx(hitSlopPx, leadingSizePx, trailingSizePx)
        val dist = kotlin.math.abs(pointerPx - edgePx)
        if (dist <= slopPx && dist < bestDistance) {
            bestDistance = dist
            bestEntry = entry
        }
    }
    return bestEntry
}

/**
 * Hit-tests which header cell body contains [pointerPx].
 */
fun hitTestCalcHeaderCell(
    pointerPx: Float,
    axis: CalcHeaderAxis,
    visibleHeaders: List<CalcHeaderEntry>,
    viewportController: ViewportController,
): CalcHeaderEntry? {
    for (entry in visibleHeaders) {
        val startPx = headerStartScreenPx(axis, entry, viewportController)
        val endPx = headerEndScreenPx(axis, entry, viewportController)
        if (pointerPx in startPx..endPx) {
            return entry
        }
    }
    return null
}

/**
 * Clamps a resized column width or row height to Calc-safe twip bounds.
 */
fun computeResizedHeaderTwips(
    axis: CalcHeaderAxis,
    entry: CalcHeaderEntry,
    draggedEndTwip: Twip,
): Twip {
    val raw = draggedEndTwip.value - entry.startTwip.value
    val clamped = when (axis) {
        CalcHeaderAxis.COLUMN -> raw.coerceIn(
            CalcSpreadsheetState.MIN_COLUMN_WIDTH_TWIPS,
            CalcSpreadsheetState.MAX_COLUMN_WIDTH_TWIPS,
        )
        CalcHeaderAxis.ROW -> raw.coerceIn(
            CalcSpreadsheetState.MIN_ROW_HEIGHT_TWIPS,
            CalcSpreadsheetState.MAX_ROW_HEIGHT_TWIPS,
        )
    }
    return Twip(clamped)
}

private fun headerStartScreenPx(
    axis: CalcHeaderAxis,
    entry: CalcHeaderEntry,
    viewportController: ViewportController,
): Float = when (axis) {
    CalcHeaderAxis.COLUMN -> viewportController.documentTwipRectToScreenRect(
        TwipRect(entry.startTwip, Twip.ZERO, entry.sizeTwip, Twip(10L)),
    ).left
    CalcHeaderAxis.ROW -> viewportController.documentTwipRectToScreenRect(
        TwipRect(Twip.ZERO, entry.startTwip, Twip(10L), entry.sizeTwip),
    ).top
}

private fun headerEndScreenPx(
    axis: CalcHeaderAxis,
    entry: CalcHeaderEntry,
    viewportController: ViewportController,
): Float = when (axis) {
    CalcHeaderAxis.COLUMN -> viewportController.documentTwipRectToScreenRect(
        TwipRect(entry.startTwip, Twip.ZERO, entry.sizeTwip, Twip(10L)),
    ).right
    CalcHeaderAxis.ROW -> viewportController.documentTwipRectToScreenRect(
        TwipRect(Twip.ZERO, entry.startTwip, Twip(10L), entry.sizeTwip),
    ).bottom
}

private data class ActiveHeaderResizeGuide(
    val axis: CalcHeaderAxis,
    val entry: CalcHeaderEntry,
    val guideScreenPx: Float,
)

/**
 * Draw-phase zero-recomposition Calc column (`A, B, C...`) & row (`1, 2, 3...`) header ruler
 * with touch-drag resize guides, header tap-to-select, Select-All corner, and Freeze Panes dividers.
 */
@Composable
fun CalcHeadersOverlay(
    calcState: CalcSpreadsheetState,
    selectionOverlay: SelectionOverlayState,
    viewportController: ViewportController,
    viewportRevisionProvider: () -> Long,
    isReadOnly: Boolean,
    onHeaderResize: (CalcHeaderAxis, Int, Twip) -> Unit,
    onHeaderTap: (CalcHeaderAxis, Int) -> Unit,
    onSelectAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val headerBgColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val activeHeaderBgColor = MaterialTheme.colorScheme.primaryContainer
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val freezeLineColor = MaterialTheme.colorScheme.primary
    val resizeGuideColor = MaterialTheme.colorScheme.tertiary
    val headerTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val activeHeaderTextColor = MaterialTheme.colorScheme.onPrimaryContainer

    val density = LocalDensity.current
    val colHeaderHeightPx = with(density) { 26.dp.toPx() }
    val rowHeaderWidthPx = with(density) { 44.dp.toPx() }
    val dividerHitSlopPx = with(density) { 12.dp.toPx() }
    val labelTextSizePx = with(density) { 11.dp.toPx() }

    val latestCalcState by rememberUpdatedState(calcState)
    val latestIsReadOnly by rememberUpdatedState(isReadOnly)
    val latestOnResize by rememberUpdatedState(onHeaderResize)
    val latestOnHeaderTap by rememberUpdatedState(onHeaderTap)
    val latestOnSelectAll by rememberUpdatedState(onSelectAll)

    val activeResizeGuideState = remember { mutableStateOf<ActiveHeaderResizeGuide?>(null) }

    val labelPaint = remember(labelTextSizePx) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            textAlign = AndroidPaint.Align.CENTER
            textSize = labelTextSizePx
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(viewportController, colHeaderHeightPx, rowHeaderWidthPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val x = down.position.x
                    val y = down.position.y

                    val inCorner = x <= rowHeaderWidthPx && y <= colHeaderHeightPx
                    val inColHeader = y <= colHeaderHeightPx && x > rowHeaderWidthPx
                    val inRowHeader = x <= rowHeaderWidthPx && y > colHeaderHeightPx
                    if (!inCorner && !inColHeader && !inRowHeader) {
                        return@awaitEachGesture
                    }

                    down.consume()

                    if (inCorner) {
                        latestOnSelectAll()
                        return@awaitEachGesture
                    }

                    val axis = if (inColHeader) CalcHeaderAxis.COLUMN else CalcHeaderAxis.ROW
                    val pointerCoord = if (axis == CalcHeaderAxis.COLUMN) x else y
                    val visibleHeaders = computeVisibleCalcHeaders(axis, latestCalcState, viewportController)
                    val dividerTarget = if (!latestIsReadOnly) {
                        hitTestCalcHeaderDivider(
                            pointerPx = pointerCoord,
                            axis = axis,
                            visibleHeaders = visibleHeaders,
                            viewportController = viewportController,
                            hitSlopPx = dividerHitSlopPx,
                        )
                    } else {
                        null
                    }

                    fun selectHeaderUnderPointer() {
                        val cellTarget = hitTestCalcHeaderCell(
                            pointerPx = pointerCoord,
                            axis = axis,
                            visibleHeaders = visibleHeaders,
                            viewportController = viewportController,
                        )
                        if (cellTarget != null) {
                            latestOnHeaderTap(axis, cellTarget.index)
                        }
                    }

                    if (dividerTarget != null) {
                        // A divider only resizes once the finger really moved; a tap on it selects the
                        // header underneath, and a cancelled gesture changes nothing.
                        var lastCoord = pointerCoord
                        var resizing = false
                        val completed = try {
                            drag(down.id) { change ->
                                change.consume()
                                val coord = if (axis == CalcHeaderAxis.COLUMN) change.position.x else change.position.y
                                if (!resizing && kotlin.math.abs(coord - pointerCoord) > viewConfiguration.touchSlop) {
                                    resizing = true
                                }
                                if (resizing) {
                                    lastCoord = coord
                                    activeResizeGuideState.value = ActiveHeaderResizeGuide(axis, dividerTarget, lastCoord)
                                }
                            }
                        } finally {
                            activeResizeGuideState.value = null
                        }
                        when {
                            !completed -> Unit
                            resizing -> {
                                val (tx, ty) = viewportController.screenPointToDocumentTwips(
                                    if (axis == CalcHeaderAxis.COLUMN) lastCoord else 0f,
                                    if (axis == CalcHeaderAxis.ROW) lastCoord else 0f,
                                )
                                val resizedTwips = computeResizedHeaderTwips(
                                    axis = axis,
                                    entry = dividerTarget,
                                    draggedEndTwip = if (axis == CalcHeaderAxis.COLUMN) tx else ty,
                                )
                                latestOnResize(axis, dividerTarget.index, resizedTwips)
                            }
                            else -> selectHeaderUnderPointer()
                        }
                    } else {
                        selectHeaderUnderPointer()
                    }
                }
            },
    ) {
        // Subscribe strictly in draw phase for 60/120fps pan/zoom without recomposition.
        viewportRevisionProvider()

        val activeCol = selectionOverlay.cellCursor?.column
        val activeRow = selectionOverlay.cellCursor?.row
        val selectionArea = selectionOverlay.cellSelectionArea

        // 1. Freeze Panes grid lines (drawn underneath headers, over sheet tiles)
        if (calcState.isFrozenPanes) {
            if (calcState.frozenColumnCount > 0) {
                val freezeXTwip = computeCalcHeaderStartTwip(
                    index = calcState.frozenColumnCount,
                    defaultSizeTwips = CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS,
                    customSizesTwips = calcState.columnWidthsTwips,
                )
                val freezeXPx = viewportController.documentTwipRectToScreenRect(
                    TwipRect(Twip(freezeXTwip), Twip.ZERO, Twip(10L), Twip(10L)),
                ).left
                if (freezeXPx > rowHeaderWidthPx && freezeXPx < size.width) {
                    drawLine(
                        color = freezeLineColor,
                        start = Offset(freezeXPx, colHeaderHeightPx),
                        end = Offset(freezeXPx, size.height),
                        strokeWidth = 2.5.dp.toPx(),
                    )
                }
            }
            if (calcState.frozenRowCount > 0) {
                val freezeYTwip = computeCalcHeaderStartTwip(
                    index = calcState.frozenRowCount,
                    defaultSizeTwips = CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS,
                    customSizesTwips = calcState.rowHeightsTwips,
                )
                val freezeYPx = viewportController.documentTwipRectToScreenRect(
                    TwipRect(Twip.ZERO, Twip(freezeYTwip), Twip(10L), Twip(10L)),
                ).top
                if (freezeYPx > colHeaderHeightPx && freezeYPx < size.height) {
                    drawLine(
                        color = freezeLineColor,
                        start = Offset(rowHeaderWidthPx, freezeYPx),
                        end = Offset(size.width, freezeYPx),
                        strokeWidth = 2.5.dp.toPx(),
                    )
                }
            }
        }

        // 2. Column header strip (A, B, C...)
        drawRect(
            color = headerBgColor,
            topLeft = Offset(rowHeaderWidthPx, 0f),
            size = Size((size.width - rowHeaderWidthPx).coerceAtLeast(0f), colHeaderHeightPx),
        )
        val visibleCols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, viewportController)
        for (col in visibleCols) {
            val leftPx = headerStartScreenPx(CalcHeaderAxis.COLUMN, col, viewportController)
            val rightPx = headerEndScreenPx(CalcHeaderAxis.COLUMN, col, viewportController)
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
                    color = activeHeaderBgColor,
                    topLeft = Offset(clippedLeft, 0f),
                    size = Size((clippedRight - clippedLeft).coerceAtLeast(0f), colHeaderHeightPx),
                )
            }
            drawLine(
                color = borderColor,
                start = Offset(rightPx, 0f),
                end = Offset(rightPx, colHeaderHeightPx),
                strokeWidth = 1.dp.toPx(),
            )
            if (clippedRight - clippedLeft >= 16f) {
                drawCenteredHeaderLabel(
                    paint = labelPaint,
                    text = col.label,
                    centerX = (clippedLeft + clippedRight) * 0.5f,
                    centerY = colHeaderHeightPx * 0.5f,
                    colorArgb = (if (isHighlighted) activeHeaderTextColor else headerTextColor).toArgb(),
                )
            }
        }
        drawLine(
            color = borderColor,
            start = Offset(rowHeaderWidthPx, colHeaderHeightPx),
            end = Offset(size.width, colHeaderHeightPx),
            strokeWidth = 1.dp.toPx(),
        )

        // 3. Row header strip (1, 2, 3...)
        drawRect(
            color = headerBgColor,
            topLeft = Offset(0f, colHeaderHeightPx),
            size = Size(rowHeaderWidthPx, (size.height - colHeaderHeightPx).coerceAtLeast(0f)),
        )
        val visibleRows = computeVisibleCalcHeaders(CalcHeaderAxis.ROW, calcState, viewportController)
        for (row in visibleRows) {
            val topPx = headerStartScreenPx(CalcHeaderAxis.ROW, row, viewportController)
            val bottomPx = headerEndScreenPx(CalcHeaderAxis.ROW, row, viewportController)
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
                    color = activeHeaderBgColor,
                    topLeft = Offset(0f, clippedTop),
                    size = Size(rowHeaderWidthPx, (clippedBottom - clippedTop).coerceAtLeast(0f)),
                )
            }
            drawLine(
                color = borderColor,
                start = Offset(0f, bottomPx),
                end = Offset(rowHeaderWidthPx, bottomPx),
                strokeWidth = 1.dp.toPx(),
            )
            if (clippedBottom - clippedTop >= 12f) {
                drawCenteredHeaderLabel(
                    paint = labelPaint,
                    text = row.label,
                    centerX = rowHeaderWidthPx * 0.5f,
                    centerY = (clippedTop + clippedBottom) * 0.5f,
                    colorArgb = (if (isHighlighted) activeHeaderTextColor else headerTextColor).toArgb(),
                )
            }
        }
        drawLine(
            color = borderColor,
            start = Offset(rowHeaderWidthPx, colHeaderHeightPx),
            end = Offset(rowHeaderWidthPx, size.height),
            strokeWidth = 1.dp.toPx(),
        )

        // 4. Top-left Select-All corner cell
        drawRect(
            color = headerBgColor,
            topLeft = Offset.Zero,
            size = Size(rowHeaderWidthPx, colHeaderHeightPx),
        )
        drawLine(
            color = borderColor,
            start = Offset(rowHeaderWidthPx, 0f),
            end = Offset(rowHeaderWidthPx, colHeaderHeightPx),
            strokeWidth = 1.dp.toPx(),
        )
        drawLine(
            color = borderColor,
            start = Offset(0f, colHeaderHeightPx),
            end = Offset(rowHeaderWidthPx, colHeaderHeightPx),
            strokeWidth = 1.dp.toPx(),
        )

        // 5. Live touch-resize dashed guide line
        activeResizeGuideState.value?.let { guide ->
            val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
            if (guide.axis == CalcHeaderAxis.COLUMN) {
                drawLine(
                    color = resizeGuideColor,
                    start = Offset(guide.guideScreenPx, 0f),
                    end = Offset(guide.guideScreenPx, size.height),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = dash,
                )
            } else {
                drawLine(
                    color = resizeGuideColor,
                    start = Offset(0f, guide.guideScreenPx),
                    end = Offset(size.width, guide.guideScreenPx),
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = dash,
                )
            }
        }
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

private const val MAX_CALC_INDEX = 1_048_575

@Preview(showBackground = true, widthDp = 360, heightDp = 240)
@Composable
private fun CalcHeadersOverlayPreview() {
    val controller = remember {
        ViewportController(dpi = 96f).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(20_000L), Twip(20_000L)), partIndex = 0)
            updateViewportSize(widthPx = 900, heightPx = 600, fitWidthIfUnset = false)
        }
    }
    LibreTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            CalcHeadersOverlay(
                calcState = CalcSpreadsheetState(
                    activeAddressLabel = "B3",
                    isFrozenPanes = true,
                    frozenColumnCount = 1,
                    frozenRowCount = 1,
                ),
                selectionOverlay = SelectionOverlayState(
                    cellCursor = CellCursorState(
                        bounds = TwipRect(Twip(1280), Twip(512), Twip(1280), Twip(256)),
                        column = 1,
                        row = 2,
                        addressLabel = "B3",
                        formulaText = "=SUM(B1:B2)",
                    ),
                ),
                viewportController = controller,
                viewportRevisionProvider = { 0L },
                isReadOnly = false,
                onHeaderResize = { _, _, _ -> },
                onHeaderTap = { _, _ -> },
                onSelectAll = {},
            )
        }
    }
}
