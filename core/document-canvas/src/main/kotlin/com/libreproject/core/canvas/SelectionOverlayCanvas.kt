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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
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
import kotlinx.coroutines.delay

enum class SelectionHandleKind {
    START,
    END,
    CELL_RANGE_TOP_LEFT,
    CELL_RANGE_BOTTOM_RIGHT,
    CELL_AUTO_FILL,
    GRAPHIC_NW,
    GRAPHIC_N,
    GRAPHIC_NE,
    GRAPHIC_E,
    GRAPHIC_SE,
    GRAPHIC_S,
    GRAPHIC_SW,
    GRAPHIC_W,
    GRAPHIC_ROTATE,
}

data class ResolvedCalcHandles(
    val activeBounds: ScreenRectPx,
    val topLeftKnobCenter: Offset,
    val autoFillKnobCenter: Offset,
)

data class ResolvedGraphicHandles(
    val bounds: ScreenRectPx,
    val knobs: Map<SelectionHandleKind, Offset>,
    val rotationAngleDegrees: Float,
)

data class ResolvedSelectionHandles(
    val startAnchor: ScreenRectPx?,
    val endAnchor: ScreenRectPx?,
)

data class WaterdropHandleGeometry(
    val kind: SelectionHandleKind,
    val tipXPx: Float,
    val tipYPx: Float,
    val centerXPx: Float,
    val centerYPx: Float,
    val radiusPx: Float,
)

/**
 * Resolves screen-space handle anchor rects from [SelectionOverlayState], falling back
 * to the leading/trailing edges of [SelectionOverlayState.textSelectionRects] when
 * explicit start/end handle callbacks have not arrived yet.
 */
fun resolveSelectionHandles(
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
): ResolvedSelectionHandles {
    val startTwip = overlay.handleStart ?: overlay.textSelectionRects.firstOrNull()?.let { first ->
        TwipRect(first.x, first.y, Twip.ZERO, first.height)
    }
    val endTwip = overlay.handleEnd ?: overlay.textSelectionRects.lastOrNull()?.let { last ->
        TwipRect(last.right, last.y, Twip.ZERO, last.height)
    }
    return ResolvedSelectionHandles(
        startAnchor = startTwip?.let(viewportController::documentTwipRectToScreenRect),
        endAnchor = endTwip?.let(viewportController::documentTwipRectToScreenRect),
    )
}

fun computeWaterdropGeometry(
    anchor: ScreenRectPx,
    kind: SelectionHandleKind,
    radiusPx: Float,
): WaterdropHandleGeometry {
    return when (kind) {
        SelectionHandleKind.START -> WaterdropHandleGeometry(
            kind = kind,
            tipXPx = anchor.left,
            tipYPx = anchor.bottom,
            centerXPx = anchor.left - radiusPx * 0.72f,
            centerYPx = anchor.bottom + radiusPx * 1.15f,
            radiusPx = radiusPx,
        )
        else -> WaterdropHandleGeometry(
            kind = kind,
            tipXPx = anchor.right,
            tipYPx = anchor.bottom,
            centerXPx = anchor.right + radiusPx * 0.72f,
            centerYPx = anchor.bottom + radiusPx * 1.15f,
            radiusPx = radiusPx,
        )
    }
}

fun hitTestWaterdropHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    handleRadiusPx: Float,
    hitPaddingPx: Float,
): SelectionHandleKind? {
    val resolved = resolveSelectionHandles(overlay, viewportController)
    val maxDist = handleRadiusPx + hitPaddingPx
    val maxDistSq = maxDist * maxDist

    val startDistSq = resolved.startAnchor?.let { anchor ->
        val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.START, handleRadiusPx)
        val dx = touchXPx - geom.centerXPx
        val dy = touchYPx - geom.centerYPx
        (dx * dx + dy * dy).takeIf { it <= maxDistSq }
    }
    val endDistSq = resolved.endAnchor?.let { anchor ->
        val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.END, handleRadiusPx)
        val dx = touchXPx - geom.centerXPx
        val dy = touchYPx - geom.centerYPx
        (dx * dx + dy * dy).takeIf { it <= maxDistSq }
    }

    return when {
        startDistSq != null && endDistSq != null -> {
            if (startDistSq <= endDistSq) SelectionHandleKind.START else SelectionHandleKind.END
        }
        startDistSq != null -> SelectionHandleKind.START
        endDistSq != null -> SelectionHandleKind.END
        else -> null
    }
}

/**
 * Resolves screen-space Calc range-selection & AutoFill handle centers from
 * [SelectionOverlayState.cellSelectionArea] (when multi-cell) or [SelectionOverlayState.cellCursor].
 */
fun resolveCalcHandles(
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
): ResolvedCalcHandles? {
    val activeTwipBounds = overlay.cellSelectionArea ?: overlay.cellCursor?.bounds ?: return null
    if (activeTwipBounds.isEmpty) return null
    val screen = viewportController.documentTwipRectToScreenRect(activeTwipBounds)
    if (screen.width <= 0f || screen.height <= 0f) return null
    return ResolvedCalcHandles(
        activeBounds = screen,
        topLeftKnobCenter = Offset(screen.left, screen.top),
        autoFillKnobCenter = Offset(screen.right, screen.bottom),
    )
}

/**
 * Hit-tests Calc's bottom-right AutoFill square knob (highest priority) and top-left
 * range-selection drag knob.
 */
fun hitTestCalcHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    hitRadiusPx: Float,
): SelectionHandleKind? {
    val resolved = resolveCalcHandles(overlay, viewportController) ?: return null
    val maxDistSq = hitRadiusPx * hitRadiusPx

    val afDx = touchXPx - resolved.autoFillKnobCenter.x
    val afDy = touchYPx - resolved.autoFillKnobCenter.y
    if (afDx * afDx + afDy * afDy <= maxDistSq) {
        return SelectionHandleKind.CELL_AUTO_FILL
    }

    val tlDx = touchXPx - resolved.topLeftKnobCenter.x
    val tlDy = touchYPx - resolved.topLeftKnobCenter.y
    if (tlDx * tlDx + tlDy * tlDy <= maxDistSq) {
        return SelectionHandleKind.CELL_RANGE_TOP_LEFT
    }
    return null
}

/**
 * Resolves screen-space coordinates for a selected graphic/shape/OLE bounding box's
 * 8 resize knobs plus its top-center rotation handle stem.
 */
fun resolveGraphicHandles(
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    rotateStemPx: Float,
): ResolvedGraphicHandles? {
    val graphic = overlay.graphicSelection ?: return null
    if (graphic.bounds.isEmpty) return null
    val rect = viewportController.documentTwipRectToScreenRect(graphic.bounds)
    if (rect.width <= 0f || rect.height <= 0f) return null
    val knobs = mapOf(
        SelectionHandleKind.GRAPHIC_NW to Offset(rect.left, rect.top),
        SelectionHandleKind.GRAPHIC_N to Offset(rect.centerX, rect.top),
        SelectionHandleKind.GRAPHIC_NE to Offset(rect.right, rect.top),
        SelectionHandleKind.GRAPHIC_E to Offset(rect.right, rect.centerY),
        SelectionHandleKind.GRAPHIC_SE to Offset(rect.right, rect.bottom),
        SelectionHandleKind.GRAPHIC_S to Offset(rect.centerX, rect.bottom),
        SelectionHandleKind.GRAPHIC_SW to Offset(rect.left, rect.bottom),
        SelectionHandleKind.GRAPHIC_W to Offset(rect.left, rect.centerY),
        SelectionHandleKind.GRAPHIC_ROTATE to Offset(rect.centerX, (rect.top - rotateStemPx).coerceAtLeast(8f)),
    )
    return ResolvedGraphicHandles(
        bounds = rect,
        knobs = knobs,
        rotationAngleDegrees = graphic.rotationAngleHundredths / 100f,
    )
}

/**
 * Hit-tests the 8 resize handles and top rotation knob of an active [GraphicSelectionState].
 */
fun hitTestGraphicHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    rotateStemPx: Float,
    hitRadiusPx: Float,
): SelectionHandleKind? {
    val resolved = resolveGraphicHandles(overlay, viewportController, rotateStemPx) ?: return null
    val maxDistSq = hitRadiusPx * hitRadiusPx
    var bestKind: SelectionHandleKind? = null
    var bestDistSq = Float.MAX_VALUE
    for ((kind, center) in resolved.knobs) {
        val dx = touchXPx - center.x
        val dy = touchYPx - center.y
        val distSq = dx * dx + dy * dy
        if (distSq <= maxDistSq && distSq < bestDistSq) {
            bestDistSq = distSq
            bestKind = kind
        }
    }
    return bestKind
}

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
    modifier: Modifier = Modifier,
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val selectionFillColor = primaryColor.copy(alpha = 0.24f)
    val searchHighlightColor = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.35f)
    val graphicBorderColor = MaterialTheme.colorScheme.secondary
    val surfaceColor = MaterialTheme.colorScheme.surface

    val density = LocalDensity.current
    val handleRadiusPx = with(density) { 10.dp.toPx() }
    val handleHitPaddingPx = with(density) { 18.dp.toPx() }
    val graphicRotateStemPx = with(density) { 26.dp.toPx() }
    val caretStrokePx = with(density) { 2.dp.toPx() }
    val minCaretHeightPx = with(density) { 16.dp.toPx() }

    val latestOverlay by rememberUpdatedState(overlay)
    val latestOnHandleDrag by rememberUpdatedState(onHandleDrag)
    val latestOnMagnifierUpdate by rememberUpdatedState(onMagnifierUpdate)
    val latestOnMagnifierDismiss by rememberUpdatedState(onMagnifierDismiss)

    val caretAlphaState = remember { mutableFloatStateOf(1f) }
    val activeDragAnchorState = remember { mutableStateOf<Offset?>(null) }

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
            .pointerInput(viewportController, handleRadiusPx, handleHitPaddingPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val graphicHit = hitTestGraphicHandle(
                        touchXPx = down.position.x,
                        touchYPx = down.position.y,
                        overlay = latestOverlay,
                        viewportController = viewportController,
                        rotateStemPx = graphicRotateStemPx,
                        hitRadiusPx = handleRadiusPx + handleHitPaddingPx,
                    )
                    val calcHit = if (graphicHit == null) {
                        hitTestCalcHandle(
                            touchXPx = down.position.x,
                            touchYPx = down.position.y,
                            overlay = latestOverlay,
                            viewportController = viewportController,
                            hitRadiusPx = handleRadiusPx + handleHitPaddingPx,
                        )
                    } else {
                        null
                    }
                    val hitKind = graphicHit ?: calcHit ?: hitTestWaterdropHandle(
                        touchXPx = down.position.x,
                        touchYPx = down.position.y,
                        overlay = latestOverlay,
                        viewportController = viewportController,
                        handleRadiusPx = handleRadiusPx,
                        hitPaddingPx = handleHitPaddingPx,
                    ) ?: return@awaitEachGesture

                    down.consume()
                    val verticalLiftPx = if (graphicHit != null || calcHit != null) 0f else handleRadiusPx * 1.4f

                    fun dispatchDragPoint(action: LokEngineGateway.TouchAction, pos: Offset) {
                        val targetX = pos.x
                        val targetY = (pos.y - verticalLiftPx).coerceAtLeast(0f)
                        val (tx, ty) = viewportController.screenPointToDocumentTwips(targetX, targetY)
                        latestOnHandleDrag(hitKind, action, tx, ty)
                        if (action == LokEngineGateway.TouchAction.UP) {
                            activeDragAnchorState.value = null
                            latestOnMagnifierDismiss()
                        } else {
                            activeDragAnchorState.value = Offset(targetX, targetY)
                            latestOnMagnifierUpdate(targetX, targetY)
                        }
                    }

                    var lastPos = down.position
                    dispatchDragPoint(LokEngineGateway.TouchAction.DOWN, lastPos)
                    try {
                        drag(down.id) { change ->
                            change.consume()
                            lastPos = change.position
                            dispatchDragPoint(LokEngineGateway.TouchAction.MOVE, lastPos)
                        }
                    } finally {
                        // Lifted, cancelled by the system, or the gesture scope itself was cancelled
                        // (recomposition with new keys, canvas leaving): the engine must always see the
                        // UP, or it keeps the handle grabbed, and the magnifier must not stay on screen.
                        dispatchDragPoint(LokEngineGateway.TouchAction.UP, lastPos)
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
            if (rect.width > 0f && rect.height > 0f) {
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
            if (rect.width > 0f && rect.height > 0f) {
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

        // 4. Graphic / OLE / Shape bounding frame + 8 resize knobs + top rotation handle
        resolveGraphicHandles(overlay, viewportController, graphicRotateStemPx)?.let { resolvedGraphic ->
            val rect = resolvedGraphic.bounds
            drawRect(
                color = graphicBorderColor,
                topLeft = Offset(rect.left, rect.top),
                size = Size(rect.width, rect.height),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            val topCenter = Offset(rect.centerX, rect.top)
            val rotateKnob = resolvedGraphic.knobs[SelectionHandleKind.GRAPHIC_ROTATE]
            if (rotateKnob != null) {
                drawLine(
                    color = graphicBorderColor,
                    start = topCenter,
                    end = rotateKnob,
                    strokeWidth = 1.5.dp.toPx(),
                )
                val rotateRadius = 6.dp.toPx()
                drawCircle(color = surfaceColor, radius = rotateRadius, center = rotateKnob)
                drawCircle(
                    color = primaryColor,
                    radius = rotateRadius,
                    center = rotateKnob,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
            val knobRadius = 4.5.dp.toPx()
            for ((kind, knob) in resolvedGraphic.knobs) {
                if (kind == SelectionHandleKind.GRAPHIC_ROTATE) continue
                drawCircle(color = surfaceColor, radius = knobRadius, center = knob)
                drawCircle(
                    color = graphicBorderColor,
                    radius = knobRadius,
                    center = knob,
                    style = Stroke(width = 1.5.dp.toPx()),
                )
            }
        }

        // 5. Blinking vertical text caret
        if (shouldBlinkCaret) {
            val alpha = caretAlphaState.floatValue
            val caretRect = overlay.caretRect
            if (alpha > 0f && caretRect != null) {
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

private const val CARET_BLINK_INTERVAL_MS = 530L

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
