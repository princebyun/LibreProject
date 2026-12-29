package com.libreproject.core.canvas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Stateless Compose transparent overlay rendered directly above [DocumentTiledSurface].
 * Reads [viewportRevisionProvider] and caret blink alpha exclusively inside [Canvas] draw scope
 * so pan/zoom frames and cursor blinking trigger zero Compose recompositions.
 */
@Composable
fun SelectionOverlayCanvas(
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    viewportRevisionProvider: () -> Long,
    onHandleDrag: (SelectionHandleKind, LokEngineGateway.TouchAction, Twip, Twip) -> Unit = { _, _, _, _ -> },
    onMagnifierUpdate: (Float, Float) -> Unit = { _, _ -> },
    onMagnifierDismiss: () -> Unit = {},
    isReadOnly: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val selectionFillColor = primaryColor.copy(alpha = 0.24f)
    val searchHighlightColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
    val graphicBorderColor = MaterialTheme.colorScheme.secondary
    val graphicRotateColor = MaterialTheme.colorScheme.tertiary
    val surfaceColor = MaterialTheme.colorScheme.surface

    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val handleRadiusPx = with(density) { 10.dp.toPx() }
    val handleHitPaddingPx = with(density) { 18.dp.toPx() }
    val calcHandleHitRadiusPx = with(density) { CALC_HANDLE_HIT_RADIUS_DP.dp.toPx() }
    val calcHandleMouseRadiusPx = with(density) { MouseSelection.HANDLE_HIT_RADIUS_DP.dp.toPx() }
    val mouseSlopPx = with(density) { MouseSelection.DRAG_SLOP_DP.dp.toPx() }
    val edgeScrollZonePx = with(density) { HANDLE_EDGE_SCROLL_DP.dp.toPx() }
    val edgeScrollPxPerS = with(density) { MouseSelection.SCROLL_DP_PER_S.dp.toPx() }
    val caretStrokePx = with(density) { 2.dp.toPx() }
    val minCaretHeightPx = with(density) { 16.dp.toPx() }

    val latestOverlay by rememberUpdatedState(overlay)
    val latestIsReadOnly by rememberUpdatedState(isReadOnly)
    val latestOnHandleDrag by rememberUpdatedState(onHandleDrag)
    val latestOnMagnifierUpdate by rememberUpdatedState(onMagnifierUpdate)
    val latestOnMagnifierDismiss by rememberUpdatedState(onMagnifierDismiss)

    val caretAlphaState = remember { mutableFloatStateOf(1f) }
    val activeDragAnchorState = remember { mutableStateOf<Offset?>(null) }
    val activeDragHandleState = remember { mutableStateOf<SelectionHandleKind?>(null) }

    val shouldBlinkCaret = overlay.isCaretVisible &&
        overlay.caretRect != null &&
        overlay.textSelectionRects.isEmpty()

    LaunchedEffect(overlay.caretRect, shouldBlinkCaret) {
        if (!shouldBlinkCaret) {
            caretAlphaState.floatValue = 0f
            return@LaunchedEffect
        }
        while (true) {
            caretAlphaState.floatValue = 1f
            delay(CARET_BLINK_INTERVAL_MS)
            caretAlphaState.floatValue = 0f
            delay(CARET_BLINK_INTERVAL_MS)
        }
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(viewportController, handleRadiusPx, handleHitPaddingPx, calcHandleHitRadiusPx) {
                fun dispatchDragPoint(
                    kind: SelectionHandleKind,
                    action: LokEngineGateway.TouchAction,
                    pos: Offset,
                    verticalLiftPx: Float,
                    showMagnifier: Boolean,
                ) {
                    val targetX = pos.x.coerceAtLeast(0f)
                    val targetY = (pos.y - verticalLiftPx).coerceAtLeast(0f)
                    val (tx, ty) = viewportController.screenPointToDocumentTwips(targetX, targetY)
                    latestOnHandleDrag(kind, action, tx, ty)
                    if (action == LokEngineGateway.TouchAction.UP) {
                        activeDragAnchorState.value = null
                        activeDragHandleState.value = null
                        latestOnMagnifierDismiss()
                    } else {
                        activeDragAnchorState.value = Offset(targetX, targetY)
                        activeDragHandleState.value = kind
                        if (showMagnifier) latestOnMagnifierUpdate(targetX, targetY)
                    }
                }

                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    // A pointer is exact: it takes a handle only where that is drawn, and hides nothing
                    // a magnifier would have to show.
                    val isMouse = MouseSelection.isPrimaryPress(
                        down.type,
                        currentEvent.buttons.isPrimaryPressed,
                        currentEvent.buttons.isSecondaryPressed,
                    )
                    val hitPaddingPx = if (isMouse) 0f else handleHitPaddingPx

                    val graphicHit = if (!latestIsReadOnly) {
                        hitTestGraphicHandleTarget(
                            touchXPx = down.position.x,
                            touchYPx = down.position.y,
                            overlay = latestOverlay,
                            viewportController = viewportController,
                            hitRadiusPx = handleRadiusPx + hitPaddingPx,
                        )
                    } else {
                        null
                    }
                    val calcHit = if (graphicHit == null) {
                        hitTestCalcHandleTarget(
                            touchXPx = down.position.x,
                            touchYPx = down.position.y,
                            overlay = latestOverlay,
                            viewportController = viewportController,
                            hitRadiusPx = if (isMouse) calcHandleMouseRadiusPx else calcHandleHitRadiusPx,
                            allowAutoFill = !latestIsReadOnly,
                        )
                    } else {
                        null
                    }
                    val waterdropHit = if (graphicHit == null && calcHit == null) {
                        hitTestWaterdropHandleTarget(
                            touchXPx = down.position.x,
                            touchYPx = down.position.y,
                            overlay = latestOverlay,
                            viewportController = viewportController,
                            handleRadiusPx = handleRadiusPx,
                            hitPaddingPx = hitPaddingPx,
                        )
                    } else {
                        null
                    }
                    val hitKind = graphicHit?.kind ?: calcHit?.kind ?: waterdropHit?.kind ?: return@awaitEachGesture

                    if (calcHit != null) {
                        // Calc cell handles (Plan B): leave down unconsumed so taps, double-taps,
                        // long presses, and pinch zooms on nearby cells pass straight through to
                        // DocumentTiledSurface. Claim only when one finger crosses touchSlop before
                        // longPressTimeoutMillis, and anchor DOWN on the exact knob center. A mouse
                        // has no long press, and its slop is the one of the selection drag underneath.
                        val startUptime = down.uptimeMillis
                        val longPressTimeout =
                            if (isMouse) NO_LONG_PRESS_TIMEOUT_MS else viewConfiguration.longPressTimeoutMillis
                        val touchSlop = if (isMouse) mouseSlopPx else viewConfiguration.touchSlop
                        val claimingChange = withTimeoutOrNull(longPressTimeout) {
                            var claimed: PointerInputChange? = null
                            while (claimed == null) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val decision = evaluateCalcHandleTouchDecision(
                                    downPosition = down.position,
                                    currentPosition = change.position,
                                    touchSlopPx = touchSlop,
                                    elapsedMillis = (change.uptimeMillis - startUptime).coerceAtLeast(0L),
                                    longPressTimeoutMillis = longPressTimeout,
                                    pointerPressed = change.pressed,
                                    activePointerCount = event.changes.count { it.pressed },
                                    eventConsumed = change.isConsumed,
                                )
                                when (decision) {
                                    CalcHandleTouchDecision.CLAIM_DRAG -> {
                                        change.consume()
                                        claimed = change
                                    }
                                    CalcHandleTouchDecision.PASS_THROUGH -> break
                                    CalcHandleTouchDecision.PENDING -> Unit
                                }
                            }
                            claimed
                        } ?: return@awaitEachGesture

                        val knobAnchor = Offset(
                            x = calcHit.knobCenter.x.coerceAtLeast(0f),
                            y = calcHit.knobCenter.y.coerceAtLeast(0f),
                        )
                        var lastEnginePos = computeCalcHandleDragPoint(
                            knobCenter = knobAnchor,
                            downPosition = down.position,
                            currentPosition = claimingChange.position,
                        )
                        var handleEdgeScrollJob: Job? = null
                        var handleDragging = true
                        fun updateCalcHandleEdgeScroll() {
                            fun velocity(): Offset {
                                if (!handleDragging) return Offset.Zero
                                return MouseSelection.scrollVelocity(
                                    viewport = viewportController.currentSnapshot(),
                                    press = knobAnchor,
                                    point = lastEnginePos,
                                    edgePx = edgeScrollZonePx,
                                    slopPx = touchSlop,
                                    pxPerS = edgeScrollPxPerS,
                                )
                            }
                            if (velocity() == Offset.Zero || handleEdgeScrollJob?.isActive == true) return
                            handleEdgeScrollJob = scope.launch {
                                var lastFrameNanos = withFrameNanos { it }
                                while (handleDragging) {
                                    val frameNanos = withFrameNanos { it }
                                    val seconds = ((frameNanos - lastFrameNanos) / 1e9f).coerceAtMost(MAX_HANDLE_SCROLL_STEP_S)
                                    lastFrameNanos = frameNanos
                                    val step = velocity() * seconds
                                    if (step == Offset.Zero) break
                                    val before = viewportController.currentSnapshot()
                                    if (viewportController.panBy(step.x, step.y) == before) break
                                    dispatchDragPoint(
                                        hitKind,
                                        LokEngineGateway.TouchAction.MOVE,
                                        lastEnginePos,
                                        verticalLiftPx = 0f,
                                        showMagnifier = !isMouse,
                                    )
                                }
                            }
                        }
                        dispatchDragPoint(
                            hitKind,
                            LokEngineGateway.TouchAction.DOWN,
                            knobAnchor,
                            verticalLiftPx = 0f,
                            showMagnifier = !isMouse,
                        )
                        try {
                            dispatchDragPoint(
                                hitKind,
                                LokEngineGateway.TouchAction.MOVE,
                                lastEnginePos,
                                verticalLiftPx = 0f,
                                showMagnifier = !isMouse,
                            )
                            drag(down.id) { change ->
                                change.consume()
                                lastEnginePos = computeCalcHandleDragPoint(
                                    knobCenter = knobAnchor,
                                    downPosition = down.position,
                                    currentPosition = change.position,
                                )
                                dispatchDragPoint(
                                    hitKind,
                                    LokEngineGateway.TouchAction.MOVE,
                                    lastEnginePos,
                                    verticalLiftPx = 0f,
                                    showMagnifier = !isMouse,
                                )
                                updateCalcHandleEdgeScroll()
                            }
                        } finally {
                            handleDragging = false
                            handleEdgeScrollJob?.cancel()
                            dispatchDragPoint(
                                hitKind,
                                LokEngineGateway.TouchAction.UP,
                                lastEnginePos,
                                verticalLiftPx = 0f,
                                showMagnifier = !isMouse,
                            )
                        }
                        return@awaitEachGesture
                    }

                    // Graphic/shape handles & Writer waterdrop handles: immediate capture, anchored
                    // on the exact handle/caret position so SdrView::PickHandle always hits the exact
                    // knob and waterdrop grabs never jump by the bulb/touch-padding offset.
                    down.consume()
                    val rawAnchor = graphicHit?.knobCenter ?: waterdropHit!!.anchorPoint
                    val dragAnchor = Offset(
                        x = rawAnchor.x.coerceAtLeast(0f),
                        y = rawAnchor.y.coerceAtLeast(0f),
                    )
                    var lastEnginePos = dragAnchor
                    val enableEdgeScroll = waterdropHit != null
                    var waterdropEdgeScrollJob: Job? = null
                    var waterdropDragging = true
                    fun updateWaterdropEdgeScroll() {
                        if (!enableEdgeScroll) return
                        fun velocity(): Offset {
                            if (!waterdropDragging) return Offset.Zero
                            return MouseSelection.scrollVelocity(
                                viewport = viewportController.currentSnapshot(),
                                press = dragAnchor,
                                point = lastEnginePos,
                                edgePx = edgeScrollZonePx,
                                slopPx = viewConfiguration.touchSlop,
                                pxPerS = edgeScrollPxPerS,
                            )
                        }
                        if (velocity() == Offset.Zero || waterdropEdgeScrollJob?.isActive == true) return
                        waterdropEdgeScrollJob = scope.launch {
                            var lastFrameNanos = withFrameNanos { it }
                            while (waterdropDragging) {
                                val frameNanos = withFrameNanos { it }
                                val seconds = ((frameNanos - lastFrameNanos) / 1e9f).coerceAtMost(MAX_HANDLE_SCROLL_STEP_S)
                                lastFrameNanos = frameNanos
                                val step = velocity() * seconds
                                if (step == Offset.Zero) break
                                val before = viewportController.currentSnapshot()
                                if (viewportController.panBy(step.x, step.y) == before) break
                                dispatchDragPoint(
                                    hitKind,
                                    LokEngineGateway.TouchAction.MOVE,
                                    lastEnginePos,
                                    verticalLiftPx = 0f,
                                    showMagnifier = !isMouse,
                                )
                            }
                        }
                    }
                    dispatchDragPoint(
                        hitKind,
                        LokEngineGateway.TouchAction.DOWN,
                        dragAnchor,
                        verticalLiftPx = 0f,
                        showMagnifier = !isMouse,
                    )
                    try {
                        drag(down.id) { change ->
                            change.consume()
                            lastEnginePos = computeAnchoredHandleDragPoint(
                                anchorCenter = dragAnchor,
                                downPosition = down.position,
                                currentPosition = change.position,
                            )
                            dispatchDragPoint(
                                hitKind,
                                LokEngineGateway.TouchAction.MOVE,
                                lastEnginePos,
                                verticalLiftPx = 0f,
                                showMagnifier = !isMouse,
                            )
                            updateWaterdropEdgeScroll()
                        }
                    } finally {
                        // Lifted, cancelled by the system, or the gesture scope itself was cancelled
                        // (recomposition with new keys, canvas leaving): the engine must always see the
                        // UP, or it keeps the handle grabbed, and the magnifier must not stay on screen.
                        waterdropDragging = false
                        waterdropEdgeScrollJob?.cancel()
                        dispatchDragPoint(
                            hitKind,
                            LokEngineGateway.TouchAction.UP,
                            lastEnginePos,
                            verticalLiftPx = 0f,
                            showMagnifier = !isMouse,
                        )
                    }
                }
            },
    ) {
        // Subscribe draw phase only to viewport scroll/zoom revision
        viewportRevisionProvider()

        // 1. Search highlights
        val highlightCorner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
        for (twipRect in overlay.searchHighlightRects) {
            val rect = viewportController.documentTwipRectToScreenRect(twipRect)
            if (rect.isOnCanvas(size.width, size.height)) {
                drawRoundRect(
                    color = searchHighlightColor,
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(rect.width, rect.height),
                    cornerRadius = highlightCorner,
                )
            }
        }

        // 2. Text selection highlight bands
        for (twipRect in overlay.textSelectionRects) {
            val rect = viewportController.documentTwipRectToScreenRect(twipRect)
            if (rect.isOnCanvas(size.width, size.height)) {
                drawRect(
                    color = selectionFillColor,
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(rect.width, rect.height),
                )
            }
        }

        // 3. Calc multi-cell range selection, active cell focus border, AutoFill preview & drag handles
        overlay.cellSelectionArea?.let { rangeTwip ->
            val rangeRect = viewportController.documentTwipRectToScreenRect(rangeTwip)
            if (rangeRect.width > 0f && rangeRect.height > 0f) {
                drawRect(
                    color = primaryColor.copy(alpha = 0.16f),
                    topLeft = Offset(rangeRect.left, rangeRect.top),
                    size = Size(rangeRect.width, rangeRect.height),
                )
                drawRect(
                    color = primaryColor,
                    topLeft = Offset(rangeRect.left, rangeRect.top),
                    size = Size(rangeRect.width, rangeRect.height),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        overlay.cellAutoFillArea?.let { fillTwip ->
            val fillRect = viewportController.documentTwipRectToScreenRect(fillTwip)
            if (fillRect.width > 0f && fillRect.height > 0f) {
                drawRect(
                    color = primaryColor.copy(alpha = 0.10f),
                    topLeft = Offset(fillRect.left, fillRect.top),
                    size = Size(fillRect.width, fillRect.height),
                )
                drawRect(
                    color = primaryColor,
                    topLeft = Offset(fillRect.left, fillRect.top),
                    size = Size(fillRect.width, fillRect.height),
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f),
                    ),
                )
            }
        }

        overlay.cellCursor?.let { cell ->
            val rect = viewportController.documentTwipRectToScreenRect(cell.bounds)
            if (rect.width > 0f && rect.height > 0f) {
                drawRect(
                    color = primaryColor,
                    topLeft = Offset(rect.left, rect.top),
                    size = Size(rect.width, rect.height),
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        }

        resolveCalcHandles(overlay, viewportController)?.let { calcHandles ->
            val rangeKnobRadius = 5.dp.toPx()
            drawCircle(
                color = surfaceColor,
                radius = rangeKnobRadius,
                center = calcHandles.topLeftKnobCenter,
            )
            drawCircle(
                color = primaryColor,
                radius = rangeKnobRadius,
                center = calcHandles.topLeftKnobCenter,
                style = Stroke(width = 2.dp.toPx()),
            )

            val autoFillSize = 9.dp.toPx()
            val halfAf = autoFillSize / 2f
            drawRect(
                color = surfaceColor,
                topLeft = Offset(
                    calcHandles.autoFillKnobCenter.x - halfAf - 1.dp.toPx(),
                    calcHandles.autoFillKnobCenter.y - halfAf - 1.dp.toPx(),
                ),
                size = Size(autoFillSize + 2.dp.toPx(), autoFillSize + 2.dp.toPx()),
            )
            drawRect(
                color = primaryColor,
                topLeft = Offset(
                    calcHandles.autoFillKnobCenter.x - halfAf,
                    calcHandles.autoFillKnobCenter.y - halfAf,
                ),
                size = Size(autoFillSize, autoFillSize),
            )
        }

        // 4. Graphic / OLE / Shape bounding frame + engine-reported resize or rotate/shear handles
        resolveGraphicHandles(overlay, viewportController)?.let { resolvedGraphic ->
            val rect = resolvedGraphic.bounds
            val frameColor = if (resolvedGraphic.isRotateMode) graphicRotateColor else graphicBorderColor
            drawRect(
                color = frameColor,
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width, rect.height),
                style = Stroke(
                    width = 1.5.dp.toPx(),
                    pathEffect = if (resolvedGraphic.isRotateMode) {
                        PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f)
                    } else {
                        null
                    },
                ),
            )
            // The engine only learns of the drag once it ends, so the size to come is drawn here. A rotated
            // shape would not end up as this rectangle.
            val draggedTo = activeDragAnchorState.value
            val draggedHandle = activeDragHandleState.value
            if (draggedTo != null && draggedHandle != null &&
                !resolvedGraphic.isRotateMode && resolvedGraphic.rotationAngleDegrees == 0f
            ) {
                previewResizedBounds(rect, draggedHandle, draggedTo)?.let { resized ->
                    drawRect(
                        color = frameColor,
                        topLeft = Offset(resized.left, resized.top),
                        size = Size(resized.width, resized.height),
                        style = Stroke(
                            width = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f),
                        ),
                    )
                }
            }
            // In native rotate mode, show the engine's Ref1 rotation pivot crosshair.
            resolvedGraphic.rotationPivot?.let { pivot ->
                val pivotRadius = 6.dp.toPx()
                val arm = 10.dp.toPx()
                drawCircle(color = surfaceColor, radius = pivotRadius, center = pivot)
                drawCircle(
                    color = graphicRotateColor,
                    radius = pivotRadius,
                    center = pivot,
                    style = Stroke(width = 1.75.dp.toPx()),
                )
                drawLine(
                    color = graphicRotateColor,
                    start = Offset(pivot.x - arm, pivot.y),
                    end = Offset(pivot.x + arm, pivot.y),
                    strokeWidth = 1.5.dp.toPx(),
                )
                drawLine(
                    color = graphicRotateColor,
                    start = Offset(pivot.x, pivot.y - arm),
                    end = Offset(pivot.x, pivot.y + arm),
                    strokeWidth = 1.5.dp.toPx(),
                )
            }
            val resizeKnobRadius = 4.5.dp.toPx()
            val rotateCornerRadius = 6.dp.toPx()
            for ((kind, knob) in resolvedGraphic.knobs) {
                val isRotateCorner = resolvedGraphic.isRotateMode && isGraphicCornerHandle(kind)
                val radius = if (isRotateCorner) rotateCornerRadius else resizeKnobRadius
                drawCircle(color = surfaceColor, radius = radius, center = knob)
                drawCircle(
                    color = frameColor,
                    radius = radius,
                    center = knob,
                    style = Stroke(width = if (isRotateCorner) 2.25.dp.toPx() else 1.5.dp.toPx()),
                )
                if (isRotateCorner) {
                    drawCircle(color = frameColor, radius = 2.dp.toPx(), center = knob)
                }
            }
        }

        // 5. Blinking vertical text caret
        if (shouldBlinkCaret) {
            val alpha = caretAlphaState.floatValue
            val caretRect = overlay.caretRect
            if (alpha > 0f && caretRect != null &&
                !viewportController.currentSnapshot().isUnderFrozenPanes(caretRect.x, caretRect.y)
            ) {
                val screenCaret = viewportController.documentTwipRectToScreenRect(caretRect)
                val topY = screenCaret.top
                val bottomY = maxOf(screenCaret.bottom, topY + minCaretHeightPx)
                drawLine(
                    color = primaryColor.copy(alpha = alpha),
                    start = Offset(screenCaret.left, topY),
                    end = Offset(screenCaret.left, bottomY),
                    strokeWidth = caretStrokePx,
                    cap = StrokeCap.Round,
                )
            }
        }

        // 6. Waterdrop selection handles
        val handles = resolveSelectionHandles(overlay, viewportController)
        handles.startAnchor?.let { anchor ->
            val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.START, handleRadiusPx)
            drawWaterdropHandle(geom, primaryColor, onPrimaryColor)
        }
        handles.endAnchor?.let { anchor ->
            val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.END, handleRadiusPx)
            drawWaterdropHandle(geom, primaryColor, onPrimaryColor)
        }

        // 7. Subtle precision focus ring while dragging a handle
        activeDragAnchorState.value?.let { focus ->
            drawCircle(
                color = primaryColor.copy(alpha = 0.25f),
                radius = 16.dp.toPx(),
                center = focus,
            )
            drawCircle(
                color = primaryColor,
                radius = 3.dp.toPx(),
                center = focus,
            )
        }
    }
}

private fun DrawScope.drawWaterdropHandle(
    geom: WaterdropHandleGeometry,
    fillColor: Color,
    outlineColor: Color,
) {
    val r = geom.radiusPx
    val cx = geom.centerXPx
    val cy = geom.centerYPx

    // Teardrop silhouette combining circular bulb + pointed beak anchored at (tipXPx, tipYPx)
    val beakPath = Path().apply {
        moveTo(geom.tipXPx, geom.tipYPx)
        if (geom.kind == SelectionHandleKind.START) {
            lineTo(cx - r * 0.45f, cy - r * 0.72f)
            lineTo(cx + r * 0.92f, cy - r * 0.15f)
        } else {
            lineTo(cx - r * 0.92f, cy - r * 0.15f)
            lineTo(cx + r * 0.45f, cy - r * 0.72f)
        }
        close()
    }
    drawPath(path = beakPath, color = fillColor)
    drawCircle(color = fillColor, radius = r, center = Offset(cx, cy))
    drawCircle(
        color = outlineColor.copy(alpha = 0.85f),
        radius = r,
        center = Offset(cx, cy),
        style = Stroke(width = 1.dp.toPx()),
    )
}

private fun isGraphicCornerHandle(kind: SelectionHandleKind): Boolean = when (kind) {
    SelectionHandleKind.GRAPHIC_NW,
    SelectionHandleKind.GRAPHIC_NE,
    SelectionHandleKind.GRAPHIC_SW,
    SelectionHandleKind.GRAPHIC_SE -> true
    else -> false
}

private const val CARET_BLINK_INTERVAL_MS = 530L

/** Long enough for any press of a mouse button (12 days), short enough not to overflow a clock. */
private const val NO_LONG_PRESS_TIMEOUT_MS = 1_000_000_000L

private const val HANDLE_EDGE_SCROLL_DP = 36f
private const val MAX_HANDLE_SCROLL_STEP_S = 0.05f

@Preview(showBackground = true, widthDp = 360, heightDp = 240)
@Composable
private fun SelectionOverlayCanvasPreview() {
    val controller = remember {
        ViewportController(dpi = 96f).apply {
            configureDocument(TwipRect.A4_PAGE, partIndex = 0)
            updateViewportSize(widthPx = 900, heightPx = 600, fitWidthIfUnset = false)
        }
    }
    val previewOverlay = SelectionOverlayState(
        caretRect = TwipRect(Twip(1440), Twip(720), Twip.ZERO, Twip(300)),
        isCaretVisible = true,
        textSelectionRects = listOf(
            TwipRect(Twip(1440), Twip(1440), Twip(4200), Twip(300)),
            TwipRect(Twip(1440), Twip(1780), Twip(2400), Twip(300)),
        ),
        handleStart = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(300)),
        handleEnd = TwipRect(Twip(3840), Twip(1780), Twip.ZERO, Twip(300)),
        cellCursor = CellCursorState(
            bounds = TwipRect(Twip(1440), Twip(2400), Twip(2200), Twip(420)),
            column = 1,
            row = 3,
            addressLabel = "B4",
            formulaText = "=SUM(A1:A3)",
        ),
    )

    LibreTheme {
        Box(modifier = Modifier.fillMaxSize()) {
            SelectionOverlayCanvas(
                overlay = previewOverlay,
                viewportController = controller,
                viewportRevisionProvider = { 0L },
            )
        }
    }
}
