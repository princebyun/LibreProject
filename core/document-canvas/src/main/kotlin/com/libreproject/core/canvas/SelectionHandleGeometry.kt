package com.libreproject.core.canvas

import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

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
