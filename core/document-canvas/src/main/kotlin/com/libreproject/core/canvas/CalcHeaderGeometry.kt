package com.libreproject.core.canvas

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcHeaderEntry
import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.abs
import kotlin.math.roundToLong

/** Largest share of the narrower header beside a divider that the divider's grab zone may cover. */
const val CALC_DIVIDER_SLOP_FRACTION = 0.25f

/** Height of the column header strip (`A, B, C...`) along the top of the sheet. */
const val CALC_COLUMN_HEADER_HEIGHT_DP = 26f

/** Width of the row header strip (`1, 2, 3...`) along the left of the sheet. */
const val CALC_ROW_HEADER_WIDTH_DP = 44f

/** The part of the header frame a touch starts in. */
enum class CalcHeaderTouchRegion { SELECT_ALL_CORNER, COLUMN_HEADER, ROW_HEADER }

/** Outcome of a completed pointer sequence on a Calc header strip. */
internal enum class CalcHeaderGestureOutcome { SELECT_HEADER, RESIZE_HEADER, IGNORE }

/** Input geometry for one visible Calc column or row header label along its strip axis. */
internal data class CalcHeaderLabelCandidate(
    val entryIndex: Int,
    val text: String,
    val startPx: Float,
    val endPx: Float,
    val isHighlighted: Boolean,
    val isActive: Boolean,
)

/** Non-overlapping label placement selected for drawing on a Calc header strip. */
internal data class CalcHeaderLabelPlacement(
    val entryIndex: Int,
    val text: String,
    val centerPx: Float,
    val textSizePx: Float,
    val isHighlighted: Boolean,
)

/**
 * Selects non-overlapping Calc header labels along one axis (row or column).
 *
 * When zoom or manual resizing shrinks cells below the default label footprint, font size scales
 * down to [minTextSizePx]; if cells are still too dense to show every label without collision,
 * intermediate labels are skipped while giving priority to any active cell header.
 */
internal fun planCalcHeaderLabels(
    candidates: List<CalcHeaderLabelCandidate>,
    stripStartPx: Float,
    stripEndPx: Float,
    baseTextSizePx: Float,
    minTextSizePx: Float,
    minGapPx: Float,
    maxCrossSpanPx: Float? = null,
    measurePrimarySpanPx: (text: String, textSizePx: Float) -> Float,
    measureCrossSpanPx: ((text: String, textSizePx: Float) -> Float)? = null,
): List<CalcHeaderLabelPlacement> {
    if (candidates.isEmpty() || stripEndPx <= stripStartPx || baseTextSizePx <= 0f) return emptyList()
    val effectiveMinTextSize = minTextSizePx.coerceIn(1f, baseTextSizePx)
    val safeGapPx = minGapPx.coerceAtLeast(0f)

    data class PlacedLabel(
        val placement: CalcHeaderLabelPlacement,
        val topPx: Float,
        val bottomPx: Float,
        val isActive: Boolean,
    )

    val placed = ArrayList<PlacedLabel>(candidates.size)
    for (candidate in candidates) {
        val fullSpanPx = candidate.endPx - candidate.startPx
        if (fullSpanPx <= 0f) continue
        val clippedStart = candidate.startPx.coerceAtLeast(stripStartPx)
        val clippedEnd = candidate.endPx.coerceAtMost(stripEndPx)
        if (clippedEnd <= clippedStart) continue

        var textSize = baseTextSizePx
        val basePrimary = measurePrimarySpanPx(candidate.text, baseTextSizePx).coerceAtLeast(1f)
        // Subtract a 0.5px tolerance so float rounding at exact boundary zooms does not cause jittery skips.
        val availablePrimary = (fullSpanPx - safeGapPx - 0.5f).coerceAtLeast(0f)
        if (basePrimary > availablePrimary) {
            textSize = (baseTextSizePx * (availablePrimary / basePrimary))
                .coerceIn(effectiveMinTextSize, baseTextSizePx)
        }
        if (maxCrossSpanPx != null && measureCrossSpanPx != null && maxCrossSpanPx > 0f) {
            val crossSpan = measureCrossSpanPx(candidate.text, textSize)
            if (crossSpan > maxCrossSpanPx) {
                textSize = (textSize * (maxCrossSpanPx / crossSpan))
                    .coerceIn(effectiveMinTextSize, textSize)
            }
        }

        val primarySpan = measurePrimarySpanPx(candidate.text, textSize).coerceAtLeast(1f)
        val halfSpan = primarySpan * 0.5f
        val isPartiallyClipped = clippedStart > candidate.startPx || clippedEnd < candidate.endPx
        val centerPx = if (isPartiallyClipped && fullSpanPx > primarySpan + safeGapPx) {
            if (clippedEnd - clippedStart < primarySpan) continue
            (clippedStart + clippedEnd) * 0.5f
        } else {
            val rawCenter = (candidate.startPx + candidate.endPx) * 0.5f
            val minEdgeInset = minOf(halfSpan, fullSpanPx * 0.5f)
            if (rawCenter - minEdgeInset < stripStartPx - 0.5f ||
                rawCenter + minEdgeInset > stripEndPx + 0.5f
            ) {
                continue
            }
            rawCenter
        }

        val labelTop = centerPx - halfSpan
        val labelBottom = centerPx + halfSpan

        if (placed.isNotEmpty() && labelTop < placed.last().bottomPx + safeGapPx) {
            if (!candidate.isActive) continue
            while (placed.isNotEmpty() &&
                !placed.last().isActive &&
                labelTop < placed.last().bottomPx + safeGapPx
            ) {
                placed.removeAt(placed.lastIndex)
            }
            if (placed.isNotEmpty() && labelTop < placed.last().bottomPx + safeGapPx) continue
        }

        placed += PlacedLabel(
            placement = CalcHeaderLabelPlacement(
                entryIndex = candidate.entryIndex,
                text = candidate.text,
                centerPx = centerPx,
                textSizePx = textSize,
                isHighlighted = candidate.isHighlighted,
            ),
            topPx = labelTop,
            bottomPx = labelBottom,
            isActive = candidate.isActive,
        )
    }

    return placed.map { it.placement }
}

/**
 * Start and size of every column (or row) of a sheet, from the engine's list of equal-size [spans]:
 * lookups are binary searches over the spans, however many rows the sheet has.
 *
 * The engine places cells on whole pixels: each size is cut down to pixels at [pixelsPerTwip] before
 * it is added up, so plain sums of twips drift away from the painted grid. `1.0` keeps the twips.
 */
internal class CalcAxisLayoutIndex(
    axis: CalcHeaderAxis,
    private val spans: List<CalcSizeSpan>,
    private val pixelsPerTwip: Double = 1.0,
) {
    private val lastIndices = IntArray(spans.size) { spans[it].lastIndex }
    private val sizesPx = LongArray(spans.size) { position ->
        val twips = spans[position].sizeTwips
        val px = (twips * pixelsPerTwip).toLong()
        // A shown column never vanishes, however far the sheet is zoomed out; rows may.
        if (axis == CalcHeaderAxis.COLUMN && twips > 0L) px.coerceAtLeast(1L) else px
    }
    private val startsPx = LongArray(spans.size + 1)

    val lastIndex: Int = lastIndices.lastOrNull() ?: -1

    init {
        for (position in spans.indices) {
            val count = lastIndices[position] - firstIndexOf(position) + 1L
            startsPx[position + 1] = startsPx[position] + count * sizesPx[position]
        }
    }

    private fun firstIndexOf(position: Int): Int = if (position == 0) 0 else lastIndices[position - 1] + 1

    private fun spanOf(index: Int): Int {
        val found = lastIndices.binarySearch(index)
        return if (found >= 0) found else -found - 1
    }

    fun startTwipOf(index: Int): Long {
        val position = spanOf(index.coerceAtLeast(0))
        val px = if (position == lastIndices.size) {
            startsPx[position]
        } else {
            startsPx[position] + (index.coerceAtLeast(0) - firstIndexOf(position)) * sizesPx[position]
        }
        return (px / pixelsPerTwip).roundToLong()
    }

    /** The first shown index from [index] on, past hidden ones; beyond [lastIndex] when none is left. */
    fun nextShownIndex(index: Int): Int {
        var position = spanOf(index)
        if (position < sizesPx.size && sizesPx[position] > 0L) return index
        while (position < sizesPx.size && sizesPx[position] == 0L) position++
        return if (position < sizesPx.size) firstIndexOf(position) else lastIndex + 1
    }

    /**
     * What was hidden by hand right before [index], `null` when nothing was. Goes by the reported
     * sizes: far zoomed out, rows that are not hidden take no pixel either.
     */
    fun hiddenBefore(index: Int): IntRange? {
        if (index <= 0) return null
        var position = spanOf(index - 1)
        var range: IntRange? = null
        while (position in spans.indices && spans[position].sizeTwips == 0L) {
            if (!spans[position].isFiltered) {
                range = firstIndexOf(position)..(range?.last ?: minOf(spans[position].lastIndex, index - 1))
            }
            position--
        }
        return range
    }

    /** The first shown index that ends after [visibleStartTwips]; the last index when all end before. */
    fun firstVisibleIndex(visibleStartTwips: Long): Int {
        var low = 0
        var high = lastIndex.coerceAtLeast(0)
        while (low < high) {
            val mid = (low + high) ushr 1
            if (startTwipOf(mid + 1) > visibleStartTwips.coerceAtLeast(0L)) high = mid else low = mid + 1
        }
        return low
    }
}

/** Where the columns and rows of one sheet lie at the current zoom. Main thread only. */
internal class CalcSheetLayout(private val geometry: CalcSheetGeometry?) {
    /** [pixelsPerTwip] is the scale the engine lays cells out with. */
    class Scaled(val columns: CalcAxisLayoutIndex, val rows: CalcAxisLayoutIndex, val pixelsPerTwip: Double) {
        fun of(axis: CalcHeaderAxis): CalcAxisLayoutIndex = if (axis == CalcHeaderAxis.COLUMN) columns else rows
    }

    private var scaled: Scaled? = null

    fun at(viewportController: ViewportController): Scaled {
        val pixelsPerTwip = enginePixelsPerTwip(viewportController)
        scaled?.takeIf { it.pixelsPerTwip == pixelsPerTwip }?.let { return it }
        // Without reported sizes the default grid is an estimate anyway: no point in rounding it.
        val scale = if (geometry == null) 1.0 else pixelsPerTwip
        return Scaled(
            columns = CalcAxisLayoutIndex(CalcHeaderAxis.COLUMN, geometry?.columns ?: DEFAULT_COLUMNS, scale),
            rows = CalcAxisLayoutIndex(CalcHeaderAxis.ROW, geometry?.rows ?: DEFAULT_ROWS, scale),
            pixelsPerTwip = pixelsPerTwip,
        ).also { scaled = it }
    }

    /** The cell at a point of the document, `null` outside the sheet. */
    fun cellAt(xTwip: Twip, yTwip: Twip, viewportController: ViewportController): CalcCell? {
        if (xTwip.value < 0L || yTwip.value < 0L) return null
        val layout = at(viewportController)
        return CalcCell(layout.columns.firstVisibleIndex(xTwip.value), layout.rows.firstVisibleIndex(yTwip.value))
    }

    fun cellRect(cell: CalcCell, viewportController: ViewportController): TwipRect {
        val layout = at(viewportController)
        val x = layout.columns.startTwipOf(cell.column)
        val y = layout.rows.startTwipOf(cell.row)
        return TwipRect(
            x = Twip(x),
            y = Twip(y),
            width = Twip(layout.columns.startTwipOf(cell.column + 1) - x),
            height = Twip(layout.rows.startTwipOf(cell.row + 1) - y),
        )
    }

    /** Tells [viewportController] which part of the sheet [calcState] keeps in place. */
    fun applyFrozenPanes(calcState: CalcSpreadsheetState, viewportController: ViewportController) {
        val layout = at(viewportController)
        viewportController.setFrozenArea(
            width = Twip(layout.columns.startTwipOf(calcState.frozenColumnCount)),
            height = Twip(layout.rows.startTwipOf(calcState.frozenRowCount)),
        )
    }

    private companion object {
        val DEFAULT_COLUMNS = listOf(
            CalcSizeSpan(CalcSpreadsheetState.LAST_COLUMN_INDEX, CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS),
        )
        val DEFAULT_ROWS = listOf(
            CalcSizeSpan(CalcSpreadsheetState.LAST_ROW_INDEX, CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS),
        )
    }
}

/** The scale the engine lays cells out with: what [TileRenderScheduler] last sent as the client zoom. */
private fun enginePixelsPerTwip(viewportController: ViewportController): Double {
    val snapshot = viewportController.currentSnapshot()
    return viewportController.tileSizePx.toDouble() / clientZoomTileTwips(viewportController.tileSizePx, snapshot)
}

/**
 * Computes strictly the visible column or row headers intersecting [viewportController]'s
 * current visible document rectangle.
 */
internal fun computeVisibleCalcHeaders(
    axis: CalcHeaderAxis,
    calcState: CalcSpreadsheetState,
    viewportController: ViewportController,
): List<CalcHeaderEntry> = computeVisibleCalcHeaders(
    axis = axis,
    layoutIndex = CalcSheetLayout(calcState.sheetGeometry).at(viewportController).of(axis),
    viewportController = viewportController,
)

/** The shown headers in the frozen area, if any, followed by those in the scrolled one. */
internal fun computeVisibleCalcHeaders(
    axis: CalcHeaderAxis,
    layoutIndex: CalcAxisLayoutIndex,
    viewportController: ViewportController,
    maxVisibleCount: Int = 2048,
): List<CalcHeaderEntry> {
    val snapshot = viewportController.currentSnapshot()
    val visibleRect = viewportController.visibleDocumentTwipRect()
    val isColumn = axis == CalcHeaderAxis.COLUMN
    val visibleStart = (if (isColumn) visibleRect.x else visibleRect.y).value.coerceAtLeast(0L)
    val visibleEnd = (if (isColumn) visibleRect.right else visibleRect.bottom).value
    val frozenPx = if (isColumn) snapshot.frozenWidthPx else snapshot.frozenHeightPx
    val frozenEnd = when {
        frozenPx <= 0f -> 0L
        isColumn -> snapshot.frozenWidthTwips.value
        else -> snapshot.frozenHeightTwips.value
    }

    val result = ArrayList<CalcHeaderEntry>(32)
    fun addHeaders(from: Int, endTwips: Long) {
        var index = layoutIndex.nextShownIndex(from)
        while (index <= layoutIndex.lastIndex && result.size < maxVisibleCount) {
            val start = layoutIndex.startTwipOf(index)
            if (start >= endTwips) return
            result += CalcHeaderEntry(
                index = index,
                label = if (isColumn) CalcSpreadsheetState.columnIndexToLabel(index) else (index + 1).toString(),
                startTwip = Twip(start),
                sizeTwip = Twip(layoutIndex.startTwipOf(index + 1) - start),
            )
            index = layoutIndex.nextShownIndex(index + 1)
        }
    }
    if (frozenEnd > 0L) addHeaders(from = 0, endTwips = frozenEnd)
    addHeaders(from = layoutIndex.firstVisibleIndex(visibleStart + frozenEnd), endTwips = visibleEnd + 1L)
    return result
}

/** Where columns or rows were hidden: at the edge [atTwip] between two shown headers. */
internal data class CalcHiddenMarker(
    val hidden: IntRange,
    val atTwip: Twip,
    /** On-screen room for touching it, in twips of the narrower header beside it. */
    val besideTwips: Twip,
)

internal fun computeCalcHiddenMarkers(
    visibleHeaders: List<CalcHeaderEntry>,
    layoutIndex: CalcAxisLayoutIndex,
): List<CalcHiddenMarker> = buildList {
    for ((position, header) in visibleHeaders.withIndex()) {
        val previous = visibleHeaders.getOrNull(position - 1)
        // Otherwise its leading edge is scrolled out of sight.
        val isEdgeVisible = if (previous == null) {
            header.startTwip == Twip.ZERO
        } else {
            layoutIndex.nextShownIndex(previous.index + 1) == header.index
        }
        if (!isEdgeVisible) continue
        val hidden = layoutIndex.hiddenBefore(header.index) ?: continue
        val beside = minOf(header.sizeTwip.value, previous?.sizeTwip?.value ?: Long.MAX_VALUE)
        add(CalcHiddenMarker(hidden, header.startTwip, Twip(beside)))
    }
    val last = visibleHeaders.lastOrNull() ?: return@buildList
    if (layoutIndex.nextShownIndex(last.index + 1) > layoutIndex.lastIndex) {
        layoutIndex.hiddenBefore(layoutIndex.lastIndex + 1)?.let { add(CalcHiddenMarker(it, last.endTwip, last.sizeTwip)) }
    }
}

/** The marker touched at [pointerPx]; easier to hit than a plain divider, but the headers beside it keep half. */
internal fun hitTestCalcHiddenMarker(
    pointerPx: Float,
    axis: CalcHeaderAxis,
    markers: List<CalcHiddenMarker>,
    viewportController: ViewportController,
    hitSlopPx: Float,
): CalcHiddenMarker? {
    val snapshot = viewportController.currentSnapshot()
    return markers
        .map { it to abs(pointerPx - twipToAxisScreenPx(axis, it.atTwip, snapshot)) }
        .filter { (marker, distance) ->
            val besidePx = TwipConverter.twipToPx(marker.besideTwips, snapshot.dpi, snapshot.zoomMilli)
            distance <= minOf(hitSlopPx, besidePx / 2)
        }
        .minByOrNull { it.second }
        ?.first
}

/**
 * Grab distance for the divider between two headers [leadingSizePx] and [trailingSizePx] wide: the
 * full [hitSlopPx] for normal headers, but never more than [CALC_DIVIDER_SLOP_FRACTION] of the
 * narrower one, so a header that is thin on screen still has a middle that selects it.
 */
fun effectiveCalcDividerSlopPx(hitSlopPx: Float, leadingSizePx: Float, trailingSizePx: Float): Float =
    minOf(hitSlopPx, minOf(leadingSizePx, trailingSizePx).coerceAtLeast(0f) * CALC_DIVIDER_SLOP_FRACTION)

internal fun twipToAxisScreenPx(
    axis: CalcHeaderAxis,
    twip: Twip,
    snapshot: ViewportSnapshot,
): Float = when (axis) {
    CalcHeaderAxis.COLUMN ->
        snapshot.toScreenX(TwipConverter.twipToPx(twip, snapshot.dpi, snapshot.zoomMilli))
    CalcHeaderAxis.ROW ->
        snapshot.toScreenY(TwipConverter.twipToPx(twip, snapshot.dpi, snapshot.zoomMilli))
}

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
    val snapshot = viewportController.currentSnapshot()
    var bestEntry: CalcHeaderEntry? = null
    var bestDistance = Float.MAX_VALUE
    for ((position, entry) in visibleHeaders.withIndex()) {
        val startPx = twipToAxisScreenPx(axis, entry.startTwip, snapshot)
        val edgePx = twipToAxisScreenPx(axis, entry.endTwip, snapshot)
        val leadingSizePx = edgePx - startPx
        val next = visibleHeaders.getOrNull(position + 1)
        val trailingSizePx = if (next != null) {
            twipToAxisScreenPx(axis, next.endTwip, snapshot) - twipToAxisScreenPx(axis, next.startTwip, snapshot)
        } else {
            leadingSizePx
        }
        val slopPx = effectiveCalcDividerSlopPx(hitSlopPx, leadingSizePx, trailingSizePx)
        val dist = abs(pointerPx - edgePx)
        if (dist <= slopPx && dist < bestDistance) {
            bestDistance = dist
            bestEntry = entry
        }
    }
    return bestEntry
}

/** Hit-tests which header cell body contains [pointerPx]. */
fun hitTestCalcHeaderCell(
    pointerPx: Float,
    axis: CalcHeaderAxis,
    visibleHeaders: List<CalcHeaderEntry>,
    viewportController: ViewportController,
): CalcHeaderEntry? {
    val snapshot = viewportController.currentSnapshot()
    for (entry in visibleHeaders) {
        val startPx = twipToAxisScreenPx(axis, entry.startTwip, snapshot)
        val endPx = twipToAxisScreenPx(axis, entry.endTwip, snapshot)
        if (pointerPx in startPx..endPx) {
            return entry
        }
    }
    return null
}

/** Clamps a resized column width or row height to Calc-safe twip bounds. */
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

/**
 * Which header strip, if any, contains the point ([xPx], [yPx]) given in overlay coordinates.
 * Anything outside the strips is the sheet body and returns null.
 */
fun hitTestCalcHeaderRegion(
    xPx: Float,
    yPx: Float,
    rowHeaderWidthPx: Float,
    colHeaderHeightPx: Float,
): CalcHeaderTouchRegion? {
    val inLeftStrip = xPx <= rowHeaderWidthPx
    val inTopStrip = yPx <= colHeaderHeightPx
    return when {
        inLeftStrip && inTopStrip -> CalcHeaderTouchRegion.SELECT_ALL_CORNER
        inTopStrip -> CalcHeaderTouchRegion.COLUMN_HEADER
        inLeftStrip -> CalcHeaderTouchRegion.ROW_HEADER
        else -> null
    }
}

/**
 * Classifies a completed header touch so swiping/dragging across a header never falsely triggers
 * row/column selection (only an uncancelled clean tap within touchSlop selects).
 */
internal fun decideCalcHeaderGestureOutcome(
    completedCleanly: Boolean,
    isResizing: Boolean,
    movedBeyondTapSlop: Boolean,
): CalcHeaderGestureOutcome = when {
    !completedCleanly -> CalcHeaderGestureOutcome.IGNORE
    isResizing -> CalcHeaderGestureOutcome.RESIZE_HEADER
    movedBeyondTapSlop -> CalcHeaderGestureOutcome.IGNORE
    else -> CalcHeaderGestureOutcome.SELECT_HEADER
}
