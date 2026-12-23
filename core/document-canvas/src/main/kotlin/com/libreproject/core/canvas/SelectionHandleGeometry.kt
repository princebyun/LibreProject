package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import com.libreproject.core.model.GraphicHandleRole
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
    val isRotateMode: Boolean = false,
    /** Screen-space rotation center (`Ref1` or bounding center in limited rotate mode). */
    val rotationPivot: Offset? = null,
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

data class WaterdropHandleHit(
    val kind: SelectionHandleKind,
    /** Exact text-line anchor point (`tipX`, vertical midpoint of selection edge) for 1:1 drag tracking. */
    val anchorPoint: Offset,
)

data class GraphicHandleHit(
    val kind: SelectionHandleKind,
    /** Exact screen-space handle center so LOK `setGraphicSelection(START)` always hits `SdrView::PickHandle`. */
    val knobCenter: Offset,
)

fun hitTestWaterdropHandleTarget(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    handleRadiusPx: Float,
    hitPaddingPx: Float,
): WaterdropHandleHit? {
    val resolved = resolveSelectionHandles(overlay, viewportController)
    val maxDist = handleRadiusPx + hitPaddingPx
    val maxDistSq = maxDist * maxDist

    val startHit = resolved.startAnchor?.let { anchor ->
        val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.START, handleRadiusPx)
        val dx = touchXPx - geom.centerXPx
        val dy = touchYPx - geom.centerYPx
        val distSq = dx * dx + dy * dy
        if (distSq <= maxDistSq) {
            distSq to WaterdropHandleHit(SelectionHandleKind.START, Offset(geom.tipXPx, anchor.centerY))
        } else {
            null
        }
    }
    val endHit = resolved.endAnchor?.let { anchor ->
        val geom = computeWaterdropGeometry(anchor, SelectionHandleKind.END, handleRadiusPx)
        val dx = touchXPx - geom.centerXPx
        val dy = touchYPx - geom.centerYPx
        val distSq = dx * dx + dy * dy
        if (distSq <= maxDistSq) {
            distSq to WaterdropHandleHit(SelectionHandleKind.END, Offset(geom.tipXPx, anchor.centerY))
        } else {
            null
        }
    }

    return when {
        startHit != null && endHit != null -> if (startHit.first <= endHit.first) startHit.second else endHit.second
        startHit != null -> startHit.second
        endHit != null -> endHit.second
        else -> null
    }
}

fun hitTestWaterdropHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    handleRadiusPx: Float,
    hitPaddingPx: Float,
): SelectionHandleKind? = hitTestWaterdropHandleTarget(
    touchXPx = touchXPx,
    touchYPx = touchYPx,
    overlay = overlay,
    viewportController = viewportController,
    handleRadiusPx = handleRadiusPx,
    hitPaddingPx = hitPaddingPx,
)?.kind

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
        topLeftKnobCenter = viewportController.knobCenter(activeTwipBounds.x, activeTwipBounds.y),
        autoFillKnobCenter = viewportController.knobCenter(activeTwipBounds.right, activeTwipBounds.bottom),
    )
}

/** Screen position of a drag knob; far off screen while its point is scrolled under frozen panes. */
private fun ViewportController.knobCenter(x: Twip, y: Twip): Offset {
    if (currentSnapshot().isUnderFrozenPanes(x, y)) return Offset(-OFF_SCREEN_PX, -OFF_SCREEN_PX)
    val (screenX, screenY) = documentTwipPointToScreenPx(x, y)
    return Offset(screenX, screenY)
}

private const val OFF_SCREEN_PX = 100_000f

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
 * Translates any handle drag finger position so the engine starts at the exact [anchorCenter]
 * (Calc AutoFill/range knob, graphic `SdrHdl` center, or text selection edge anchor) and tracks
 * 1:1 finger deltas without an initial jump from touch-slop or bulb offset.
 */
fun computeAnchoredHandleDragPoint(
    anchorCenter: Offset,
    downPosition: Offset,
    currentPosition: Offset,
): Offset = Offset(
    x = (anchorCenter.x + (currentPosition.x - downPosition.x)).coerceAtLeast(0f),
    y = (anchorCenter.y + (currentPosition.y - downPosition.y)).coerceAtLeast(0f),
)

/**
 * Translates a Calc handle drag finger position so the engine always receives `DOWN` on the exact
 * [knobCenter] (needed for Calc AutoFill hit detection) and continuous 1:1 deltas from there.
 */
fun computeCalcHandleDragPoint(
    knobCenter: Offset,
    downPosition: Offset,
    currentPosition: Offset,
): Offset = computeAnchoredHandleDragPoint(knobCenter, downPosition, currentPosition)

/**
 * Resolves screen-space coordinates for a selected graphic/shape/OLE's real LibreOffice handles.
 *
 * When LibreOffice 26.2 supplies exact `SdrHdl` positions via `LOK_CALLBACK_GRAPHIC_SELECTION`
 * JSON, only the handles present in the engine's `SdrHdlList` are emitted (for instance, rotated
 * shapes use their rotated coordinates and Writer images in rotate mode expose only the 4 corners).
 * Legacy payloads without handle JSON fall back to the 8 bounding-box corners and edge midpoints.
 *
 * Rotation uses LibreOffice's native `.uno:ToggleObjectRotateMode` (`SdrDragMode::Rotate`), where
 * dragging any corner handle rotates around [ResolvedGraphicHandles.rotationPivot]; no synthetic
 * top-stem handle is emitted because LibreOffice has no handle above the bounding box.
 */
fun resolveGraphicHandles(
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
): ResolvedGraphicHandles? {
    val graphic = overlay.graphicSelection ?: return null
    if (graphic.bounds.isEmpty) return null
    val rect = viewportController.documentTwipRectToScreenRect(graphic.bounds)
    if (rect.width <= 0f || rect.height <= 0f) return null

    val knobs = if (graphic.handles.isNotEmpty()) {
        buildMap(graphic.handles.size) {
            for ((role, point) in graphic.handles) {
                put(role.toSelectionHandleKind(), viewportController.knobCenter(point.x, point.y))
            }
        }
    } else {
        mapOf(
            SelectionHandleKind.GRAPHIC_NW to Offset(rect.left, rect.top),
            SelectionHandleKind.GRAPHIC_N to Offset(rect.centerX, rect.top),
            SelectionHandleKind.GRAPHIC_NE to Offset(rect.right, rect.top),
            SelectionHandleKind.GRAPHIC_E to Offset(rect.right, rect.centerY),
            SelectionHandleKind.GRAPHIC_SE to Offset(rect.right, rect.bottom),
            SelectionHandleKind.GRAPHIC_S to Offset(rect.centerX, rect.bottom),
            SelectionHandleKind.GRAPHIC_SW to Offset(rect.left, rect.bottom),
            SelectionHandleKind.GRAPHIC_W to Offset(rect.left, rect.centerY),
        )
    }

    val pivot = when {
        graphic.rotationPivot != null -> {
            val (px, py) = viewportController.documentTwipPointToScreenPx(
                graphic.rotationPivot!!.x,
                graphic.rotationPivot!!.y,
            )
            Offset(px, py)
        }
        graphic.isRotateMode -> Offset(rect.centerX, rect.centerY)
        else -> null
    }

    return ResolvedGraphicHandles(
        bounds = rect,
        knobs = knobs,
        rotationAngleDegrees = graphic.rotationAngleHundredths / 100f,
        isRotateMode = graphic.isRotateMode,
        rotationPivot = pivot,
    )
}

/**
 * The frame [bounds] gets when [handle] is dropped at [point]: the sides the handle is on follow it, also
 * past the opposite side. `null` for handles that do not resize. The engine may still keep the
 * proportions of a picture.
 */
fun previewResizedBounds(bounds: ScreenRectPx, handle: SelectionHandleKind, point: Offset): ScreenRectPx? {
    var (left, top, right, bottom) = bounds
    when (handle) {
        SelectionHandleKind.GRAPHIC_NW, SelectionHandleKind.GRAPHIC_W, SelectionHandleKind.GRAPHIC_SW -> left = point.x
        SelectionHandleKind.GRAPHIC_NE, SelectionHandleKind.GRAPHIC_E, SelectionHandleKind.GRAPHIC_SE -> right = point.x
        SelectionHandleKind.GRAPHIC_N, SelectionHandleKind.GRAPHIC_S -> Unit
        else -> return null
    }
    when (handle) {
        SelectionHandleKind.GRAPHIC_NW, SelectionHandleKind.GRAPHIC_N, SelectionHandleKind.GRAPHIC_NE -> top = point.y
        SelectionHandleKind.GRAPHIC_SW, SelectionHandleKind.GRAPHIC_S, SelectionHandleKind.GRAPHIC_SE -> bottom = point.y
        else -> Unit
    }
    return ScreenRectPx(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))
}

private fun GraphicHandleRole.toSelectionHandleKind(): SelectionHandleKind = when (this) {
    GraphicHandleRole.NW -> SelectionHandleKind.GRAPHIC_NW
    GraphicHandleRole.N -> SelectionHandleKind.GRAPHIC_N
    GraphicHandleRole.NE -> SelectionHandleKind.GRAPHIC_NE
    GraphicHandleRole.E -> SelectionHandleKind.GRAPHIC_E
    GraphicHandleRole.SE -> SelectionHandleKind.GRAPHIC_SE
    GraphicHandleRole.S -> SelectionHandleKind.GRAPHIC_S
    GraphicHandleRole.SW -> SelectionHandleKind.GRAPHIC_SW
    GraphicHandleRole.W -> SelectionHandleKind.GRAPHIC_W
}

/**
 * Hit-tests the active resize/rotate/shear handles of a [GraphicSelectionState],
 * returning both the winning handle kind and its exact screen-space center.
 */
fun hitTestGraphicHandleTarget(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    hitRadiusPx: Float,
): GraphicHandleHit? {
    val resolved = resolveGraphicHandles(overlay, viewportController) ?: return null
    val maxDistSq = hitRadiusPx * hitRadiusPx
    var bestHit: GraphicHandleHit? = null
    var bestDistSq = Float.MAX_VALUE
    for ((kind, center) in resolved.knobs) {
        val dx = touchXPx - center.x
        val dy = touchYPx - center.y
        val distSq = dx * dx + dy * dy
        if (distSq <= maxDistSq && distSq < bestDistSq) {
            bestDistSq = distSq
            bestHit = GraphicHandleHit(kind, center)
        }
    }
    return bestHit
}

/**
 * Hit-tests the active resize/rotate/shear handles of a [GraphicSelectionState].
 */
fun hitTestGraphicHandle(
    touchXPx: Float,
    touchYPx: Float,
    overlay: SelectionOverlayState,
    viewportController: ViewportController,
    hitRadiusPx: Float,
): SelectionHandleKind? = hitTestGraphicHandleTarget(
    touchXPx = touchXPx,
    touchYPx = touchYPx,
    overlay = overlay,
    viewportController = viewportController,
    hitRadiusPx = hitRadiusPx,
)?.kind
