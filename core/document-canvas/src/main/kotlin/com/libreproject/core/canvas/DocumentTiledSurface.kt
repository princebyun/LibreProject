package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.view.View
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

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
    showCommentPins: Boolean = true,
    calcState: CalcSpreadsheetState? = null,
    onCalcHeaderResize: (CalcHeaderAxis, Int, Twip) -> Unit = { _, _, _ -> },
    onCalcHeaderTap: (CalcHeaderAxis, Int) -> Unit = { _, _ -> },
    onCalcRevealHidden: (CalcHeaderAxis, IntRange) -> Unit = { _, _ -> },
    onCalcSelectAll: () -> Unit = {},
    /** Set while a formula waits for the address of a cell: a tap then only picks the cell. */
    onCalcCellPick: ((CalcCell) -> Unit)? = null,
    onDocumentDoubleTap: (Twip, Twip) -> Unit = { _, _ -> },
    onDocumentLongPressDrag: (LongPressDragPhase, Twip, Twip) -> Unit = { _, _, _ -> },
    /** The primary button of a mouse or trackpad: press, moves of a drag, release. */
    onDocumentMouse: (
        action: LokEngineGateway.TouchAction,
        xTwip: Twip,
        yTwip: Twip,
        clickCount: Int,
        modifiers: Int,
    ) -> Unit = { _, _, _, _, _ -> },
    onSelectionHandleDrag: (SelectionHandleKind, LokEngineGateway.TouchAction, Twip, Twip) -> Unit = { _, _, _, _ -> },
    onHardwareShortcut: (UnoCommand) -> Unit = {},
    onDocumentEdited: () -> Unit = {},
    onSecondaryContextClick: (screenXPx: Float, screenYPx: Float, xTwip: Twip, yTwip: Twip) -> Unit = { _, _, _, _ -> },
    onDroppedText: (text: String, xTwip: Twip, yTwip: Twip) -> Unit = { _, _, _ -> },
    /**
     * A text file URI was dropped (#26). The receiver must read off the main thread and always
     * invoke [onSourceReleased] once finished.
     */
    onDroppedTextUri: (uriRaw: String, xTwip: Twip, yTwip: Twip, onSourceReleased: () -> Unit) -> Unit =
        { _, _, _, onSourceReleased -> onSourceReleased() },
    /**
     * An image was dropped. The drop's URI read grant stays valid until [onSourceReleased] is called,
     * which the receiver must do once it finished reading the image (or decided not to).
     */
    onDroppedImageUri: (uriRaw: String, xTwip: Twip, yTwip: Twip, onSourceReleased: () -> Unit) -> Unit =
        { _, _, _, onSourceReleased -> onSourceReleased() },
    canvasAccessibilityDescription: String = "",
    canvasAccessibilityStateDescription: String = "",
    canvasAccessibilityActions: List<CustomAccessibilityAction> = emptyList(),
    /** Lets the surrounding screen order its commands after typed input and refocus the canvas. */
    canvasInputBridge: CanvasInputBridge? = null,
    /** Zoom of a newly shown document; `null` fits it to the screen, a sheet starts at 100 %. */
    openZoomMilli: Int? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tileCache = remember(session.sessionId) { HardwareBufferTileCache() }
    val viewportRevision = remember(session.sessionId) { mutableLongStateOf(0L) }
    val tileRevision = remember(session.sessionId) { mutableLongStateOf(0L) }
    var lastViewportHeight by remember(session.sessionId) { mutableIntStateOf(0) }
    /** While `System.nanoTime() <= followCaretUntilNanos`, caret/cell updates auto-scroll into view (#25). */
    val followCaretUntilNanos = remember(session.sessionId) { mutableLongStateOf(0L) }
    var writerPageRects by remember(session.sessionId) { mutableStateOf<List<TwipRect>>(emptyList()) }

    val latestSession by rememberUpdatedState(session)
    val latestViewportController by rememberUpdatedState(viewportController)
    val latestSelectionOverlay by rememberUpdatedState(selectionOverlay)
    val latestOnZoomChanged by rememberUpdatedState(onZoomChanged)
    val latestOnHardwareShortcut by rememberUpdatedState(onHardwareShortcut)
    val latestOnDocumentEdited by rememberUpdatedState(onDocumentEdited)
    val latestOnDocumentTap by rememberUpdatedState(onDocumentTap)
    val latestOnDocumentDoubleTap by rememberUpdatedState(onDocumentDoubleTap)
    val latestOnDocumentLongPressDrag by rememberUpdatedState(onDocumentLongPressDrag)
    val latestOnDocumentMouse by rememberUpdatedState(onDocumentMouse)
    val latestOnSelectionHandleDrag by rememberUpdatedState(onSelectionHandleDrag)
    val latestOnCalcHeaderResize by rememberUpdatedState(onCalcHeaderResize)
    val latestOnCalcHeaderTap by rememberUpdatedState(onCalcHeaderTap)
    val latestOnCalcRevealHidden by rememberUpdatedState(onCalcRevealHidden)
    val latestOnCalcSelectAll by rememberUpdatedState(onCalcSelectAll)
    val latestOnCalcCellPick by rememberUpdatedState(onCalcCellPick)
    val hapticFeedback = LocalHapticFeedback.current
    val latestOnSecondaryContextClick by rememberUpdatedState(onSecondaryContextClick)
    val latestOnDroppedText by rememberUpdatedState(onDroppedText)
    val latestOnDroppedTextUri by rememberUpdatedState(onDroppedTextUri)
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
            familyProvider = { target.family },
            lokEngineGateway = lokEngineGateway,
            scope = scope,
            onHardwareShortcut = { cmd -> if (target.isCurrent) latestOnHardwareShortcut(cmd) },
            onDocumentEdited = { if (target.isCurrent) latestOnDocumentEdited() },
            onCompositionStateChanged = { _, _ -> inputHostViewHolder[0]?.onImeCompositionChanged() },
            onInputActivity = {
                if (target.isCurrent) {
                    followCaretUntilNanos.longValue = System.nanoTime() + CARET_FOLLOW_WINDOW_NANOS
                }
            },
        )
    }

    val inputSequencer = remember(session.sessionId) { CanvasInputSequencer(scope, inputController) }

    val calcSheetGeometry = calcState?.sheetGeometry
    val calcSheetLayout = remember(session.sessionId, calcSheetGeometry) { CalcSheetLayout(calcSheetGeometry) }
    val latestCalcSheetLayout by rememberUpdatedState(calcSheetLayout)
    val editedCellArea = remember(session.sessionId) { EditedCellArea() }
    SideEffect { editedCellArea.update(selectionOverlay) }
    val pressPoint = remember(session.sessionId) {
        { x: Twip, y: Twip ->
            if (latestSession.family == DocumentFamily.CALC) {
                val layout = latestCalcSheetLayout.at(latestViewportController)
                CalcCellButtons.pressPoint(layout, latestSelectionOverlay, editedCellArea.bounds, x, y)
            } else {
                x to y
            }
        }
    }

    val canvasColors = DocumentCanvasColors.current()
    val inputHostView = remember(session.sessionId) {
        LibreInputHostView(
            context = context,
            session = session,
            viewportController = viewportController,
            inputController = inputController,
            // The receiver presses where it was dropped.
            onDroppedText = { text, tx, ty ->
                pressPoint(tx, ty)?.let { (x, y) ->
                    inputSequencer.submitPress { latestOnDroppedText(text, x, y) }
                }
            },
            onDroppedTextUri = { uriRaw, tx, ty, onSourceReleased ->
                val point = pressPoint(tx, ty)
                if (point == null) {
                    onSourceReleased()
                } else {
                    inputSequencer.submitPress { latestOnDroppedTextUri(uriRaw, point.first, point.second, onSourceReleased) }
                }
            },
            onDroppedImageUri = { uriRaw, tx, ty, onSourceReleased ->
                val point = pressPoint(tx, ty)
                if (point == null) {
                    onSourceReleased()
                } else {
                    inputSequencer.submitPress { latestOnDroppedImageUri(uriRaw, point.first, point.second, onSourceReleased) }
                }
            },
            onWindowVisible = { tileScheduler.onWindowVisible() },
            onWindowHidden = { tileScheduler.onWindowHidden() },
        ).also { view ->
            inputHostViewHolder[0] = view
            inputSequencer.onCompositionCommitted = view::restartImeInput
        }
    }

    LaunchedEffect(inputController, selectionOverlay.isCaretVisible) {
        inputController.onTextCursorVisibilityChanged(selectionOverlay.isCaretVisible)
    }

    LaunchedEffect(inputHostView, selectionOverlay) {
        inputHostView.updateSelectionOverlay(selectionOverlay)
    }

    val density = LocalDensity.current

    // Minimal auto-scroll keeping the caret or active Calc cell visible during typing & arrow navigation (#25).
    val activeFocusRect = selectionOverlay.caretRect?.takeIf { selectionOverlay.isCaretVisible }
        ?: selectionOverlay.cellCursor?.bounds
    LaunchedEffect(activeFocusRect) {
        val focus = activeFocusRect ?: return@LaunchedEffect
        if (System.nanoTime() <= followCaretUntilNanos.longValue) {
            latestViewportController.ensureVisible(focus, marginPx = FOCUS_MARGIN_DP * density.density)
        }
    }

    // Fetch Writer page rectangles for the draggable fast scrollbar's page badge (G14).
    LaunchedEffect(session.sessionId, session.documentSizeTwips, session.family, session.runtimeMode) {
        writerPageRects = if (session.family == DocumentFamily.WRITER &&
            session.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        ) {
            lokEngineGateway.getPartPageRectangles(session.sessionId)
        } else {
            emptyList()
        }
    }

    DisposableEffect(canvasInputBridge, inputSequencer) {
        canvasInputBridge?.attach(inputSequencer, focusCanvas = inputHostView::restoreFocusWithoutIme)
        onDispose { canvasInputBridge?.detach(inputSequencer) }
    }

    val showCalcHeaders = session.family == DocumentFamily.CALC && calcState != null
    val contentInsetLeftPx = if (showCalcHeaders) with(density) { CALC_ROW_HEADER_WIDTH_DP.dp.toPx() } else 0f
    val contentInsetTopPx = if (showCalcHeaders) with(density) { CALC_COLUMN_HEADER_HEIGHT_DP.dp.toPx() } else 0f

    LaunchedEffect(viewportController, contentInsetLeftPx, contentInsetTopPx) {
        viewportController.setContentInsets(contentInsetLeftPx, contentInsetTopPx)
    }

    val applyFrozenPanes by rememberUpdatedState {
        if (calcState != null) {
            calcSheetLayout.applyFrozenPanes(calcState, viewportController)
        } else {
            viewportController.setFrozenArea(Twip.ZERO, Twip.ZERO)
        }
    }
    LaunchedEffect(viewportController, calcSheetLayout, calcState?.frozenColumnCount, calcState?.frozenRowCount) {
        applyFrozenPanes()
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
        val startZoomMilli = openZoomMilli
            ?: TwipConverter.ZOOM_100_MILLI.takeIf { session.family == DocumentFamily.CALC }
        viewportController.configureDocument(
            documentSizeTwips = session.documentSizeTwips,
            partIndex = canvasPartIndex(session, session.currentPartIndex),
            fitToWidth = isNewSession && startZoomMilli == null,
            resetScroll = isNewSession,
            initialZoomMilli = startZoomMilli.takeIf { isNewSession },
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
                        tileScheduler.invalidateTiles(
                            partIndex = canvasPartIndex(latestSession, event.partIndex),
                            dirtyRect = event.dirtyRect,
                            sequence = event.sequence,
                        )
                    }
                    is LokCallbackEvent.DocumentSizeOrPartsChanged -> {
                        latestViewportController.configureDocument(
                            documentSizeTwips = event.sizeTwips,
                            partIndex = canvasPartIndex(latestSession, event.currentPart),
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
            // Rounded cell sizes differ per zoom, and so does the frozen area.
            applyFrozenPanes()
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

    val gestures = remember(session.sessionId) {
        DocumentPointerGestures(
            context = context,
            scope = scope,
            flingState = flingState,
            tileScheduler = tileScheduler,
            inputSequencer = inputSequencer,
            inputHostView = inputHostView,
            hapticFeedback = hapticFeedback,
            viewport = { latestViewportController },
            session = { latestSession },
            selectionOverlay = { latestSelectionOverlay },
            pressPoint = pressPoint,
            callbacks = object : DocumentGestureCallbacks {
                override fun onZoomChanged(zoomMilli: Int) = latestOnZoomChanged(zoomMilli)
                override fun onTap(xTwip: Twip, yTwip: Twip) = latestOnDocumentTap(xTwip, yTwip)
                override fun onDoubleTap(xTwip: Twip, yTwip: Twip) = latestOnDocumentDoubleTap(xTwip, yTwip)
                override fun onLongPressDrag(phase: LongPressDragPhase, xTwip: Twip, yTwip: Twip) =
                    latestOnDocumentLongPressDrag(phase, xTwip, yTwip)
                override fun onMouse(
                    action: LokEngineGateway.TouchAction,
                    xTwip: Twip,
                    yTwip: Twip,
                    clickCount: Int,
                    modifiers: Int,
                ) = latestOnDocumentMouse(action, xTwip, yTwip, clickCount, modifiers)
                override fun onSecondaryContextClick(screenXPx: Float, screenYPx: Float, xTwip: Twip, yTwip: Twip) =
                    latestOnSecondaryContextClick(screenXPx, screenYPx, xTwip, yTwip)
                override fun onPickCell(xTwip: Twip, yTwip: Twip): Boolean {
                    val pick = latestOnCalcCellPick ?: return false
                    latestCalcSheetLayout.cellAt(xTwip, yTwip, latestViewportController)?.let(pick)
                    return true
                }
            },
            onUserViewportInteraction = { followCaretUntilNanos.longValue = 0L },
        )
    }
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
                if (canvasAccessibilityActions.isNotEmpty()) customActions = canvasAccessibilityActions
            }
            .pointerHoverIcon(gestures.hoverIcon)
            .documentPointerGestures(session.sessionId, gestures),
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
                sheetLayout = calcSheetLayout,
                selectionOverlay = selectionOverlay,
                viewportController = viewportController,
                viewportRevisionProvider = { viewportRevision.longValue },
                isReadOnly = session.isReadOnly,
                onHeaderResize = { axis, index, size ->
                    inputSequencer.submit { latestOnCalcHeaderResize(axis, index, size) }
                },
                onHeaderTap = { axis, index -> inputSequencer.submitPress { latestOnCalcHeaderTap(axis, index) } },
                onRevealHidden = { axis, hidden -> inputSequencer.submit { latestOnCalcRevealHidden(axis, hidden) } },
                onSelectAll = { inputSequencer.submitPress { latestOnCalcSelectAll() } },
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Notes pages and master slides have no comments of their own.
        val pinnedComments = remember(comments, session.parts, session.currentPartIndex, showCommentPins) {
            val part = session.parts.getOrNull(session.currentPartIndex)
            if (showCommentPins) comments.filter { it.isOn(part) } else emptyList()
        }
        if (pinnedComments.isNotEmpty()) {
            CommentPinsOverlay(
                comments = pinnedComments,
                selectedCommentId = selectedCommentId,
                viewportController = viewportController,
                viewportRevisionProvider = { viewportRevision.longValue },
                onCommentPinClick = onCommentPinClick,
                modifier = Modifier.fillMaxSize(),
                cellRectOf = { calcSheetLayout.cellRect(it, viewportController) },
            )
        }
        DocumentFastScrollbar(
            viewportController = viewportController,
            viewportRevisionProvider = { viewportRevision.longValue },
            pageRects = writerPageRects,
            onStartDrag = {
                followCaretUntilNanos.longValue = 0L
                flingState.cancel()
            },
            modifier = Modifier.align(Alignment.CenterEnd),
        )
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

/**
 * The part the canvas shows. To the full engine a Writer document is one long canvas: its "part" is only the page the
 * cursor is on, and the engine reports every repaint as part 0. Taking a page for another part would
 * throw the view back to the start whenever the cursor changes pages, and miss those repaints. The
 * preview engine draws each page by itself.
 */
internal fun canvasPartIndex(session: DocumentSession, partIndex: Int): Int {
    val isOneCanvas = session.family == DocumentFamily.WRITER && session.runtimeMode == EngineRuntimeMode.FULL_LIBREOFFICE_KIT
    return if (isOneCanvas) 0 else partIndex
}

/** Space kept between the kept-in-view caret/cell and the canvas edge. */
internal const val FOCUS_MARGIN_DP = 24f

/** How long after keyboard/IME input the canvas auto-scrolls to follow caret/cell updates (#25). */
private const val CARET_FOLLOW_WINDOW_NANOS = 1_500_000_000L
