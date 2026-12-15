package com.libreproject.core.canvas

import android.graphics.Paint as AndroidPaint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.abs

/**
 * Draw-phase zero-recomposition Calc column (`A, B, C...`) & row (`1, 2, 3...`) header ruler
 * with touch-drag resize guides, header tap-to-select (swipe-guarded), Select-All corner,
 * and Freeze Panes dividers.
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
    val palette = CalcHeaderPalette(
        headerBgColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        activeHeaderBgColor = MaterialTheme.colorScheme.primaryContainer,
        borderColor = MaterialTheme.colorScheme.outlineVariant,
        freezeLineColor = MaterialTheme.colorScheme.primary,
        resizeGuideColor = MaterialTheme.colorScheme.tertiary,
        headerTextColorArgb = MaterialTheme.colorScheme.onSurfaceVariant.toArgb(),
        activeHeaderTextColorArgb = MaterialTheme.colorScheme.onPrimaryContainer.toArgb(),
    )

    val density = LocalDensity.current
    val colHeaderHeightPx = with(density) { CALC_COLUMN_HEADER_HEIGHT_DP.dp.toPx() }
    val rowHeaderWidthPx = with(density) { CALC_ROW_HEADER_WIDTH_DP.dp.toPx() }
    val dividerHitSlopPx = with(density) { 12.dp.toPx() }
    val labelTextSizePx = with(density) { 11.dp.toPx() }

    val colLayoutIndex = remember(calcState.columnWidthsTwips) {
        CalcAxisLayoutIndex(CalcSpreadsheetState.DEFAULT_COLUMN_WIDTH_TWIPS, calcState.columnWidthsTwips)
    }
    val rowLayoutIndex = remember(calcState.rowHeightsTwips) {
        CalcAxisLayoutIndex(CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS, calcState.rowHeightsTwips)
    }

    val latestColLayoutIndex by rememberUpdatedState(colLayoutIndex)
    val latestRowLayoutIndex by rememberUpdatedState(rowLayoutIndex)
    val latestIsReadOnly by rememberUpdatedState(isReadOnly)
    val latestOnResize by rememberUpdatedState(onHeaderResize)
    val latestOnHeaderTap by rememberUpdatedState(onHeaderTap)
    val latestOnSelectAll by rememberUpdatedState(onSelectAll)

    val activeResizeGuideState = remember { mutableStateOf<ActiveHeaderResizeGuide?>(null) }
    val resizeDashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f) }

    val labelPaint = remember(labelTextSizePx) {
        AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
            textAlign = AndroidPaint.Align.CENTER
            textSize = labelTextSizePx
        }
    }

    // Both strips sit at the overlay's origin, so their pointer coordinates are overlay coordinates
    // and one handler serves both. Every branch waits for clean finger-up before selecting so
    // swiping across a header scrolls smoothly instead of selecting a row/column on touch-down.
    val headerGestures: suspend PointerInputScope.() -> Unit = {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val downPos = down.position
            val region = hitTestCalcHeaderRegion(downPos.x, downPos.y, rowHeaderWidthPx, colHeaderHeightPx)
                ?: return@awaitEachGesture

            down.consume()
            val touchSlop = viewConfiguration.touchSlop

            if (region == CalcHeaderTouchRegion.SELECT_ALL_CORNER) {
                var movedBeyondSlop = false
                val completed = drag(down.id) { change ->
                    change.consume()
                    if ((change.position - downPos).getDistance() > touchSlop) {
                        movedBeyondSlop = true
                    }
                }
                if (decideCalcHeaderGestureOutcome(completed, isResizing = false, movedBeyondTapSlop = movedBeyondSlop) ==
                    CalcHeaderGestureOutcome.SELECT_HEADER
                ) {
                    latestOnSelectAll()
                }
                return@awaitEachGesture
            }

            val axis = if (region == CalcHeaderTouchRegion.COLUMN_HEADER) CalcHeaderAxis.COLUMN else CalcHeaderAxis.ROW
            val layoutIndex = if (axis == CalcHeaderAxis.COLUMN) latestColLayoutIndex else latestRowLayoutIndex
            val pointerCoord = if (axis == CalcHeaderAxis.COLUMN) downPos.x else downPos.y
            val visibleHeaders = computeVisibleCalcHeaders(axis, layoutIndex, viewportController)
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
                var lastCoord = pointerCoord
                var resizing = false
                var movedBeyondTapSlop = false
                val completed = try {
                    drag(down.id) { change ->
                        change.consume()
                        val coord = if (axis == CalcHeaderAxis.COLUMN) change.position.x else change.position.y
                        val axisDelta = abs(coord - pointerCoord)
                        val totalDist = (change.position - downPos).getDistance()
                        if (totalDist > touchSlop) {
                            movedBeyondTapSlop = true
                        }
                        if (!resizing && axisDelta > touchSlop && axisDelta >= totalDist * 0.5f) {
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
                when (decideCalcHeaderGestureOutcome(completed, resizing, movedBeyondTapSlop)) {
                    CalcHeaderGestureOutcome.RESIZE_HEADER -> {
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
                    CalcHeaderGestureOutcome.SELECT_HEADER -> selectHeaderUnderPointer()
                    CalcHeaderGestureOutcome.IGNORE -> Unit
                }
            } else {
                var swiped = false
                var lastPos = downPos
                val completed = drag(down.id) { change ->
                    change.consume()
                    val delta = change.position - lastPos
                    lastPos = change.position
                    if (!swiped && (change.position - downPos).getDistance() > touchSlop) {
                        swiped = true
                    }
                    if (swiped) {
                        val dx = if (axis == CalcHeaderAxis.COLUMN) delta.x else 0f
                        val dy = if (axis == CalcHeaderAxis.ROW) delta.y else 0f
                        if (dx != 0f || dy != 0f) viewportController.panBy(dx, dy)
                    }
                }
                if (decideCalcHeaderGestureOutcome(completed, isResizing = false, movedBeyondTapSlop = swiped) ==
                    CalcHeaderGestureOutcome.SELECT_HEADER
                ) {
                    selectHeaderUnderPointer()
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().clipToBounds()) {
        Canvas(modifier = Modifier.fillMaxSize().clipToBounds()) {
            // Subscribe strictly in draw phase for 60/120fps pan/zoom without recomposition.
            viewportRevisionProvider()
            drawCalcHeaders(
                calcState = calcState,
                selectionOverlay = selectionOverlay,
                viewportController = viewportController,
                colLayoutIndex = colLayoutIndex,
                rowLayoutIndex = rowLayoutIndex,
                colHeaderHeightPx = colHeaderHeightPx,
                rowHeaderWidthPx = rowHeaderWidthPx,
                palette = palette,
                labelPaint = labelPaint,
                resizeDashEffect = resizeDashEffect,
                activeResizeGuide = activeResizeGuideState.value,
            )
        }
        // Pinned to absolute top-left like the Canvas drawing above (never RTL-mirrored).
        Box(
            modifier = Modifier
                .align(AbsoluteAlignment.TopLeft)
                .fillMaxWidth()
                .height(CALC_COLUMN_HEADER_HEIGHT_DP.dp)
                .pointerInput(viewportController, colHeaderHeightPx, rowHeaderWidthPx, block = headerGestures),
        )
        Box(
            modifier = Modifier
                .align(AbsoluteAlignment.TopLeft)
                .fillMaxHeight()
                .width(CALC_ROW_HEADER_WIDTH_DP.dp)
                .pointerInput(viewportController, colHeaderHeightPx, rowHeaderWidthPx, block = headerGestures),
        )
    }
}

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
