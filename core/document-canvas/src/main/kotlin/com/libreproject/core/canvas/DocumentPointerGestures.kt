package com.libreproject.core.canvas

import android.content.Context
import android.view.ViewConfiguration
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.dp
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/** What a gesture on the document asks the screen to do. Read on every call, so never a stale lambda. */
internal interface DocumentGestureCallbacks {
    fun onZoomChanged(zoomMilli: Int)
    fun onTap(xTwip: Twip, yTwip: Twip)
    fun onDoubleTap(xTwip: Twip, yTwip: Twip)
    fun onLongPressDrag(phase: LongPressDragPhase, xTwip: Twip, yTwip: Twip)
    fun onSecondaryContextClick(screenXPx: Float, screenYPx: Float, xTwip: Twip, yTwip: Twip)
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
    private val callbacks: DocumentGestureCallbacks,
) {
    private val tapHistory = TapHistoryTracker()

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
                            continue
                        }
                        // Like a pinch: scale the tiles on screen, request sharp ones once it stops.
                        tileScheduler.beginZoomGesture()
                        wheelZoom.apply(
                            frameFactor = WheelInput.zoomFactor(change.scrollDelta.y),
                            currentZoomMilli = controller.currentSnapshot().zoomMilli,
                        ) { factor -> controller.zoomAt(factor, change.position.x, change.position.y).zoomMilli }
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
                                val (tx, ty) = viewport().screenPointToDocumentTwips(pos.x, pos.y)
                                change.consume()
                                inputSequencer.submit { callbacks.onSecondaryContextClick(pos.x, pos.y, tx, ty) }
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
                    inputSequencer.submit { callbacks.onDoubleTap(tx, ty) }
                    inputHostView.requestFocusAndShowIme()
                } else {
                    val currentZoom = viewport().currentSnapshot().zoomMilli
                    val targetFactor = if (currentZoom < 1500) 1.6f else 0.625f
                    val updated = viewport().zoomAt(targetFactor, upEventPos.x, upEventPos.y)
                    callbacks.onZoomChanged(updated.zoomMilli)
                }
            } else {
                tapHistory.record(upTimeMs, upEventPos.x, upEventPos.y)
                inputSequencer.submit { callbacks.onTap(tx, ty) }
                if (!session().isReadOnly) {
                    inputHostView.requestFocusAndShowIme()
                }
            }
        }
    }

    // Innermost, so it sees moves before pan/zoom and the tap detector: once the long press
    // fired, it consumes the drag and both of those give the gesture up.
    // This is detectDragGesturesAfterLongPress, except that it leaves alone a touch whose down
    // a selection, cell or shape handle (or a Calc header) already consumed. Its timeout fires
    // without any new event, so a handle held still would also long-press the document under
    // it: a word selection in Writer, and in Calc a mouse press released on the first move,
    // which cuts the AutoFill or range drag short.
    suspend fun PointerInputScope.handleLongPressDrag() {
        var lastPoint = Offset.Zero
        fun sendLongPress(phase: LongPressDragPhase, point: Offset) {
            val (tx, ty) = viewport().screenPointToDocumentTwips(point.x, point.y)
            inputSequencer.submit { callbacks.onLongPressDrag(phase, tx, ty) }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
            val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            tapHistory.reset()
            lastPoint = longPress.position
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
            sendLongPress(LongPressDragPhase.START, lastPoint)
            inputHostView.showMagnifier(lastPoint.x, lastPoint.y)
            var lifted = false
            try {
                lifted = drag(longPress.id) { change ->
                    lastPoint = change.position
                    sendLongPress(LongPressDragPhase.MOVE, change.position)
                    inputHostView.showMagnifier(change.position.x, change.position.y)
                    change.consume()
                }
                if (lifted) {
                    currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                }
            } finally {
                // Lifted: END. Taken over by another detector, or the gesture scope cancelled
                // (new session, canvas leaving): CANCEL, so the engine still gets its release.
                inputHostView.dismissMagnifier()
                sendLongPress(if (lifted) LongPressDragPhase.END else LongPressDragPhase.CANCEL, lastPoint)
            }
        }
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
