package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.abs
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Hardware-accelerated SurfaceView compositor consuming Zero-Copy AHardwareBuffer tiles
 * directly from LokEngineGateway with zero Compose recompositions during pan/zoom,
 * paired with a Hangul/CJK composing [LokInputConnection] and [SelectionOverlayCanvas].
 */
@Composable
fun DocumentTiledSurface(
    session: DocumentSession,
    lokEngineGateway: LokEngineGateway,
    viewportController: ViewportController,
    onZoomChanged: (Int) -> Unit,
    onDocumentTap: (Twip, Twip) -> Unit,
    modifier: Modifier = Modifier,
    selectionOverlay: SelectionOverlayState = SelectionOverlayState(),
    comments: List<DocumentComment> = emptyList(),
    selectedCommentId: String? = null,
    onCommentPinClick: (DocumentComment) -> Unit = {},
    calcState: CalcSpreadsheetState? = null,
    onCalcHeaderResize: (CalcHeaderAxis, Int, Twip) -> Unit = { _, _, _ -> },
    onCalcHeaderTap: (CalcHeaderAxis, Int) -> Unit = { _, _ -> },
    onCalcSelectAll: () -> Unit = {},
    onDocumentDoubleTap: (Twip, Twip) -> Unit = { _, _ -> },
    onDocumentLongPressDrag: (LongPressDragPhase, Twip, Twip) -> Unit = { _, _, _ -> },
    onSelectionHandleDrag: (SelectionHandleKind, LokEngineGateway.TouchAction, Twip, Twip) -> Unit = { _, _, _, _ -> },
    onHardwareShortcut: (UnoCommand) -> Unit = {},
    onDocumentEdited: () -> Unit = {},
    onSecondaryContextClick: (screenXPx: Float, screenYPx: Float, xTwip: Twip, yTwip: Twip) -> Unit = { _, _, _, _ -> },
    onDroppedText: (text: String, xTwip: Twip, yTwip: Twip) -> Unit = { _, _, _ -> },
    /**
     * An image was dropped. The drop's URI read grant stays valid until [onSourceReleased] is called,
     * which the receiver must do once it finished reading the image (or decided not to).
     */
    onDroppedImageUri: (uriRaw: String, xTwip: Twip, yTwip: Twip, onSourceReleased: () -> Unit) -> Unit =
        { _, _, _, onSourceReleased -> onSourceReleased() },
    canvasAccessibilityDescription: String = "",
    canvasAccessibilityStateDescription: String = "",
    /** Lets the surrounding screen order its commands after typed input and refocus the canvas. */
    canvasInputBridge: CanvasInputBridge? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tileCache = remember(session.sessionId) { HardwareBufferTileCache() }
    val viewportRevision = remember(session.sessionId) { mutableLongStateOf(0L) }
    var activeHoverIcon by remember(session.sessionId) { mutableStateOf(PointerIcon.Default) }

    val latestSession by rememberUpdatedState(session)
    val latestViewportController by rememberUpdatedState(viewportController)
    val latestSelectionOverlay by rememberUpdatedState(selectionOverlay)
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestOnHardwareShortcut by rememberUpdatedState(onHardwareShortcut)
    val latestOnDocumentEdited by rememberUpdatedState(onDocumentEdited)
    val latestOnDocumentTap by rememberUpdatedState(onDocumentTap)
    val latestOnDocumentDoubleTap by rememberUpdatedState(onDocumentDoubleTap)
    val latestOnDocumentLongPressDrag by rememberUpdatedState(onDocumentLongPressDrag)
    val latestOnSelectionHandleDrag by rememberUpdatedState(onSelectionHandleDrag)
    val latestOnCalcHeaderResize by rememberUpdatedState(onCalcHeaderResize)
    val latestOnCalcHeaderTap by rememberUpdatedState(onCalcHeaderTap)
    val latestOnCalcSelectAll by rememberUpdatedState(onCalcSelectAll)
    val hapticFeedback = LocalHapticFeedback.current
    val latestOnSecondaryContextClick by rememberUpdatedState(onSecondaryContextClick)
    val latestOnDroppedText by rememberUpdatedState(onDroppedText)
    val latestOnDroppedImageUri by rememberUpdatedState(onDroppedImageUri)

    val surfaceViewHolder = remember(session.sessionId) { arrayOfNulls<LibreTiledSurfaceView>(1) }
    val inputController = remember(session.sessionId) {
        LokInputController(
            sessionIdProvider = { latestSession.sessionId },
            viewIdProvider = { latestSession.primaryViewId },
            isReadOnlyProvider = { latestSession.isReadOnly },
            lokEngineGateway = lokEngineGateway,
            scope = scope,
            onHardwareShortcut = { cmd -> latestOnHardwareShortcut(cmd) },
            onDocumentEdited = { latestOnDocumentEdited() },
            onCompositionStateChanged = { _, _ -> surfaceViewHolder[0]?.onImeCompositionChanged() },
        )
    }

    val inputSequencer = remember(session.sessionId) { CanvasInputSequencer(scope, inputController) }

    val canvasColors = DocumentCanvasColors.current()
    val surfaceView = remember(session.sessionId) {
        LibreTiledSurfaceView(
            context = context,
            session = session,
            lokEngineGateway = lokEngineGateway,
            viewportController = viewportController,
            tileCache = tileCache,
            inputController = inputController,
            scope = scope,
            onDroppedText = { text, tx, ty -> inputSequencer.submit { latestOnDroppedText(text, tx, ty) } },
            onDroppedImageUri = { uriRaw, tx, ty, onSourceReleased ->
                inputSequencer.submit { latestOnDroppedImageUri(uriRaw, tx, ty, onSourceReleased) }
            },
        ).also { view ->
            surfaceViewHolder[0] = view
            inputSequencer.onCompositionCommitted = view::restartImeInput
            view.focusRectProvider = {
                val overlay = latestSelectionOverlay
                overlay.caretRect?.takeIf { overlay.isCaretVisible } ?: overlay.cellCursor?.bounds
            }
        }
    }

    LaunchedEffect(surfaceView, selectionOverlay) {
        surfaceView.updateSelectionOverlay(selectionOverlay)
    }

    DisposableEffect(canvasInputBridge, inputSequencer) {
        canvasInputBridge?.attach(inputSequencer, focusCanvas = surfaceView::restoreFocusWithoutIme)
        onDispose { canvasInputBridge?.detach(inputSequencer) }
    }

    val density = LocalDensity.current
    val showCalcHeaders = session.family == DocumentFamily.CALC && calcState != null
    val contentInsetLeftPx = if (showCalcHeaders) with(density) { CALC_ROW_HEADER_WIDTH_DP.dp.toPx() } else 0f
    val contentInsetTopPx = if (showCalcHeaders) with(density) { CALC_COLUMN_HEADER_HEIGHT_DP.dp.toPx() } else 0f

    LaunchedEffect(viewportController, contentInsetLeftPx, contentInsetTopPx) {
        viewportController.setContentInsets(contentInsetLeftPx, contentInsetTopPx)
    }

    // The controller outlives sessions (it belongs to the editor route), so a session it has not shown
    // yet starts at the top-left; later size reports and read-only changes keep the scroll position.
    val configuredSessionId = remember { arrayOfNulls<SessionId>(1) }
    LaunchedEffect(
        viewportController,
        session.sessionId,
        session.currentPartIndex,
        session.documentSizeTwips,
        session.isReadOnly,
    ) {
        surfaceView.updateViewportController(viewportController)
        viewportController.setContentInsets(contentInsetLeftPx, contentInsetTopPx)
        // A newly shown document starts fitted to its real width (pages, slides). Calc starts at 100%:
        // a sheet fitted to the screen shrinks its cells to unreadable sizes on a phone.
        val isNewSession = configuredSessionId[0] != session.sessionId
        val isCalc = session.family == DocumentFamily.CALC
        viewportController.configureDocument(
            documentSizeTwips = session.documentSizeTwips,
            partIndex = session.currentPartIndex,
            fitToWidth = isNewSession && !isCalc,
            resetScroll = isNewSession,
            initialZoomMilli = if (isNewSession && isCalc) TwipConverter.ZOOM_100_MILLI else null,
        )
        configuredSessionId[0] = session.sessionId
        surfaceView.updateSession(session)
        if (session.isReadOnly) {
            surfaceView.hideSoftKeyboard()
        }
        surfaceView.requestRedrawAndTiles()
        onZoomChanged(viewportController.currentSnapshot().zoomMilli)
    }

    LaunchedEffect(session.sessionId) {
        lokEngineGateway.events
            .filter { it.sessionId == session.sessionId }
            .collect { event ->
                when (event) {
                    is LokCallbackEvent.InvalidateTiles -> {
                        surfaceView.invalidateTiles(event.partIndex, event.dirtyRect)
                    }
                    is LokCallbackEvent.DocumentSizeOrPartsChanged -> {
                        latestViewportController.configureDocument(
                            documentSizeTwips = event.sizeTwips,
                            partIndex = event.currentPart,
                            fitToWidth = false,
                        )
                        surfaceView.requestRedrawAndTiles()
                    }
                    else -> Unit
                }
            }
    }

    // Bind the revision listener independently of the session/input lifecycle so even if a caller
    // swaps ViewportController (or density updates), inputSequencer/inputController are never closed
    // prematurely and the surface stays synced to the active controller.
    DisposableEffect(viewportController, surfaceView) {
        surfaceView.updateViewportController(viewportController)
        // Every viewport change reaches the tiles here, whoever made it: gestures, toolbar and keyboard
        // zoom (which only talk to the controller), keeping the caret in view, size reports, DPI shifts.
        viewportController.setRevisionListener {
            viewportRevision.longValue += 1L
            surfaceView.onViewportTransformed()
        }
        onDispose {
            viewportController.setRevisionListener(null)
        }
    }

    DisposableEffect(session.sessionId, tileCache) {
        val trimCallbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                val visibleKeys = latestViewportController
                    .computeTileGrid(latestSession.primaryViewId, includePrefetchRing = false)
                    .mapTo(HashSet()) { it.key }
                val reclaimed = tileCache.trimForMemoryLevel(level, visibleKeys)
                scope.launch {
                    if (reclaimed > 0) {
                        surfaceView.requestRedrawAndTiles()
                    }
                    lokEngineGateway.trimNativeMemory(level)
                }
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            @Deprecated("Deprecated in Android API 34")
            override fun onLowMemory() {
                onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            }
        }
        context.applicationContext.registerComponentCallbacks(trimCallbacks)
        onDispose {
            context.applicationContext.unregisterComponentCallbacks(trimCallbacks)
            surfaceView.dismissMagnifier()
            surfaceView.hideSoftKeyboard()
            inputSequencer.close()
            inputController.close()
            tileCache.clearAll()
        }
    }

    val lastTapTracker = remember(session.sessionId) { TapHistoryTracker() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .semantics {
                if (canvasAccessibilityDescription.isNotBlank()) {
                    contentDescription = canvasAccessibilityDescription
                }
                if (canvasAccessibilityStateDescription.isNotBlank()) {
                    stateDescription = canvasAccessibilityStateDescription
                }
            }
            .pointerHoverIcon(activeHoverIcon)
            .pointerInput(session.sessionId) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        when (event.type) {
                            PointerEventType.Press -> {
                                if (event.buttons.isSecondaryPressed) {
                                    val change = event.changes.firstOrNull()
                                    if (change != null) {
                                        val pos = change.position
                                        val (tx, ty) = latestViewportController.screenPointToDocumentTwips(pos.x, pos.y)
                                        change.consume()
                                        inputSequencer.submit { latestOnSecondaryContextClick(pos.x, pos.y, tx, ty) }
                                    }
                                }
                            }
                            PointerEventType.Enter,
                            PointerEventType.Move -> {
                                val pos = event.changes.firstOrNull()?.position
                                if (pos != null) {
                                    val (tx, ty) = latestViewportController.screenPointToDocumentTwips(pos.x, pos.y)
                                    val graphicBounds = latestSelectionOverlay.graphicSelection?.bounds
                                    val overGraphic = graphicBounds != null &&
                                        !graphicBounds.isEmpty &&
                                        tx.value in graphicBounds.x.value..graphicBounds.right.value &&
                                        ty.value in graphicBounds.y.value..graphicBounds.bottom.value
                                    activeHoverIcon = when {
                                        overGraphic -> PointerIcon.Hand
                                        latestSession.family == DocumentFamily.CALC -> PointerIcon.Crosshair
                                        latestSession.family == DocumentFamily.WRITER -> PointerIcon.Text
                                        else -> PointerIcon.Default
                                    }
                                }
                            }
                            PointerEventType.Exit -> {
                                activeHoverIcon = PointerIcon.Default
                            }
                            else -> Unit
                        }
                    }
                }
            }
            .pointerInput(session.sessionId) {
                // Pinch-zoom and pan run purely on ViewportController / SurfaceView without pushing
                // per-frame zoomPercent updates into Compose UiState; notify onZoomChanged once settled.
                awaitEachGesture {
                    var zoomAccum = 1f
                    var panAccum = Offset.Zero
                    var pastTouchSlop = false
                    var zoomChangedDuringGesture = false
                    val touchSlop = viewConfiguration.touchSlop

                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val canceled = event.changes.any { it.isConsumed }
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
                                    lastTapTracker.reset()
                                }
                            }
                            if (pastTouchSlop) {
                                val centroid = event.calculateCentroid(useCurrent = false)
                                if (zoomChange != 1f && centroid != Offset.Unspecified) {
                                    latestViewportController.zoomAt(zoomChange, centroid.x, centroid.y)
                                    zoomChangedDuringGesture = true
                                }
                                if (panChange != Offset.Zero) {
                                    latestViewportController.panBy(panChange.x, panChange.y)
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        }
                    } while (!canceled && event.changes.any { it.pressed })

                    if (zoomChangedDuringGesture) {
                        latestOnZoomChanged(latestViewportController.currentSnapshot().zoomMilli)
                    }
                }
            }
            .pointerInput(session.sessionId) {
                // Fire single-tap immediately on finger-up (0ms delay instead of Compose's ~300ms
                // doubleTapTimeout wait), while still recognizing rapid double-taps cleanly.
                val doubleTapSlopPx = 48.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    var exceededSlop = false
                    var multiTouch = false
                    var upEventPos = down.position
                    var upTimeMs = down.uptimeMillis
                    var liftedCleanly = false

                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.changes.size > 1) {
                            multiTouch = true
                            lastTapTracker.reset()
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
                        previousTimeMs = lastTapTracker.lastTapTimeMs,
                        previousX = lastTapTracker.lastTapX,
                        previousY = lastTapTracker.lastTapY,
                        currentTimeMs = upTimeMs,
                        currentX = upEventPos.x,
                        currentY = upEventPos.y,
                        minIntervalMs = viewConfiguration.doubleTapMinTimeMillis,
                        maxIntervalMs = viewConfiguration.doubleTapTimeoutMillis,
                        maxDistancePx = doubleTapSlopPx,
                    )

                    val (tx, ty) = latestViewportController.screenPointToDocumentTwips(upEventPos.x, upEventPos.y)
                    if (isDoubleTap) {
                        lastTapTracker.reset()
                        val graphicBounds = latestSelectionOverlay.graphicSelection?.bounds
                        val hitGraphicOrOle = graphicBounds != null &&
                            !graphicBounds.isEmpty &&
                            tx.value in graphicBounds.x.value..graphicBounds.right.value &&
                            ty.value in graphicBounds.y.value..graphicBounds.bottom.value
                        if (hitGraphicOrOle && !latestSession.isReadOnly) {
                            inputSequencer.submit { latestOnDocumentDoubleTap(tx, ty) }
                            surfaceView.requestFocusAndShowIme()
                        } else {
                            val currentZoom = latestViewportController.currentSnapshot().zoomMilli
                            val targetFactor = if (currentZoom < 1500) 1.6f else 0.625f
                            val updated = latestViewportController.zoomAt(targetFactor, upEventPos.x, upEventPos.y)
                            latestOnZoomChanged(updated.zoomMilli)
                        }
                    } else {
                        lastTapTracker.record(upTimeMs, upEventPos.x, upEventPos.y)
                        inputSequencer.submit { latestOnDocumentTap(tx, ty) }
                        if (!latestSession.isReadOnly) {
                            surfaceView.requestFocusAndShowIme()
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
            .pointerInput(session.sessionId) {
                var lastPoint = Offset.Zero
                fun sendLongPress(phase: LongPressDragPhase, point: Offset) {
                    val (tx, ty) = latestViewportController.screenPointToDocumentTwips(point.x, point.y)
                    inputSequencer.submit { latestOnDocumentLongPressDrag(phase, tx, ty) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    lastTapTracker.reset()
                    lastPoint = longPress.position
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                    sendLongPress(LongPressDragPhase.START, lastPoint)
                    surfaceView.showMagnifier(lastPoint.x, lastPoint.y)
                    var lifted = false
                    try {
                        lifted = drag(longPress.id) { change ->
                            lastPoint = change.position
                            sendLongPress(LongPressDragPhase.MOVE, change.position)
                            surfaceView.showMagnifier(change.position.x, change.position.y)
                            change.consume()
                        }
                        if (lifted) {
                            currentEvent.changes.forEach { if (it.changedToUp()) it.consume() }
                        }
                    } finally {
                        // Lifted: END. Taken over by another detector, or the gesture scope cancelled
                        // (new session, canvas leaving): CANCEL, so the engine still gets its release.
                        surfaceView.dismissMagnifier()
                        sendLongPress(if (lifted) LongPressDragPhase.END else LongPressDragPhase.CANCEL, lastPoint)
                    }
                }
            },
    ) {
        // Key AndroidView by sessionId so switching sessions (Save As, Edit as Copy, Conflict Reload)
        // unmounts the old view and mounts the freshly created LibreTiledSurfaceView + tileCache + IME controller.
        key(session.sessionId) {
            AndroidView(
                factory = { surfaceView },
                modifier = Modifier.fillMaxSize(),
                update = { view ->
                    view.updateViewportController(viewportController)
                    view.setCanvasColors(canvasColors)
                },
            )
        }
        SelectionOverlayCanvas(
            overlay = selectionOverlay,
            viewportController = viewportController,
            viewportRevisionProvider = { viewportRevision.longValue },
            onHandleDrag = { handle, action, tx, ty ->
                inputSequencer.submit { latestOnSelectionHandleDrag(handle, action, tx, ty) }
            },
            onMagnifierUpdate = { xPx, yPx -> surfaceView.showMagnifier(xPx, yPx) },
            onMagnifierDismiss = { surfaceView.dismissMagnifier() },
            isReadOnly = session.isReadOnly,
            modifier = Modifier.fillMaxSize(),
        )
        if (session.family == DocumentFamily.CALC && calcState != null) {
            CalcHeadersOverlay(
                calcState = calcState,
                selectionOverlay = selectionOverlay,
                viewportController = viewportController,
                viewportRevisionProvider = { viewportRevision.longValue },
                isReadOnly = session.isReadOnly,
                onHeaderResize = { axis, index, size ->
                    inputSequencer.submit { latestOnCalcHeaderResize(axis, index, size) }
                },
                onHeaderTap = { axis, index -> inputSequencer.submit { latestOnCalcHeaderTap(axis, index) } },
                onSelectAll = { inputSequencer.submit { latestOnCalcSelectAll() } },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (comments.isNotEmpty()) {
            CommentPinsOverlay(
                comments = comments,
                selectedCommentId = selectedCommentId,
                viewportController = viewportController,
                viewportRevisionProvider = { viewportRevision.longValue },
                onCommentPinClick = onCommentPinClick,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun rememberViewportController(): ViewportController {
    val density = LocalDensity.current
    val baseDpi = (density.density * 96f).coerceAtLeast(96f)
    // Keep a single controller instance across display density changes (DeX, external monitors)
    // and update its DPI in place so surface, overlays and input controllers never split or close.
    val controller = remember { ViewportController(dpi = baseDpi) }
    SideEffect {
        controller.updateDpi(baseDpi)
    }
    return controller
}

/** Space kept between the kept-in-view caret/cell and the canvas edge. */
internal const val FOCUS_MARGIN_DP = 24f

internal class TapHistoryTracker {
    var lastTapTimeMs: Long = 0L
        private set
    var lastTapX: Float = 0f
        private set
    var lastTapY: Float = 0f
        private set

    fun record(timeMs: Long, x: Float, y: Float) {
        lastTapTimeMs = timeMs
        lastTapX = x
        lastTapY = y
    }

    fun reset() {
        lastTapTimeMs = 0L
    }
}

/**
 * Pure double-tap matcher used alongside zero-delay single-tap dispatch so quick consecutive taps
 * within `[minIntervalMs, maxIntervalMs]` and [maxDistancePx] trigger double-tap cleanly.
 */
internal fun isDoubleTapMatch(
    previousTimeMs: Long,
    previousX: Float,
    previousY: Float,
    currentTimeMs: Long,
    currentX: Float,
    currentY: Float,
    minIntervalMs: Long,
    maxIntervalMs: Long,
    maxDistancePx: Float,
): Boolean {
    if (previousTimeMs <= 0L) return false
    val dt = currentTimeMs - previousTimeMs
    if (dt < minIntervalMs || dt > maxIntervalMs) return false
    val dx = currentX - previousX
    val dy = currentY - previousY
    return (dx * dx + dy * dy) <= (maxDistancePx * maxDistancePx)
}
