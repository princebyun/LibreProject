package com.libreproject.core.canvas

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.text.InputType
import android.view.Choreographer
import android.view.DragEvent
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Magnifier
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
import androidx.compose.ui.graphics.toArgb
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
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import java.util.Collections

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

private class TileInvalidation(val sequence: Long, val partIndex: Int, val dirtyRect: TwipRect?)

private const val MAX_TRACKED_INVALIDATIONS = 64

private class LibreTiledSurfaceView(
    context: Context,
    @Volatile private var session: DocumentSession,
    private val lokEngineGateway: LokEngineGateway,
    private val viewportController: ViewportController,
    private val tileCache: HardwareBufferTileCache,
    private val inputController: LokInputController,
    private val scope: CoroutineScope,
    private val onDroppedText: (String, Twip, Twip) -> Unit,
    private val onDroppedImageUri: (String, Twip, Twip, () -> Unit) -> Unit,
) : SurfaceView(context), SurfaceHolder.Callback, View.OnDragListener {

    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<TileKey>())
    private val placeholderPaint = Paint().apply {
        color = DocumentCanvasColors.Light.tilePlaceholder.toArgb()
        style = Paint.Style.FILL
    }
    private val tileBorderPaint = Paint().apply {
        color = DocumentCanvasColors.Light.tileBorder.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }

    @Volatile
    private var deskBackgroundColor = DocumentCanvasColors.Light.desk.toArgb()

    /** Applies the theme's desk/placeholder colours (light or dark) and repaints if they changed. */
    fun setCanvasColors(colors: DocumentCanvasColors) {
        val desk = colors.desk.toArgb()
        val placeholder = colors.tilePlaceholder.toArgb()
        val border = colors.tileBorder.toArgb()
        if (desk == deskBackgroundColor && placeholder == placeholderPaint.color && border == tileBorderPaint.color) return
        deskBackgroundColor = desk
        placeholderPaint.color = placeholder
        tileBorderPaint.color = border
        requestRedrawAndTiles()
    }

    @Volatile
    private var surfaceReady = false
    private var magnifier: Magnifier? = null

    /** Where the user is working (caret or active cell), kept in view when the canvas shrinks. */
    var focusRectProvider: (() -> TwipRect?)? = null
    private var lastSurfaceHeight = 0

    // Frame coalescing and tile staleness; touched on the main thread only.
    private val choreographer = Choreographer.getInstance()
    private var frameScheduled = false
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        renderFrame()
    }
    private var invalidationSequence = 0L
    private val recentInvalidations = ArrayDeque<TileInvalidation>()

    init {
        holder.addCallback(this)
        setZOrderMediaOverlay(false)
        isFocusable = true
        isFocusableInTouchMode = true
        setOnDragListener(this)
    }

    override fun onDrag(view: View, event: DragEvent): Boolean {
        if (session.isReadOnly) return false
        return when (event.action) {
            DragEvent.ACTION_DRAG_STARTED -> {
                val desc = event.clipDescription ?: return false
                desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                    desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML) ||
                    desc.hasMimeType(ClipDescription.MIMETYPE_TEXT_URILIST) ||
                    (0 until desc.mimeTypeCount).any { desc.getMimeType(it).startsWith("image/") }
            }
            DragEvent.ACTION_DRAG_ENTERED,
            DragEvent.ACTION_DRAG_LOCATION,
            DragEvent.ACTION_DRAG_EXITED,
            DragEvent.ACTION_DRAG_ENDED -> true
            DragEvent.ACTION_DROP -> {
                val clipData = event.clipData ?: return false
                val desc = event.clipDescription
                val hasImageMime = desc != null &&
                    (0 until desc.mimeTypeCount).any { desc.getMimeType(it).startsWith("image/") }
                val (tx, ty) = viewportController.screenPointToDocumentTwips(event.x, event.y)
                val dragPermissions = findHostActivity(context)?.requestDragAndDropPermissions(event)
                // Image copies run after this callback returns, so the grant is released only when the
                // handler and every image copy let go of it (it would otherwise expire mid-copy).
                val grant = SharedReleaseLatch { dragPermissions?.release() }
                val handlerHold = grant.acquire()
                var handled = false
                try {
                    for (i in 0 until clipData.itemCount) {
                        val item = clipData.getItemAt(i)
                        val itemUri = item.uri
                        if (itemUri != null && (hasImageMime || isLikelyImageUri(itemUri.toString()))) {
                            onDroppedImageUri(itemUri.toString(), tx, ty, grant.acquire())
                            handled = true
                        } else {
                            val text = item.coerceToText(context)?.toString().orEmpty()
                            if (text.isNotBlank()) {
                                onDroppedText(text, tx, ty)
                                handled = true
                            }
                        }
                    }
                } finally {
                    handlerHold()
                }
                handled
            }
            else -> false
        }
    }

    fun startCrossWindowTextDrag(selectedText: String): Boolean {
        if (selectedText.isBlank()) return false
        val clip = ClipData.newPlainText("LibreSelection", selectedText)
        return startDragAndDrop(
            clip,
            DragShadowBuilder(this),
            null,
            View.DRAG_FLAG_GLOBAL,
        )
    }

    private fun findHostActivity(ctx: Context): Activity? {
        var current: Context? = ctx
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun isLikelyImageUri(uriRaw: String): Boolean {
        val lower = uriRaw.lowercase()
        return lower.endsWith(".png") ||
            lower.endsWith(".jpg") ||
            lower.endsWith(".jpeg") ||
            lower.endsWith(".webp") ||
            lower.endsWith(".gif") ||
            lower.endsWith(".svg") ||
            lower.contains("image")
    }

    fun updateSession(updated: DocumentSession) {
        session = updated
    }

    override fun onCheckIsTextEditor(): Boolean = !session.isReadOnly

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (session.isReadOnly) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        return LokInputConnection(targetView = this, controller = inputController)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (inputController.onKeyEvent(event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (inputController.onKeyEvent(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    fun requestFocusAndShowIme() {
        if (session.isReadOnly) return
        if (!hasFocus()) {
            requestFocus()
        }
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Drops the IME's own composing state after the canvas committed the composition itself. */
    fun restartImeInput() {
        if (session.isReadOnly) return
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.restartInput(this)
    }

    /** Gives keyboard focus back to the document (hardware keyboard input) without opening the soft keyboard. */
    fun restoreFocusWithoutIme() {
        if (!hasFocus()) {
            requestFocus()
        }
    }

    fun hideSoftKeyboard() {
        inputController.onFinishComposingText()
        val token = windowToken ?: return
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(token, 0)
    }

    fun showMagnifier(xPx: Float, yPx: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !surfaceReady) return
        val activeMagnifier = magnifier ?: createMagnifier().also { magnifier = it }
        activeMagnifier?.show(xPx, yPx)
    }

    fun dismissMagnifier() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            magnifier?.dismiss()
        }
    }

    private fun createMagnifier(): Magnifier? {
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                Magnifier.Builder(this)
                    .setInitialZoom(1.75f)
                    .setCornerRadius(24f)
                    .build()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> {
                @Suppress("DEPRECATION")
                Magnifier(this)
            }
            else -> null
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        requestRedrawAndTiles()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val shrank = lastSurfaceHeight in (height + 1)..Int.MAX_VALUE
        lastSurfaceHeight = height
        viewportController.updateViewportSize(width, height, fitWidthIfUnset = true)
        surfaceReady = true
        // The keyboard (or a bar above it) took space: bring the caret / active cell back into view.
        val focus = if (shrank) focusRectProvider?.invoke() else null
        if (focus != null) {
            viewportController.ensureVisible(focus, marginPx = FOCUS_MARGIN_DP * resources.displayMetrics.density)
            onViewportTransformed()
        } else {
            requestRedrawAndTiles()
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        if (frameScheduled) {
            choreographer.removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        dismissMagnifier()
    }

    fun onViewportTransformed() {
        val snap = viewportController.currentSnapshot()
        lokEngineGateway.cancelPendingTiles(
            sessionId = session.sessionId,
            keepZoomMilli = snap.zoomMilli,
            visibleBounds = viewportController.visibleDocumentTwipRect(),
        )
        requestRedrawAndTiles()
    }

    /**
     * Asks for one redraw on the next vsync. Pan/zoom gestures and tile completions arrive many
     * times per frame (120 Hz input, a burst of finished tiles); coalescing them keeps it to a single
     * draw and a single tile-request pass per frame instead of one per event.
     */
    fun requestRedrawAndTiles() {
        if (!surfaceReady || frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    /** Drops cached tiles in [dirtyRect] and marks tiles still rendering there as stale. */
    fun invalidateTiles(partIndex: Int, dirtyRect: TwipRect?) {
        tileCache.invalidate(partIndex, dirtyRect)
        invalidationSequence++
        recentInvalidations.addLast(TileInvalidation(invalidationSequence, partIndex, dirtyRect))
        while (recentInvalidations.size > MAX_TRACKED_INVALIDATIONS) recentInvalidations.removeFirst()
        requestRedrawAndTiles()
    }

    private fun renderFrame() {
        if (!surfaceReady) return
        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = true)
        drawFrame(placements)

        for (placement in placements) {
            if (tileCache.get(placement.key) != null) continue
            if (!inFlightKeys.add(placement.key)) continue

            val requestedAt = invalidationSequence
            scope.launch {
                try {
                    val buffer = tileCache.allocateBuffer(placement.key.pixelSize)
                    val renderRes = lokEngineGateway.renderTileToHardwareBuffer(
                        sessionId = session.sessionId,
                        key = placement.key,
                        buffer = buffer,
                        isSpeculativePrefetch = placement.isPrefetch,
                    )
                    if (renderRes.isSuccess && !invalidatedSince(requestedAt, placement.key)) {
                        tileCache.put(placement.key, buffer)
                        if (!placement.isPrefetch) requestRedrawAndTiles()
                    } else {
                        if (!buffer.isClosed) buffer.close()
                        // Painted before the area changed: request it again with the new content.
                        if (renderRes.isSuccess) requestRedrawAndTiles()
                    }
                } finally {
                    inFlightKeys.remove(placement.key)
                }
            }
        }
    }

    private fun invalidatedSince(sequence: Long, key: TileKey): Boolean {
        if (invalidationSequence == sequence) return false
        val oldestTracked = recentInvalidations.firstOrNull()?.sequence ?: return true
        if (oldestTracked > sequence + 1) return true // older entries were dropped: assume stale
        return recentInvalidations.any { inv ->
            inv.sequence > sequence &&
                inv.partIndex == key.partIndex &&
                (inv.dirtyRect == null || inv.dirtyRect.intersects(key.tileTwipRect))
        }
    }

    private fun drawFrame(placements: List<TilePlacement>) {
        if (!surfaceReady) return
        val canvas = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                holder.lockHardwareCanvas()
            } else {
                holder.lockCanvas()
            }
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            canvas.drawColor(deskBackgroundColor)
            val dst = RectF()
            for (placement in placements) {
                if (placement.isPrefetch) continue
                val size = placement.key.pixelSize.toFloat()
                dst.set(
                    placement.screenLeftPx,
                    placement.screenTopPx,
                    placement.screenLeftPx + size,
                    placement.screenTopPx + size,
                )
                val cached = tileCache.get(placement.key)
                val bmp = cached?.bitmap
                if (bmp != null && !bmp.isRecycled) {
                    canvas.drawBitmap(bmp, null, dst, null)
                } else {
                    canvas.drawRect(dst, placeholderPaint)
                    canvas.drawRect(dst, tileBorderPaint)
                }
            }
        } finally {
            try {
                holder.unlockCanvasAndPost(canvas)
            } catch (_: Throwable) {
                // Surface released concurrently while posting frame.
            }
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
private const val FOCUS_MARGIN_DP = 24f
