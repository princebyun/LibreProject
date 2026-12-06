package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.viewinterop.AndroidView
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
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
    val latestSelectionOverlay by rememberUpdatedState(selectionOverlay)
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

    val inputController = remember(session.sessionId) {
        LokInputController(
            sessionIdProvider = { latestSession.sessionId },
            viewIdProvider = { latestSession.primaryViewId },
            isReadOnlyProvider = { latestSession.isReadOnly },
            lokEngineGateway = lokEngineGateway,
            scope = scope,
            onHardwareShortcut = { cmd -> latestOnHardwareShortcut(cmd) },
            onDocumentEdited = { latestOnDocumentEdited() },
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
            inputSequencer.onCompositionCommitted = view::restartImeInput
            view.focusRectProvider = {
                val overlay = latestSelectionOverlay
                overlay.caretRect?.takeIf { overlay.isCaretVisible } ?: overlay.cellCursor?.bounds
            }
        }
    }

    DisposableEffect(canvasInputBridge, inputSequencer) {
        canvasInputBridge?.attach(inputSequencer, focusCanvas = surfaceView::restoreFocusWithoutIme)
        onDispose { canvasInputBridge?.detach(inputSequencer) }
    }

    LaunchedEffect(session.currentPartIndex, session.documentSizeTwips, session.isReadOnly) {
        viewportController.configureDocument(
            documentSizeTwips = session.documentSizeTwips,
            partIndex = session.currentPartIndex,
            fitToWidth = false,
        )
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
                        viewportController.configureDocument(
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

    DisposableEffect(session.sessionId, viewportController, tileCache) {
        viewportController.setRevisionListener {
            viewportRevision.longValue += 1L
        }
        val trimCallbacks = object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                val visibleKeys = viewportController
                    .computeTileGrid(latestSession.primaryViewId, includePrefetchRing = false)
                    .mapTo(HashSet()) { it.key }
                tileCache.trimForMemoryLevel(level, visibleKeys)
                scope.launch {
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
            viewportController.setRevisionListener(null)
            surfaceView.dismissMagnifier()
            surfaceView.hideSoftKeyboard()
            inputSequencer.close()
            inputController.close()
            tileCache.clearAll()
        }
    }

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
                                        val (tx, ty) = viewportController.screenPointToDocumentTwips(pos.x, pos.y)
                                        change.consume()
                                        inputSequencer.submit { latestOnSecondaryContextClick(pos.x, pos.y, tx, ty) }
                                    }
                                }
                            }
                            PointerEventType.Enter,
                            PointerEventType.Move -> {
                                val pos = event.changes.firstOrNull()?.position
                                if (pos != null) {
                                    val (tx, ty) = viewportController.screenPointToDocumentTwips(pos.x, pos.y)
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
                detectTransformGestures { centroid, pan, zoom, _ ->
                    if (zoom != 1f) {
                        val updated = viewportController.zoomAt(zoom, centroid.x, centroid.y)
                        onZoomChanged(updated.zoomMilli)
                    }
                    if (pan.x != 0f || pan.y != 0f) {
                        viewportController.panBy(pan.x, pan.y)
                    }
                    surfaceView.onViewportTransformed()
                }
            }
            .pointerInput(session.sessionId) {
                detectTapGestures(
                    onDoubleTap = { offset ->
                        val (tx, ty) = viewportController.screenPointToDocumentTwips(offset.x, offset.y)
                        val graphicBounds = latestSelectionOverlay.graphicSelection?.bounds
                        val hitGraphicOrOle = graphicBounds != null &&
                            !graphicBounds.isEmpty &&
                            tx.value in graphicBounds.x.value..graphicBounds.right.value &&
                            ty.value in graphicBounds.y.value..graphicBounds.bottom.value
                        if (hitGraphicOrOle && !latestSession.isReadOnly) {
                            inputSequencer.submit { latestOnDocumentDoubleTap(tx, ty) }
                            surfaceView.requestFocusAndShowIme()
                        } else {
                            val currentZoom = viewportController.currentSnapshot().zoomMilli
                            val targetFactor = if (currentZoom < 1500) 1.6f else 0.625f
                            val updated = viewportController.zoomAt(targetFactor, offset.x, offset.y)
                            onZoomChanged(updated.zoomMilli)
                            surfaceView.onViewportTransformed()
                        }
                    },
                    onTap = { offset ->
                        val (tx, ty) = viewportController.screenPointToDocumentTwips(offset.x, offset.y)
                        inputSequencer.submit { latestOnDocumentTap(tx, ty) }
                        if (!latestSession.isReadOnly) {
                            surfaceView.requestFocusAndShowIme()
                        }
                    },
                )
            }
            // Innermost, so it sees moves before pan/zoom and the tap detector: once the long press
            // fired, it consumes the drag and both of those give the gesture up.
            .pointerInput(session.sessionId) {
                var lastPoint = Offset.Zero
                fun sendLongPress(phase: LongPressDragPhase, point: Offset) {
                    val (tx, ty) = viewportController.screenPointToDocumentTwips(point.x, point.y)
                    inputSequencer.submit { latestOnDocumentLongPressDrag(phase, tx, ty) }
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = { offset ->
                        lastPoint = offset
                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                        sendLongPress(LongPressDragPhase.START, offset)
                        surfaceView.showMagnifier(offset.x, offset.y)
                    },
                    onDrag = { change, _ ->
                        lastPoint = change.position
                        sendLongPress(LongPressDragPhase.MOVE, change.position)
                        surfaceView.showMagnifier(change.position.x, change.position.y)
                    },
                    onDragEnd = {
                        surfaceView.dismissMagnifier()
                        sendLongPress(LongPressDragPhase.END, lastPoint)
                    },
                    onDragCancel = {
                        surfaceView.dismissMagnifier()
                        sendLongPress(LongPressDragPhase.CANCEL, lastPoint)
                    },
                )
            },
    ) {
        AndroidView(
            factory = { surfaceView },
            modifier = Modifier.fillMaxSize(),
            update = { view -> view.setCanvasColors(canvasColors) },
        )
        SelectionOverlayCanvas(
            overlay = selectionOverlay,
            viewportController = viewportController,
            viewportRevisionProvider = { viewportRevision.longValue },
            onHandleDrag = { handle, action, tx, ty ->
                inputSequencer.submit { latestOnSelectionHandleDrag(handle, action, tx, ty) }
            },
            onMagnifierUpdate = { xPx, yPx -> surfaceView.showMagnifier(xPx, yPx) },
            onMagnifierDismiss = { surfaceView.dismissMagnifier() },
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
    val baseDpi = remember(density) { (density.density * 96f).coerceAtLeast(96f) }
    return remember(baseDpi) { ViewportController(dpi = baseDpi) }
}

/** Space kept between the kept-in-view caret/cell and the canvas edge. */
internal const val FOCUS_MARGIN_DP = 24f
