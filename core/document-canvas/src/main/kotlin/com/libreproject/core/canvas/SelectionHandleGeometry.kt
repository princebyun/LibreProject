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
 * Hit radius for Calc cell handles (AutoFill & top-left range knob), tightened from 28dp so
 * nearby neighbour cells stay easy to tap and pan even at 100%/50% zoom.
 */
const val CALC_HANDLE_HIT_RADIUS_DP = 18f

data class CalcHandleHit(
    val kind: SelectionHandleKind,
    val knobCenter: Offset,
)

/**
 * Outcome while a finger down on a Calc cell handle is deciding between handle drag vs pass-through
 * to the sheet underneath (tap, double-tap, long-press, or multi-touch pinch zoom).
 */
enum class CalcHandleTouchDecision {
    /** Still inside touch slop and before the long-press timeout; wait for the next pointer event. */
    PENDING,
    /** Single finger moved past touch slop before long-press timeout: claim as a Calc handle drag. */
    CLAIM_DRAG,
    /** Lifted (tap), held past long-press timeout, multi-touch, or already consumed: pass through. */
    PASS_THROUGH,
}

/**
 * Hit-tests Calc's bottom-right AutoFill square knob and top-left range-selection drag knob,
 * returning both the winning handle kind and its screen-space knob center. When both knobs fall
 * within [hitRadiusPx] on a narrow/zoomed-out cell, the closer knob wins (AutoFill wins ties).
 */
fun hitTestCalcHandleTarget(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    hitRadiusPx: Float,
    allowAutoFill: Boolean = true,
): CalcHandleHit? {
    val resolved = resolveCalcHandles(overlay, viewportController) ?: return null
    val maxDistSq = hitRadiusPx * hitRadiusPx

    val afDistSq = if (allowAutoFill) {
        val dx = touchXPx - resolved.autoFillKnobCenter.x
        val dy = touchYPx - resolved.autoFillKnobCenter.y
        (dx * dx + dy * dy).takeIf { it <= maxDistSq }
    } else {
        null
    }

    val tlDistSq = run {
        val dx = touchXPx - resolved.topLeftKnobCenter.x
        val dy = touchYPx - resolved.topLeftKnobCenter.y
        (dx * dx + dy * dy).takeIf { it <= maxDistSq }
    }

    return when {
        afDistSq != null && tlDistSq != null -> {
            if (afDistSq <= tlDistSq + 1e-3f) {
                CalcHandleHit(SelectionHandleKind.CELL_AUTO_FILL, resolved.autoFillKnobCenter)
            } else {
                CalcHandleHit(SelectionHandleKind.CELL_RANGE_TOP_LEFT, resolved.topLeftKnobCenter)
            }
        }
        afDistSq != null -> CalcHandleHit(SelectionHandleKind.CELL_AUTO_FILL, resolved.autoFillKnobCenter)
        tlDistSq != null -> CalcHandleHit(SelectionHandleKind.CELL_RANGE_TOP_LEFT, resolved.topLeftKnobCenter)
        else -> null
    }
}

/**
 * Hit-tests Calc's bottom-right AutoFill square knob and top-left range-selection drag knob.
 */
fun hitTestCalcHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    hitRadiusPx: Float,
): SelectionHandleKind? = hitTestCalcHandleTarget(
    touchXPx = touchXPx,
    touchYPx = touchYPx,
    overlay = overlay,
    viewportController = viewportController,
    hitRadiusPx = hitRadiusPx,
)?.kind

/**
 * Pure decision rule for Calc cell handle touch disambiguation (Plan B):
 * - Taps (`!pointerPressed`), multi-touch (`activePointerCount > 1`), already-consumed events, and
 *   holds reaching `longPressTimeoutMillis` always pass through to the document underneath.
 * - Only single-finger movement past `touchSlopPx` strictly before `longPressTimeoutMillis` claims
 *   the gesture as a Calc handle drag.
 */
fun evaluateCalcHandleTouchDecision(
    downPosition: Offset,
    currentPosition: Offset,
    touchSlopPx: Float,
    elapsedMillis: Long,
    longPressTimeoutMillis: Long,
    pointerPressed: Boolean,
    activePointerCount: Int,
    eventConsumed: Boolean,
): CalcHandleTouchDecision {
    if (eventConsumed || activePointerCount > 1 || !pointerPressed) {
        return CalcHandleTouchDecision.PASS_THROUGH
    }
    if (elapsedMillis >= longPressTimeoutMillis) {
        return CalcHandleTouchDecision.PASS_THROUGH
    }
    return if ((currentPosition - downPosition).getDistance() > touchSlopPx) {
        CalcHandleTouchDecision.CLAIM_DRAG
    } else {
        CalcHandleTouchDecision.PENDING
    }
}

/**
 * Translates a Calc handle drag finger position so the engine always receives `DOWN` on the exact
 * [knobCenter] (needed for Calc AutoFill hit detection) and continuous 1:1 deltas from there.
 */
fun computeCalcHandleDragPoint(
    knobCenter: Offset,
    downPosition: Offset,
    currentPosition: Offset,
): Offset = Offset(
    x = (knobCenter.x + (currentPosition.x - downPosition.x)).coerceAtLeast(0f),
    y = (knobCenter.y + (currentPosition.y - downPosition.y)).coerceAtLeast(0f),
)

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
