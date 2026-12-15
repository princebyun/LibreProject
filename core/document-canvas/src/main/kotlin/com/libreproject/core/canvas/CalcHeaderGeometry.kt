package com.libreproject.core.canvas

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcHeaderEntry
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.Twip
import kotlin.math.abs

/** Largest share of the narrower header beside a divider that the divider's grab zone may cover. */
const val CALC_DIVIDER_SLOP_FRACTION = 0.25f

/** Height of the column header strip (`A, B, C...`) along the top of the sheet. */
const val CALC_COLUMN_HEADER_HEIGHT_DP = 26f

/** Width of the row header strip (`1, 2, 3...`) along the left of the sheet. */
const val CALC_ROW_HEADER_WIDTH_DP = 44f

internal const val MAX_CALC_INDEX = 1_048_575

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
 * Sorted prefix-sum index over customized Calc column widths or row heights.
 * Enables `O(log K)` start-twip lookups and `O(log K)` first-visible-index binary search
 * instead of `O(rows)` linear scans on every draw frame.
 */
internal class CalcAxisLayoutIndex(
    val defaultSizeTwips: Long,
    customSizesTwips: Map<Int, Long>,
) {
    private val customIndices: IntArray
    private val customSizes: LongArray
    private val prefixDeltas: LongArray

    init {
        val sorted = customSizesTwips.entries
            .filter { it.key in 0..MAX_CALC_INDEX }
            .sortedBy { it.key }
        val n = sorted.size
        customIndices = IntArray(n)
        customSizes = LongArray(n)
        prefixDeltas = LongArray(n + 1)
        var acc = 0L
        for (i in 0 until n) {
            val idx = sorted[i].key
            val size = sorted[i].value.coerceAtLeast(0L)
            customIndices[i] = idx
            customSizes[i] = size
            acc += (size - defaultSizeTwips)
            prefixDeltas[i + 1] = acc
        }
    }

    fun sizeOf(index: Int): Long {
        if (customIndices.isEmpty()) return defaultSizeTwips
        val pos = customIndices.binarySearch(index)
        return if (pos >= 0) customSizes[pos] else defaultSizeTwips
    }

    /** Cumulative start twip coordinate of [index] in `O(log K)` (`O(1)` when no custom sizes). */
    fun startTwipOf(index: Int): Long {
        if (index <= 0) return 0L
        val base = index.toLong() * defaultSizeTwips
        if (customIndices.isEmpty()) return base.coerceAtLeast(0L)
        val rawPos = customIndices.binarySearch(index)
        val countBefore = if (rawPos >= 0) rawPos else -rawPos - 1
        return (base + prefixDeltas[countBefore]).coerceAtLeast(0L)
    }

    /**
     * Binary-searches the smallest header index in `0..MAX_CALC_INDEX` whose trailing edge
     * (`startTwipOf(idx) + sizeOf(idx)`) is strictly greater than [visibleStartTwips].
     * Runs in `O(log MAX_CALC_INDEX * log K)` (<= 20 steps), completely independent of row count.
     */
    fun firstVisibleIndex(visibleStartTwips: Long): Int {
        if (visibleStartTwips <= 0L) {
            var idx = 0
            while (idx < MAX_CALC_INDEX && sizeOf(idx) == 0L) idx++
            return idx
        }
        if (customIndices.isEmpty()) {
            return (visibleStartTwips / defaultSizeTwips).toInt().coerceIn(0, MAX_CALC_INDEX)
        }
        var low = 0
        var high = MAX_CALC_INDEX
        while (low < high) {
            val mid = (low + high) ushr 1
            val end = startTwipOf(mid) + sizeOf(mid)
            if (end > visibleStartTwips) {
                high = mid
            } else {
                low = mid + 1
            }
        }
        return low
    }
}

/**
 * Computes the cumulative start twip coordinate of header [index] in O(log K) via prefix sums.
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
    val defaultSize = when (axis) {
        CalcHeaderAxis.COLUMN -> CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS
        CalcHeaderAxis.ROW -> CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS
    }
    val customSizes = when (axis) {
        CalcHeaderAxis.COLUMN -> calcState.columnWidthsTwips
        CalcHeaderAxis.ROW -> calcState.rowHeightsTwips
    }
    return computeVisibleCalcHeaders(
        axis = axis,
        layoutIndex = CalcAxisLayoutIndex(defaultSize, customSizes),
        viewportController = viewportController,
        maxVisibleCount = maxVisibleCount,
    )
}

internal fun computeVisibleCalcHeaders(
    axis: CalcHeaderAxis,
    layoutIndex: CalcAxisLayoutIndex,
    viewportController: ViewportController,
    maxVisibleCount: Int = 160,
): List<CalcHeaderEntry> {
    val visibleRect = viewportController.visibleDocumentTwipRect()
    val defaultSize = layoutIndex.defaultSizeTwips
    val visibleStart = when (axis) {
        CalcHeaderAxis.COLUMN -> visibleRect.x.value.coerceAtLeast(0L)
        CalcHeaderAxis.ROW -> visibleRect.y.value.coerceAtLeast(0L)
    }
    val visibleEnd = when (axis) {
        CalcHeaderAxis.COLUMN -> visibleRect.right.value.coerceAtLeast(visibleStart + defaultSize)
        CalcHeaderAxis.ROW -> visibleRect.bottom.value.coerceAtLeast(visibleStart + defaultSize)
    }

    var idx = layoutIndex.firstVisibleIndex(visibleStart)
    var cursor = layoutIndex.startTwipOf(idx)

    val result = ArrayList<CalcHeaderEntry>(32)
    while (cursor <= visibleEnd && idx <= MAX_CALC_INDEX && result.size < maxVisibleCount) {
        val size = layoutIndex.sizeOf(idx)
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
        TwipConverter.twipToPx(twip, snapshot.dpi, snapshot.zoomMilli) - snapshot.scrollXPx + snapshot.contentInsetLeftPx
    CalcHeaderAxis.ROW ->
        TwipConverter.twipToPx(twip, snapshot.dpi, snapshot.zoomMilli) - snapshot.scrollYPx + snapshot.contentInsetTopPx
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
