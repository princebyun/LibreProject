package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.view.View
import android.view.ViewConfiguration
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure Compose Draw-Phase document tile compositor (ADR-04) consuming immutable native-heap
 * `ARGB_8888` tiles directly from [LokEngineGateway] with zero Compose recompositions during
 * 60/120fps pan and pinch-zoom, paired with a no-draw [LibreInputHostView] (Hangul/CJK IME,
 * hardware keys, Drag & Drop, Magnifier) and [SelectionOverlayCanvas].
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
    val tileRevision = remember(session.sessionId) { mutableLongStateOf(0L) }
    var activeHoverIcon by remember(session.sessionId) { mutableStateOf(PointerIcon.Default) }
    var lastViewportHeight by remember(session.sessionId) { mutableIntStateOf(0) }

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

    val tileScheduler = remember(session.sessionId) {
        TileRenderScheduler(
            session = session,
            viewportController = viewportController,
            executor = AndroidTileRenderExecutor(tileCache, lokEngineGateway),
            cancelPendingTiles = { sid, zoom, bounds ->
                lokEngineGateway.cancelPendingTiles(sid, zoom, bounds)
            },
            scope = scope,
            onTilesVisualChanged = { tileRevision.longValue += 1L },
            onClientZoomChanged = { sid, tilePx, tileTwips ->
                scope.launch {
                    lokEngineGateway.setClientZoom(sid, tilePx, tilePx, tileTwips, tileTwips)
                }
            },
            onClientVisibleAreaChanged = { sid, visibleRect ->
                scope.launch {
                    lokEngineGateway.setClientVisibleArea(sid, visibleRect)
                }
            },
        )
    }

    val flingState = remember(session.sessionId) { ViewportFlingState() }
    DisposableEffect(flingState) {
        onDispose { flingState.cancel() }
    }

    val inputHostViewHolder = remember(session.sessionId) { arrayOfNulls<LibreInputHostView>(1) }
    val inputController = remember(session.sessionId) {
        // Bound to this session: a composition the IME finishes after the canvas switched documents
        // must not land in (or mark as edited) the document that replaced it.
        val target = SessionInputTarget(session) { latestSession }
        LokInputController(
            sessionIdProvider = { target.sessionId },
            viewIdProvider = { target.viewId },
            isReadOnlyProvider = { target.isReadOnly },
            lokEngineGateway = lokEngineGateway,
            scope = scope,
            onHardwareShortcut = { cmd -> if (target.isCurrent) latestOnHardwareShortcut(cmd) },
            onDocumentEdited = { if (target.isCurrent) latestOnDocumentEdited() },
            onCompositionStateChanged = { _, _ -> inputHostViewHolder[0]?.onImeCompositionChanged() },
        )
    }

    val inputSequencer = remember(session.sessionId) { CanvasInputSequencer(scope, inputController) }

    val canvasColors = DocumentCanvasColors.current()
    val inputHostView = remember(session.sessionId) {
        LibreInputHostView(
            context = context,
            session = session,
            viewportController = viewportController,
            inputController = inputController,
            onDroppedText = { text, tx, ty -> inputSequencer.submit { latestOnDroppedText(text, tx, ty) } },
            onDroppedImageUri = { uriRaw, tx, ty, onSourceReleased ->
                inputSequencer.submit { latestOnDroppedImageUri(uriRaw, tx, ty, onSourceReleased) }
            },
            onWindowVisible = { tileScheduler.onWindowVisible() },
        ).also { view ->
            inputHostViewHolder[0] = view
            inputSequencer.onCompositionCommitted = view::restartImeInput
        }
    }

    LaunchedEffect(inputHostView, selectionOverlay) {
        inputHostView.updateSelectionOverlay(selectionOverlay)
    }

    DisposableEffect(canvasInputBridge, inputSequencer) {
        canvasInputBridge?.attach(inputSequencer, focusCanvas = inputHostView::restoreFocusWithoutIme)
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
        inputHostView.updateViewportController(viewportController)
        tileScheduler.updateViewportController(viewportController)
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
        inputHostView.updateSession(session)
        if (session.isReadOnly) {
            inputHostView.hideSoftKeyboard()
        }
        tileScheduler.markDocumentConfigured(session)
        onZoomChanged(viewportController.currentSnapshot().zoomMilli)
    }

    LaunchedEffect(session.sessionId) {
        lokEngineGateway.events
            .filter { it.sessionId == session.sessionId }
            .collect { event ->
                when (event) {
                    is LokCallbackEvent.InvalidateTiles -> {
                        tileScheduler.invalidateTiles(event.partIndex, event.dirtyRect)
                    }
                    is LokCallbackEvent.DocumentSizeOrPartsChanged -> {
                        latestViewportController.configureDocument(
                            documentSizeTwips = event.sizeTwips,
                            partIndex = event.currentPart,
                            fitToWidth = false,
                        )
                        tileScheduler.scheduleDispatch()
                    }
                    else -> Unit
                }
            }
    }

    // Bind the revision listener independently of the session/input lifecycle so even if a caller
    // swaps ViewportController (or density updates), inputSequencer/inputController are never closed
    // prematurely and the compositor stays synced to the active controller.
    DisposableEffect(viewportController, tileScheduler, inputHostView) {
        inputHostView.updateViewportController(viewportController)
        tileScheduler.updateViewportController(viewportController)
        // Every viewport change reaches both Compose draw layers and the tile scheduler here,
        // whoever made it: gestures, toolbar/keyboard zoom, keeping the caret in view, size reports, DPI shifts.
        viewportController.setRevisionListener {
            viewportRevision.longValue += 1L
            tileScheduler.onViewportTransformed()
            inputHostView.notifyViewportChanged()
        }
        onDispose {
            viewportController.setRevisionListener(null)
        }
    }

    DisposableEffect(session.sessionId, tileCache, tileScheduler) {
        val trimCallbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                val visibleKeys = latestViewportController
                    .computeTileGrid(latestSession.primaryViewId, includePrefetchRing = false)
                    .mapTo(HashSet()) { it.key }
                val reclaimed = tileCache.trimForMemoryLevel(level, visibleKeys)
                val windowVisible = inputHostView.isAttachedToWindow &&
                    inputHostView.windowVisibility == View.VISIBLE
                scope.launch {
                    if (TileMemoryTrimPolicy.shouldRefillAfterTrim(level, windowVisible, reclaimed)) {
                        tileScheduler.onCacheTrimmed()
                    }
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
            tileScheduler.close()
            inputHostView.dismissMagnifier()
            inputHostView.hideSoftKeyboard()
            inputSequencer.close()
            inputController.close()
            tileCache.clearAll()
        }
    }

    val lastTapTracker = remember(session.sessionId) { TapHistoryTracker() }
    val scratchExactPlacements = remember(session.sessionId) { ArrayList<TilePlacement>(64) }
    val scratchExactTiles = remember(session.sessionId) { ArrayList<HardwareBufferTileCache.CachedTile>(64) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .onSizeChanged { intSize ->
                val w = intSize.width
                val h = intSize.height
                if (w <= 0 || h <= 0) return@onSizeChanged
                val shrank = lastViewportHeight in (h + 1)..Int.MAX_VALUE
                lastViewportHeight = h
                tileCache.adaptCapacityForViewport(w, h)
                val zoomBefore = latestViewportController.currentSnapshot().zoomMilli
                latestViewportController.updateViewportSize(w, h, fitWidthIfUnset = true)
                val zoomAfter = latestViewportController.currentSnapshot().zoomMilli
                if (zoomAfter != zoomBefore && tileScheduler.isDocumentConfigured) {
                    latestOnZoomChanged(zoomAfter)
                }
                // The keyboard (or a bar above it) took space: bring the caret / active cell back into view.
                if (shrank) {
                    val overlay = latestSelectionOverlay
                    val focus = overlay.caretRect?.takeIf { overlay.isCaretVisible }
                        ?: overlay.cellCursor?.bounds
                    if (focus != null) {
                        latestViewportController.ensureVisible(
                            focus,
                            marginPx = FOCUS_MARGIN_DP * density.density,
                        )
                    }
                }
                inputHostView.notifyViewportChanged()
            }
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
                // Outermost, Initial pass: a finger landing stops an inertial glide before any
                // detector sees the touch, and that touch is remembered so it is not also a tap.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    flingState.stopForDown(down.uptimeMillis)
                }
            }
            .pointerInput(session.sessionId) {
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
                                val viewport = latestViewportController
                                if (!event.keyboardModifiers.isCtrlPressed) {
                                    val pan = WheelInput.panDelta(
                                        scroll = change.scrollDelta,
                                        isShiftPressed = event.keyboardModifiers.isShiftPressed,
                                        horizontalFactorPx = wheelConfig.scaledHorizontalScrollFactor,
                                        verticalFactorPx = wheelConfig.scaledVerticalScrollFactor,
                                    )
                                    viewport.panBy(pan.x, pan.y)
                                    continue
                                }
                                // Like a pinch: scale the tiles on screen, request sharp ones once it stops.
                                tileScheduler.beginZoomGesture()
                                wheelZoom.apply(
                                    frameFactor = WheelInput.zoomFactor(change.scrollDelta.y),
                                    currentZoomMilli = viewport.currentSnapshot().zoomMilli,
                                ) { factor -> viewport.zoomAt(factor, change.position.x, change.position.y).zoomMilli }
                                wheelZoomEnd?.cancel()
                                wheelZoomEnd = scope.launch {
                                    delay(WheelInput.ZOOM_SETTLE_MS)
                                    wheelZoom.reset()
                                    tileScheduler.endZoomGesture()
                                    latestOnZoomChanged(latestViewportController.currentSnapshot().zoomMilli)
                                }
                            }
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
                                        lastTapTracker.reset()
                                    }
                                }
                                if (pastTouchSlop) {
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    if (zoomChange != 1f && centroid != Offset.Unspecified) {
                                        tileScheduler.beginZoomGesture()
                                        val viewport = latestViewportController
                                        val zoomed = pinchZoom.apply(
                                            frameFactor = zoomChange,
                                            currentZoomMilli = viewport.currentSnapshot().zoomMilli,
                                        ) { factor -> viewport.zoomAt(factor, centroid.x, centroid.y).zoomMilli }
                                        if (zoomed) zoomChangedDuringGesture = true
                                    }
                                    if (panChange != Offset.Zero) {
                                        latestViewportController.panBy(panChange.x, panChange.y)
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
                        latestOnZoomChanged(latestViewportController.currentSnapshot().zoomMilli)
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
                            ViewportFling.run({ latestViewportController }, fling, decay)
                        }
                    }
                }
            }
            .pointerInput(session.sessionId) {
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
                            inputHostView.requestFocusAndShowIme()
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
            .pointerInput(session.sessionId) {
                var lastPoint = Offset.Zero
                fun sendLongPress(phase: LongPressDragPhase, point: Offset) {
                    val (tx, ty) = latestViewportController.screenPointToDocumentTwips(point.x, point.y)
                    inputSequencer.submit { latestOnDocumentLongPressDrag(phase, tx, ty) }
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed || currentEvent.buttons.isSecondaryPressed) return@awaitEachGesture
                    val longPress = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                    lastTapTracker.reset()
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
            },
    ) {
        // Key AndroidView by sessionId so switching sessions (Save As, Edit as Copy, Conflict Reload)
        // unmounts the old view and mounts the freshly created no-draw LibreInputHostView + IME controller.
        key(session.sessionId) {
            AndroidView(
                factory = { inputHostView },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds(),
                update = { view ->
                    view.updateViewportController(viewportController)
                },
            )
        }
        DocumentTilesCanvas(
            session = session,
            viewportController = viewportController,
            tileCache = tileCache,
            tileScheduler = tileScheduler,
            canvasColors = canvasColors,
            viewportRevisionProvider = { viewportRevision.longValue },
            tileRevisionProvider = { tileRevision.longValue },
            scratchExactPlacements = scratchExactPlacements,
            scratchExactTiles = scratchExactTiles,
            modifier = Modifier.fillMaxSize(),
        )
        SelectionOverlayCanvas(
            overlay = selectionOverlay,
            viewportController = viewportController,
            viewportRevisionProvider = { viewportRevision.longValue },
            onHandleDrag = { handle, action, tx, ty ->
                inputSequencer.submit { latestOnSelectionHandleDrag(handle, action, tx, ty) }
            },
            onMagnifierUpdate = { xPx, yPx -> inputHostView.showMagnifier(xPx, yPx) },
            onMagnifierDismiss = { inputHostView.dismissMagnifier() },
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

/**
 * Pure Compose Draw-Phase 3-pass tile compositor (ADR-04).
 * Reads [viewportRevisionProvider] and [tileRevisionProvider] strictly inside [Canvas] draw scope
 * so 60/120fps pan/zoom and streaming tile completions trigger zero Compose recompositions and
 * stay strictly clipped inside the canvas bounds (`Modifier.clipToBounds()`).
 */
@Composable
private fun DocumentTilesCanvas(
    session: DocumentSession,
    viewportController: ViewportController,
    tileCache: HardwareBufferTileCache,
    tileScheduler: TileRenderScheduler,
    canvasColors: DocumentCanvasColors,
    viewportRevisionProvider: () -> Long,
    tileRevisionProvider: () -> Long,
    scratchExactPlacements: ArrayList<TilePlacement>,
    scratchExactTiles: ArrayList<HardwareBufferTileCache.CachedTile>,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds(),
    ) {
        // Subscribe strictly in draw phase (ADR-02: zero recompositions).
        viewportRevisionProvider()
        tileRevisionProvider()

        // Bounded desk fill (never unbounded native canvas.drawColor).
        drawRect(color = canvasColors.desk, topLeft = Offset.Zero, size = size)

        val snapshot = viewportController.currentSnapshot()
        if (snapshot.viewportWidthPx <= 0 || snapshot.viewportHeightPx <= 0) return@Canvas

        val hasInsets = snapshot.contentInsetLeftPx > 0f || snapshot.contentInsetTopPx > 0f
        if (hasInsets) {
            clipRect(
                left = snapshot.contentInsetLeftPx,
                top = snapshot.contentInsetTopPx,
                right = size.width,
                bottom = size.height,
            ) {
                drawThreePassDocumentTiles(
                    session = session,
                    snapshot = snapshot,
                    viewportController = viewportController,
                    tileCache = tileCache,
                    tileScheduler = tileScheduler,
                    canvasColors = canvasColors,
                    exactPlacements = scratchExactPlacements,
                    exactTiles = scratchExactTiles,
                )
            }
        } else {
            drawThreePassDocumentTiles(
                session = session,
                snapshot = snapshot,
                viewportController = viewportController,
                tileCache = tileCache,
                tileScheduler = tileScheduler,
                canvasColors = canvasColors,
                exactPlacements = scratchExactPlacements,
                exactTiles = scratchExactTiles,
            )
        }
    }
}

private fun DrawScope.drawThreePassDocumentTiles(
    session: DocumentSession,
    snapshot: ViewportSnapshot,
    viewportController: ViewportController,
    tileCache: HardwareBufferTileCache,
    tileScheduler: TileRenderScheduler,
    canvasColors: DocumentCanvasColors,
    exactPlacements: ArrayList<TilePlacement>,
    exactTiles: ArrayList<HardwareBufferTileCache.CachedTile>,
) {
    val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = false)
    exactPlacements.clear()
    exactTiles.clear()
    var hasMissingVisible = false
    var needsTileDispatch = false

    // Pass 1: partition cached exact tiles and paint placeholders for missing tiles.
    for (i in placements.indices) {
        val placement = placements[i]
        val cached = tileCache.get(placement.key)
        val image = cached?.imageBitmap
        if (cached != null && image != null && cached.bitmap?.isRecycled != true) {
            exactPlacements.add(placement)
            exactTiles.add(cached)
        } else {
            hasMissingVisible = true
            if (tileScheduler.shouldRequestTile(placement.key)) {
                needsTileDispatch = true
            }
            val tileSize = placement.key.pixelSize.toFloat()
            val topLeft = Offset(placement.screenLeftPx, placement.screenTopPx)
            val tileBoxSize = Size(tileSize, tileSize)
            drawRect(color = canvasColors.tilePlaceholder, topLeft = topLeft, size = tileBoxSize)
            drawRect(color = canvasColors.tileBorder, topLeft = topLeft, size = tileBoxSize, style = Stroke(width = 1f))
        }
    }

    // Pass 2: draw prior-zoom cached tiles scaled into place so pinch-zoom never flickers placeholders.
    if (hasMissingVisible) {
        val visibleBounds = viewportController.visibleDocumentTwipRect()
        val fallbacks = tileCache.findFallbackTiles(
            viewId = session.primaryViewId,
            partIndex = snapshot.partIndex,
            bounds = visibleBounds,
            currentZoomMilli = snapshot.zoomMilli,
        )
        if (fallbacks.isNotEmpty()) {
            val docRect = viewportController.documentTwipRectToScreenRect(snapshot.documentSizeTwips)
            clipRect(
                left = docRect.left,
                top = docRect.top,
                right = docRect.right,
                bottom = docRect.bottom,
            ) {
                for (i in fallbacks.indices) {
                    val fallback = fallbacks[i]
                    val image = fallback.imageBitmap ?: continue
                    if (fallback.bitmap?.isRecycled == true) continue
                    val mapped = viewportController.documentTwipRectToScreenRect(fallback.key.tileTwipRect)
                    val dstLeft = mapped.left.roundToInt()
                    val dstTop = mapped.top.roundToInt()
                    val dstW = mapped.right.roundToInt() - dstLeft
                    val dstH = mapped.bottom.roundToInt() - dstTop
                    if (dstW > 0 && dstH > 0) {
                        drawImage(
                            image = image,
                            dstOffset = IntOffset(dstLeft, dstTop),
                            dstSize = IntSize(dstW, dstH),
                            filterQuality = FilterQuality.Low,
                        )
                    }
                }
            }
        }
    }

    // Pass 3: crisp pixel-aligned exact-zoom tiles paint over any fallback backdrop.
    for (i in exactPlacements.indices) {
        val placement = exactPlacements[i]
        val cached = exactTiles[i]
        val image = cached.imageBitmap ?: continue
        if (cached.bitmap?.isRecycled == true) continue
        val tilePx = placement.key.pixelSize
        drawImage(
            image = image,
            dstOffset = IntOffset(placement.screenLeftPx.roundToInt(), placement.screenTopPx.roundToInt()),
            dstSize = IntSize(tilePx, tilePx),
            filterQuality = FilterQuality.None,
        )
    }

    // Self-heal if the OS evicted tiles (e.g. TRIM_MEMORY_BACKGROUND) and resumed straight into draw.
    if (needsTileDispatch) {
        tileScheduler.scheduleDispatch()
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
