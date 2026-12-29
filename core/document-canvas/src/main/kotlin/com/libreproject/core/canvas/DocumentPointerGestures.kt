package com.libreproject.core.canvas

import android.content.Context
import android.view.ViewConfiguration
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Pure decision outcome while waiting for or dragging a single-finger long-press (#27, G20). */
internal enum class LongPressDragStepDecision {
    CONTINUE,
    END_LIFTED,
    CANCEL_ABORTED,
}

/**
 * Pure multi-touch-safe decision rule for an active long-press drag (#27):
 * - Putting a second finger down (pinch zoom) or an already-consumed event immediately cancels the drag.
 * - Lifting the tracked finger cleanly ends the drag.
 */
internal fun evaluateActiveLongPressDragStep(
    pointerPresent: Boolean,
    pointerPressed: Boolean,
    activePointerCount: Int,
    eventConsumed: Boolean,
): LongPressDragStepDecision = when {
    !pointerPresent || eventConsumed || activePointerCount > 1 -> LongPressDragStepDecision.CANCEL_ABORTED
    !pointerPressed -> LongPressDragStepDecision.END_LIFTED
    else -> LongPressDragStepDecision.CONTINUE
}

/**
 * Pure multi-touch-safe rule while waiting for a single finger to hold past `longPressTimeoutMillis` (#27).
 * Returns `false` as soon as the finger lifts, moves beyond [touchSlopPx], is consumed, or a second finger lands.
 */
internal fun canContinueLongPressWait(
    downPosition: Offset,
    currentPosition: Offset,
    touchSlopPx: Float,
    pointerPressed: Boolean,
    activePointerCount: Int,
    eventConsumed: Boolean,
): Boolean = pointerPressed &&
    !eventConsumed &&
    activePointerCount == 1 &&
    (currentPosition - downPosition).getDistance() <= touchSlopPx

/** What a gesture on the document asks the screen to do. Read on every call, so never a stale lambda. */
internal interface DocumentGestureCallbacks {
    fun onZoomChanged(zoomMilli: Int)
    fun onTap(xTwip: Twip, yTwip: Twip)
    fun onDoubleTap(xTwip: Twip, yTwip: Twip)
    fun onLongPressDrag(phase: LongPressDragPhase, xTwip: Twip, yTwip: Twip)

    /** The primary mouse button; [modifiers] are the VCL bits of the keys held at the press. */
    fun onMouse(action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip, clickCount: Int, modifiers: Int)
    fun onSecondaryContextClick(screenXPx: Float, screenYPx: Float, xTwip: Twip, yTwip: Twip)

    /**
     * A click on a cell while a formula waits for an address. `true` when it was taken for that: the
     * engine does not see it, and the formula keeps the focus.
     */
    fun onPickCell(xTwip: Twip, yTwip: Twip): Boolean
}

/**
 * Touch, mouse and wheel handling of one session's canvas. [viewport], [session] and
 * [selectionOverlay] return the current value, as a gesture outlives recompositions.
 */
internal class DocumentPointerGestures(
    private val context: Context,
    private val scope: CoroutineScope,
    private val flingState: ViewportFlingState,
    private val tileScheduler: TileRenderScheduler,
    private val inputSequencer: CanvasInputSequencer,
    private val inputHostView: LibreInputHostView,
    private val hapticFeedback: HapticFeedback,
    private val viewport: () -> ViewportController,
    private val session: () -> DocumentSession,
    private val selectionOverlay: () -> SelectionOverlayState,
    /** Where to press for a press at a point of the document, `null` for nowhere; see [CalcCellButtons]. */
    private val pressPoint: (Twip, Twip) -> Pair<Twip, Twip>?,
    private val callbacks: DocumentGestureCallbacks,
    private val onUserViewportInteraction: () -> Unit = {},
) {
    private val tapHistory = TapHistoryTracker()
    private val mouseClicks = MouseClickCounter()
    private var mouseDrag: MouseDrag? = null
    private var edgeScroll: Job? = null
    private var touchLongPressEdgeScroll: Job? = null

    var hoverIcon by mutableStateOf(PointerIcon.Default)
        private set

    suspend fun PointerInputScope.stopFlingOnTouch() {
        // Outermost, Initial pass: a finger landing stops an inertial glide before any
        // detector sees the touch, and that touch is remembered so it is not also a tap.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            flingState.stopForDown(down.uptimeMillis)
        }
    }

    /** Wheel, right-click and the hover icon. */
    suspend fun PointerInputScope.handleMouse() {
        val wheelConfig = ViewConfiguration.get(context)
        val wheelZoom = PinchZoomAccumulator()
        var wheelZoomEnd: Job? = null
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                when (event.type) {
                    PointerEventType.Scroll -> {
                        val change = event.changes.firstOrNull { !it.isConsumed } ?: continue
                        change.consume()
                        flingState.cancel()
                        val controller = viewport()
                        if (!event.keyboardModifiers.isCtrlPressed) {
                            val pan = WheelInput.panDelta(
                                scroll = change.scrollDelta,
                                isShiftPressed = event.keyboardModifiers.isShiftPressed,
                                horizontalFactorPx = wheelConfig.scaledHorizontalScrollFactor,
                                verticalFactorPx = wheelConfig.scaledVerticalScrollFactor,
                            )
                            controller.panBy(pan.x, pan.y)
                            extendMouseDrag()
                            continue
                        }
                        // Like a pinch: scale the tiles on screen, request sharp ones once it stops.
                        tileScheduler.beginZoomGesture()
                        wheelZoom.apply(
                            frameFactor = WheelInput.zoomFactor(change.scrollDelta.y),
                            currentZoomMilli = controller.currentSnapshot().zoomMilli,
                        ) { factor -> controller.zoomAt(factor, change.position.x, change.position.y).zoomMilli }
                        extendMouseDrag()
                        wheelZoomEnd?.cancel()
                        wheelZoomEnd = scope.launch {
                            delay(WheelInput.ZOOM_SETTLE_MS)
                            wheelZoom.reset()
                            tileScheduler.endZoomGesture()
                            callbacks.onZoomChanged(viewport().currentSnapshot().zoomMilli)
                        }
                    }
                    PointerEventType.Press -> {
                        if (event.buttons.isSecondaryPressed) {
                            val change = event.changes.firstOrNull()
                            if (change != null) {
                                val pos = change.position
                                change.consume()
                                val (tx, ty) = pressPointAt(pos) ?: continue
                                inputSequencer.submitPress { callbacks.onSecondaryContextClick(pos.x, pos.y, tx, ty) }
                            }
                        }
                    }
                    PointerEventType.Enter,
                    PointerEventType.Move -> {
                        val pos = event.changes.firstOrNull()?.position
                        if (pos != null) {
                            val (tx, ty) = viewport().screenPointToDocumentTwips(pos.x, pos.y)
                            val graphicBounds = selectionOverlay().graphicSelection?.bounds
                            val overGraphic = graphicBounds != null &&
                                !graphicBounds.isEmpty &&
                                tx.value in graphicBounds.x.value..graphicBounds.right.value &&
                                ty.value in graphicBounds.y.value..graphicBounds.bottom.value
                            hoverIcon = when {
                                overGraphic -> PointerIcon.Hand
                                session().family == DocumentFamily.CALC -> PointerIcon.Crosshair
                                session().family == DocumentFamily.WRITER -> PointerIcon.Text
                                else -> PointerIcon.Default
                            }
                        }
                    }
                    PointerEventType.Exit -> {
                        hoverIcon = PointerIcon.Default
                    }
                    else -> Unit
                }
            }
        }
    }

    suspend fun PointerInputScope.handlePanAndZoom() {
        // Pinch-zoom and pan run purely on ViewportController / Draw-Phase Canvas without pushing
        // per-frame zoomPercent updates into Compose UiState; notify onZoomChanged once settled.
        // A one-finger pan that lifts while moving keeps gliding (ViewportFling); during a pinch the
        // scheduler holds exact-zoom tile requests and the canvas scales cached tiles until it settles.
        val decay = splineBasedDecay<Offset>(this)
        val minFlingPx = ViewportFling.MIN_FLING_VELOCITY_DP_PER_S.dp.toPx()
        val maxFlingPx = viewConfiguration.maximumFlingVelocity
        awaitEachGesture {
            var zoomAccum = 1f
            var panAccum = Offset.Zero
            var pastTouchSlop = false
            var zoomChangedDuringGesture = false
            var multiTouch = false
            var endedByLift = false
            val touchSlop = viewConfiguration.touchSlop
            val velocityTracker = VelocityTracker()
            val pinchZoom = PinchZoomAccumulator()

            val firstDown = awaitFirstDown(requireUnconsumed = false)
            // A right-click opens the context menu; dragging with it must not scroll the page.
            if (currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            velocityTracker.addPointerInputChange(firstDown)
            try {
                do {
                    val event = awaitPointerEvent()
                    val canceled = event.changes.any { it.isConsumed }
                    if (event.changes.count { it.pressed } > 1) multiTouch = true
                    event.changes.firstOrNull { it.id == firstDown.id }?.let { velocityTracker.addPointerInputChange(it) }
                    if (!canceled) {
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (!pastTouchSlop) {
                            zoomAccum *= zoomChange
                            panAccum += panChange
                            val centroidSize = event.calculateCentroidSize(useCurrent = false)
                            val zoomMotion = abs(1f - zoomAccum) * centroidSize
                            val panMotion = panAccum.getDistance()
                            if (zoomMotion > touchSlop || panMotion > touchSlop) {
                                pastTouchSlop = true
                                tapHistory.reset()
                            }
                        }
                        if (pastTouchSlop) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (zoomChange != 1f && centroid != Offset.Unspecified) {
                                tileScheduler.beginZoomGesture()
                                val controller = viewport()
                                val zoomed = pinchZoom.apply(
                                    frameFactor = zoomChange,
                                    currentZoomMilli = controller.currentSnapshot().zoomMilli,
                                ) { factor -> controller.zoomAt(factor, centroid.x, centroid.y).zoomMilli }
                                if (zoomed) zoomChangedDuringGesture = true
                            }
                            if (panChange != Offset.Zero) {
                                onUserViewportInteraction()
                                viewport().panBy(panChange.x, panChange.y)
                            }
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    }
                    endedByLift = !canceled && event.changes.none { it.pressed }
                } while (!canceled && event.changes.any { it.pressed })
            } finally {
                // Also when the gesture is cancelled midway: never leave tile requests on hold.
                tileScheduler.endZoomGesture()
            }

            if (zoomChangedDuringGesture) {
                callbacks.onZoomChanged(viewport().currentSnapshot().zoomMilli)
            }
            val fling = if (endedByLift && pastTouchSlop) {
                ViewportFling.flingVelocity(
                    velocity = velocityTracker.calculateVelocity(),
                    minPxPerS = minFlingPx,
                    maxPxPerS = maxFlingPx,
                    multiTouch = multiTouch,
                    zoomed = zoomChangedDuringGesture,
                )
            } else {
                null
            }
            if (fling != null) {
                flingState.cancel()
                flingState.job = scope.launch {
                    ViewportFling.run({ viewport() }, fling, decay)
                }
            }
        }
    }

    suspend fun PointerInputScope.handleTaps() {
        // Fire single-tap immediately on finger-up (0ms delay instead of Compose's ~300ms
        // doubleTapTimeout wait), while still recognizing rapid double-taps cleanly.
        val doubleTapSlopPx = 48.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // The Main pass reaches this inner detector before the right-click handler above
            // consumes the press, so check the button itself: a right-click is never also a tap
            // (which would move the cursor and close the context menu it just opened).
            if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            // This touch only stopped an inertial glide: not a tap on the document.
            if (flingState.isFlingStoppingDown(down.uptimeMillis)) return@awaitEachGesture
            var exceededSlop = false
            var multiTouch = false
            var upEventPos = down.position
            var upTimeMs = down.uptimeMillis
            var liftedCleanly = false

            while (true) {
                val event = awaitPointerEvent()
                if (event.changes.size > 1) {
                    multiTouch = true
                    tapHistory.reset()
                }
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) {
                    exceededSlop = true
                    break
                }
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                    exceededSlop = true
                }
                if (change.changedToUp()) {
                    upEventPos = change.position
                    upTimeMs = change.uptimeMillis
                    liftedCleanly = !exceededSlop && !multiTouch
                    break
                }
            }
            if (!liftedCleanly) return@awaitEachGesture
            if (pickCell(upEventPos)) {
                tapHistory.reset()
                return@awaitEachGesture
            }

            val isDoubleTap = isDoubleTapMatch(
                previousTimeMs = tapHistory.lastTapTimeMs,
                previousX = tapHistory.lastTapX,
                previousY = tapHistory.lastTapY,
                currentTimeMs = upTimeMs,
                currentX = upEventPos.x,
                currentY = upEventPos.y,
                minIntervalMs = viewConfiguration.doubleTapMinTimeMillis,
                maxIntervalMs = viewConfiguration.doubleTapTimeoutMillis,
                maxDistancePx = doubleTapSlopPx,
            )

            val (tx, ty) = viewport().screenPointToDocumentTwips(upEventPos.x, upEventPos.y)
            if (isDoubleTap) {
                tapHistory.reset()
                val graphicBounds = selectionOverlay().graphicSelection?.bounds
                val hitGraphicOrOle = graphicBounds != null &&
                    !graphicBounds.isEmpty &&
                    tx.value in graphicBounds.x.value..graphicBounds.right.value &&
                    ty.value in graphicBounds.y.value..graphicBounds.bottom.value
                // In Calc a double tap edits the cell, as a double click does on a desktop.
                val opensForEditing = hitGraphicOrOle || session().family == DocumentFamily.CALC
                if (opensForEditing && !session().isReadOnly) {
                    inputSequencer.submitPress { callbacks.onDoubleTap(tx, ty) }
                    inputHostView.requestFocusAndShowIme()
                } else {
                    val currentZoom = viewport().currentSnapshot().zoomMilli
                    val targetFactor = if (currentZoom < 1500) 1.6f else 0.625f
                    val updated = viewport().zoomAt(targetFactor, upEventPos.x, upEventPos.y)
                    callbacks.onZoomChanged(updated.zoomMilli)
                }
            } else {
                tapHistory.record(upTimeMs, upEventPos.x, upEventPos.y)
                // Before the tap moves the cell cursor.
                val opensKeyboard = opensKeyboard(tx, ty)
                pressPoint(tx, ty)?.let { (pressX, pressY) ->
                    inputSequencer.submitPress { callbacks.onTap(pressX, pressY) }
                }
                focusDocument(opensKeyboard)
            }
        }
    }

    // Inside pan/zoom and the tap detector, so it sees moves before them: once the long press
    // fired, it consumes the drag and both of those give the gesture up.
    // This is detectDragGesturesAfterLongPress, except that it leaves alone a touch whose down
    // a selection, cell or shape handle (or a Calc header) already consumed. Its timeout fires
    // without any new event, so a handle held still would also long-press the document under
    // it: a word selection in Writer, and in Calc a mouse press released on the first move,
    // which cuts the AutoFill or range drag short.
    suspend fun PointerInputScope.handleLongPressDrag() {
        val touchSlop = viewConfiguration.touchSlop
        val longPressTimeoutMs = viewConfiguration.longPressTimeoutMillis
        val edgePx = TOUCH_EDGE_SCROLL_DP.dp.toPx()
        val scrollPxPerS = MouseSelection.SCROLL_DP_PER_S.dp.toPx()
        var lastPoint = Offset.Zero
        var pressOrigin = Offset.Zero
        var activeTouchDrag = false

        fun sendLongPress(phase: LongPressDragPhase, point: Offset) {
            if (phase == LongPressDragPhase.START) {
                // Without a start, what follows is ignored.
                val (tx, ty) = pressPointAt(point) ?: return
                inputSequencer.submitPress { callbacks.onLongPressDrag(phase, tx, ty) }
            } else {
                val (tx, ty) = viewport().screenPointToDocumentTwips(point.x, point.y)
                inputSequencer.submit { callbacks.onLongPressDrag(phase, tx, ty) }
            }
        }

        fun updateTouchEdgeScroll() {
            fun velocity(): Offset {
                if (!activeTouchDrag) return Offset.Zero
                return MouseSelection.scrollVelocity(
                    viewport = viewport().currentSnapshot(),
                    press = pressOrigin,
                    point = lastPoint,
                    edgePx = edgePx,
                    slopPx = touchSlop,
                    pxPerS = scrollPxPerS,
                )
            }
            if (velocity() == Offset.Zero || touchLongPressEdgeScroll?.isActive == true) return
            touchLongPressEdgeScroll = scope.launch {
                var lastFrameNanos = withFrameNanos { it }
                while (activeTouchDrag) {
                    val frameNanos = withFrameNanos { it }
                    val seconds = ((frameNanos - lastFrameNanos) / 1e9f).coerceAtMost(MAX_SCROLL_STEP_S)
                    lastFrameNanos = frameNanos
                    val step = velocity() * seconds
                    if (step == Offset.Zero) break
                    val vp = viewport()
                    val before = vp.currentSnapshot()
                    if (vp.panBy(step.x, step.y) == before) break
                    sendLongPress(LongPressDragPhase.MOVE, lastPoint)
                }
            }
        }

        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            val longPress = awaitSingleFingerLongPress(down, touchSlop, longPressTimeoutMs) ?: return@awaitEachGesture
            tapHistory.reset()
            pressOrigin = longPress.position
            lastPoint = longPress.position
            activeTouchDrag = true
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            sendLongPress(LongPressDragPhase.START, lastPoint)
            inputHostView.showMagnifier(lastPoint.x, lastPoint.y)
            var lifted = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == longPress.id }
                    val decision = evaluateActiveLongPressDragStep(
                        pointerPresent = change != null,
                        pointerPressed = change?.pressed == true,
                        activePointerCount = event.changes.count { it.pressed },
                        eventConsumed = change?.isConsumed == true,
                    )
                    when (decision) {
                        LongPressDragStepDecision.CANCEL_ABORTED -> {
                            lifted = false
                            break
                        }
                        LongPressDragStepDecision.END_LIFTED -> {
                            change?.consume()
                            lastPoint = change?.position ?: lastPoint
                            lifted = true
                            break
                        }
                        LongPressDragStepDecision.CONTINUE -> {
                            if (change != null) {
                                lastPoint = change.position
                                change.consume()
                                sendLongPress(LongPressDragPhase.MOVE, lastPoint)
                                inputHostView.showMagnifier(lastPoint.x, lastPoint.y)
                                updateTouchEdgeScroll()
                            }
                        }
                    }
                }
            } finally {
                // Lifted: END. Second finger down for pinch, taken over, or cancelled: CANCEL (#27).
                activeTouchDrag = false
                touchLongPressEdgeScroll?.cancel()
                touchLongPressEdgeScroll = null
                inputHostView.dismissMagnifier()
                sendLongPress(if (lifted) LongPressDragPhase.END else LongPressDragPhase.CANCEL, lastPoint)
            }
        }
    }

    /**
     * Waits for [longPressTimeoutMs] while a single finger stays within [touchSlopPx]. Cancels
     * immediately if a second finger touches down (pinch zoom) so long-press never fires mid-pinch (#27).
     */
    private suspend fun AwaitPointerEventScope.awaitSingleFingerLongPress(
        down: PointerInputChange,
        touchSlopPx: Float,
        longPressTimeoutMs: Long,
    ): PointerInputChange? {
        var latest = down
        var cancelled = false
        withTimeoutOrNull(longPressTimeoutMs) {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id }
                if (change == null) {
                    cancelled = true
                    break
                }
                latest = change
                if (!canContinueLongPressWait(
                        downPosition = down.position,
                        currentPosition = change.position,
                        touchSlopPx = touchSlopPx,
                        pointerPressed = change.pressed,
                        activePointerCount = event.changes.count { it.pressed },
                        eventConsumed = change.isConsumed,
                    )
                ) {
                    cancelled = true
                    break
                }
            }
        }
        return if (cancelled) null else latest
    }

    /**
     * The primary button of a mouse or trackpad: clicks and selection drags. Innermost, and it
     * consumes the press and everything after it but the wheel, so the touch detectors above never
     * take a mouse press for a tap, a pan or a long press.
     */
    suspend fun PointerInputScope.handleMouseSelection() {
        val slopPx = MouseSelection.DRAG_SLOP_DP.dp.toPx()
        val multiClickSlopPx = viewConfiguration.touchSlop
        val edgePx = MouseSelection.SCROLL_EDGE_DP.dp.toPx()
        val scrollPxPerS = MouseSelection.SCROLL_DP_PER_S.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val buttons = currentEvent.buttons
            if (down.isConsumed ||
                !MouseSelection.isSupported(session()) ||
                !MouseSelection.isPrimaryPress(down.type, buttons.isPrimaryPressed, buttons.isSecondaryPressed)
            ) {
                return@awaitEachGesture
            }
            down.consume()
            tapHistory.reset()
            val keys = currentEvent.keyboardModifiers
            // Kept until the release: the engine stays in its add or extend mode when they change midway.
            val modifiers = LokKeyMapping.computeVclModifiers(keys.isShiftPressed, keys.isCtrlPressed, alt = false)
            val clicks = mouseClicks.press(
                timeMs = down.uptimeMillis,
                position = down.position,
                timeoutMs = viewConfiguration.doubleTapTimeoutMillis,
                slopPx = multiClickSlopPx,
            )
            val pointed = viewport().screenPointToDocumentTwips(down.position.x, down.position.y)
            val press = pressPoint(pointed.first, pointed.second) ?: return@awaitEachGesture
            // Now, as the wheel may scroll the page before the drag begins.
            val movedBy = press.first.value - pointed.first.value to press.second.value - pointed.second.value
            var clicked = false
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type == PointerEventType.Scroll) continue
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    // A Calc knob on top took the drag, or the system cancelled the gesture.
                    if (change.isConsumed) break
                    change.consume()
                    val released = !change.pressed || !event.buttons.isPrimaryPressed
                    if (mouseDrag == null) {
                        if (released) {
                            clicked = true
                            break
                        }
                        if ((change.position - down.position).getDistance() <= slopPx) continue
                        startMouseDrag(down.position, press, movedBy, clicks, modifiers)
                    }
                    mouseDrag?.point = change.position
                    extendMouseDrag()
                    if (released) break
                    updateEdgeScroll(edgePx, slopPx, scrollPxPerS)
                }
            } finally {
                // Also when cancelled midway: the engine must see the release, or it loses the next click.
                edgeScroll?.cancel()
                edgeScroll = null
                mouseDrag?.let { sendMouse(LokEngineGateway.TouchAction.UP, it.lastSent, it.clickCount, modifiers) }
                mouseDrag = null
            }
            // A press that only stopped an inertial glide is not a click either.
            if (clicked && !flingState.isFlingStoppingDown(down.uptimeMillis) && !pickCell(down.position)) {
                val clickCount = MouseSelection.clickCount(clicks, session())
                val opensKeyboard = clickCount > 1 || opensKeyboard(press.first, press.second)
                sendMouse(LokEngineGateway.TouchAction.DOWN, press, clickCount, modifiers)
                sendMouse(LokEngineGateway.TouchAction.UP, press, clickCount, modifiers)
                focusDocument(opensKeyboard)
            }
        }
    }

    private fun pickCell(position: Offset): Boolean {
        val (tx, ty) = viewport().screenPointToDocumentTwips(position.x, position.y)
        return callbacks.onPickCell(tx, ty)
    }

    private fun pressPointAt(position: Offset): Pair<Twip, Twip>? {
        val (tx, ty) = viewport().screenPointToDocumentTwips(position.x, position.y)
        return pressPoint(tx, ty)
    }

    private fun opensKeyboard(xTwip: Twip, yTwip: Twip): Boolean =
        tapOpensKeyboard(session().family, selectionOverlay(), inputHostView.isKeyboardOpen, xTwip, yTwip)

    /** A document that takes no typing needs the focus too, for its shortcuts. */
    private fun focusDocument(opensKeyboard: Boolean) {
        if (opensKeyboard && !session().isReadOnly) {
            inputHostView.requestFocusAndShowIme()
        } else {
            inputHostView.restoreFocusWithoutIme()
        }
    }

    private fun startMouseDrag(
        pressPoint: Offset,
        press: Pair<Twip, Twip>,
        pressMovedBy: Pair<Long, Long>,
        clicks: Int,
        modifiers: Int,
    ) {
        mouseClicks.reset()
        val clickCount = MouseSelection.dragClickCount(clicks, session())
        if (clickCount == 1 && modifiers == 0 &&
            MouseSelection.startsInsideSelection(selectionOverlay(), press.first, press.second)
        ) {
            sendMouse(LokEngineGateway.TouchAction.DOWN, press, clickCount, modifiers)
            sendMouse(LokEngineGateway.TouchAction.UP, press, clickCount, modifiers)
        }
        mouseDrag = MouseDrag(pressPoint, clickCount, modifiers, pressMovedBy, lastSent = press)
        sendMouse(LokEngineGateway.TouchAction.DOWN, press, clickCount, modifiers)
        // The keyboard would take half the page away under the drag.
        inputHostView.restoreFocusWithoutIme()
    }

    /** Moves the end of a running mouse drag to what is under the pointer now, also after a scroll. */
    private fun extendMouseDrag() {
        val drag = mouseDrag ?: return
        val viewport = viewport()
        val point = MouseSelection.clamp(
            drag.point,
            MouseSelection.contentBounds(viewport.currentSnapshot(), drag.pressPoint),
        )
        val pointed = viewport.screenPointToDocumentTwips(point.x, point.y)
        // A shape goes as far as the engine sees the pointer go; a range of cells ends at the pointer.
        val target = if (selectionOverlay().graphicSelection == null) {
            pointed
        } else {
            Twip(pointed.first.value + drag.pressMovedBy.first) to Twip(pointed.second.value + drag.pressMovedBy.second)
        }
        if (target == drag.lastSent) return
        drag.lastSent = target
        sendMouse(LokEngineGateway.TouchAction.MOVE, target, drag.clickCount, drag.modifiers)
    }

    /** The engine does not scroll at the edge by itself: it only knows the point it is given. */
    private fun updateEdgeScroll(edgePx: Float, slopPx: Float, pxPerS: Float) {
        fun velocity(): Offset {
            val drag = mouseDrag ?: return Offset.Zero
            return MouseSelection.scrollVelocity(
                viewport = viewport().currentSnapshot(),
                press = drag.pressPoint,
                point = drag.point,
                edgePx = edgePx,
                slopPx = slopPx,
                pxPerS = pxPerS,
            )
        }
        if (velocity() == Offset.Zero || edgeScroll?.isActive == true) return
        edgeScroll = scope.launch {
            var lastFrameNanos = withFrameNanos { it }
            while (true) {
                val frameNanos = withFrameNanos { it }
                val seconds = ((frameNanos - lastFrameNanos) / 1e9f).coerceAtMost(MAX_SCROLL_STEP_S)
                lastFrameNanos = frameNanos
                val step = velocity() * seconds
                if (step == Offset.Zero) break
                val viewport = viewport()
                val before = viewport.currentSnapshot()
                if (viewport.panBy(step.x, step.y) == before) break
                extendMouseDrag()
            }
        }
    }

    private fun sendMouse(
        action: LokEngineGateway.TouchAction,
        point: Pair<Twip, Twip>,
        clickCount: Int,
        modifiers: Int,
    ) {
        val send = { callbacks.onMouse(action, point.first, point.second, clickCount, modifiers) }
        if (action == LokEngineGateway.TouchAction.DOWN) inputSequencer.submitPress(send) else inputSequencer.submit(send)
    }

    /**
     * A mouse drag in progress: [point] is where the pointer is, [lastSent] the last point the engine
     * got, [pressMovedBy] how far (twips) the engine got the press from where it was made.
     */
    private class MouseDrag(
        val pressPoint: Offset,
        val clickCount: Int,
        val modifiers: Int,
        val pressMovedBy: Pair<Long, Long>,
        var lastSent: Pair<Twip, Twip>,
    ) {
        var point: Offset = pressPoint
    }

    private companion object {
        /** A frame that comes late must not make the page jump. */
        const val MAX_SCROLL_STEP_S = 0.05f

        /** Finger-sized edge strip for touch long-press selection auto-scroll (G14). */
        const val TOUCH_EDGE_SCROLL_DP = 36f
    }
}

/**
 * Attaches [gestures], restarted for another session [key]. The order matters: a later (inner)
 * detector sees an event of the Main pass before an earlier one and may consume it.
 */
internal fun Modifier.documentPointerGestures(key: Any, gestures: DocumentPointerGestures): Modifier = this
    .pointerInput(key) { with(gestures) { stopFlingOnTouch() } }
    .pointerInput(key) { with(gestures) { handleMouse() } }
    .pointerInput(key) { with(gestures) { handlePanAndZoom() } }
    .pointerInput(key) { with(gestures) { handleTaps() } }
    .pointerInput(key) { with(gestures) { handleLongPressDrag() } }
    .pointerInput(key) { with(gestures) { handleMouseSelection() } }
