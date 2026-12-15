package com.libreproject.core.canvas

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.text.InputType
import android.view.Choreographer
import android.view.DragEvent
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Magnifier
import androidx.compose.ui.graphics.toArgb
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Collections

private class TileInvalidation(val sequence: Long, val partIndex: Int, val dirtyRect: TwipRect?)

private const val MAX_TRACKED_INVALIDATIONS = 64

/**
 * Hardware-accelerated document tile compositor implemented as a standard Android [View].
 *
 * Drawing inside the Activity's primary HWUI `HardwareRenderer` (rather than a `SurfaceView`'s
 * separate SurfaceFlinger window + `lockHardwareCanvas`) eliminates punch-hole black flashes and
 * `BLASTBufferQueue` buffer rejections during keyboard/sheet/panel resizes while still performing
 * 60/120fps pan and pinch-zoom with zero Compose recompositions.
 */
internal class LibreTiledSurfaceView(
    context: Context,
    @Volatile private var session: DocumentSession,
    private val lokEngineGateway: LokEngineGateway,
    @Volatile private var viewportController: ViewportController,
    private val tileCache: HardwareBufferTileCache,
    private val inputController: LokInputController,
    private val scope: CoroutineScope,
    private val onDroppedText: (String, Twip, Twip) -> Unit,
    private val onDroppedImageUri: (String, Twip, Twip, () -> Unit) -> Unit,
) : View(context), View.OnDragListener {

    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<TileKey>())
    private val failedTileKeys = Collections.synchronizedSet(mutableSetOf<TileKey>())
    private val placeholderPaint = Paint().apply {
        color = DocumentCanvasColors.Light.tilePlaceholder.toArgb()
        style = Paint.Style.FILL
    }
    private val tileBorderPaint = Paint().apply {
        color = DocumentCanvasColors.Light.tileBorder.toArgb()
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val fallbackTilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val anchorMatrix = Matrix()
    private val anchorLocation = IntArray(2)
    private var latestSelectionOverlay = SelectionOverlayState()
    private var monitorCursorUpdates = false
    private var lastReportedSelection: ImeSelectionSnapshot? = null
    private var lastReportedAnchorKey: String? = null
    private var lastCancelledZoomMilli: Int = -1
    private var lastCancelledPrefetchBounds: TwipRect = TwipRect.EMPTY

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
    private var viewAttached = false
    private var magnifier: Magnifier? = null

    /** Where the user is working (caret or active cell), kept in view when the canvas shrinks. */
    var focusRectProvider: (() -> TwipRect?)? = null
    private var lastSurfaceHeight = 0

    // Frame coalescing and tile staleness; touched on the main thread only.
    private val choreographer = Choreographer.getInstance()
    private var frameScheduled = false
    private val frameCallback = Choreographer.FrameCallback {
        frameScheduled = false
        dispatchMissingTilesAndInvalidate()
    }

    private var invalidationSequence = 0L
    private val recentInvalidations = ArrayDeque<TileInvalidation>()
    private val reusableDrawRect = RectF()

    init {
        setWillNotDraw(false)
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
        failedTileKeys.clear()
    }

    fun updateViewportController(updated: ViewportController) {
        if (viewportController === updated) return
        viewportController = updated
        onViewportTransformed()
    }

    override fun onCheckIsTextEditor(): Boolean = !session.isReadOnly

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (session.isReadOnly) return null
        val sel = computeImeSelectionSnapshot(inputController.activeComposingText, inputController.isComposingNow)
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        outAttrs.imeOptions = EditorInfo.IME_ACTION_NONE or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI or
            EditorInfo.IME_FLAG_NO_FULLSCREEN
        outAttrs.initialSelStart = sel.selectionStart
        outAttrs.initialSelEnd = sel.selectionEnd
        return LokInputConnection(
            targetView = this,
            controller = inputController,
            onRequestCursorUpdates = ::handleRequestCursorUpdates,
        )
    }

    /** Updates the IME selection / CursorAnchorInfo when engine caret or cell cursor moves. */
    fun updateSelectionOverlay(overlay: SelectionOverlayState) {
        latestSelectionOverlay = overlay
        if (session.isReadOnly || !hasFocus()) return
        pushImeSelectionUpdate(force = false)
        if (monitorCursorUpdates) {
            pushCursorAnchorInfo(force = false)
        }
    }

    /** Updates IMM selection/composing indices immediately as Hangul/CJK preedit state changes. */
    fun onImeCompositionChanged() {
        if (session.isReadOnly || !hasFocus()) return
        pushImeSelectionUpdate(force = false)
        if (monitorCursorUpdates) {
            pushCursorAnchorInfo(force = false)
        }
    }

    private fun handleRequestCursorUpdates(cursorUpdateMode: Int): Boolean {
        if (session.isReadOnly) {
            monitorCursorUpdates = false
            return false
        }
        monitorCursorUpdates = (cursorUpdateMode and InputConnection.CURSOR_UPDATE_MONITOR) != 0
        if ((cursorUpdateMode and InputConnection.CURSOR_UPDATE_IMMEDIATE) != 0) {
            pushCursorAnchorInfo(force = true)
        }
        return true
    }

    private fun pushImeSelectionUpdate(force: Boolean) {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return
        val snap = computeImeSelectionSnapshot(inputController.activeComposingText, inputController.isComposingNow)
        if (!force && snap == lastReportedSelection) return
        lastReportedSelection = snap
        imm.updateSelection(this, snap.selectionStart, snap.selectionEnd, snap.candidatesStart, snap.candidatesEnd)
    }

    private fun pushCursorAnchorInfo(force: Boolean) {
        if (session.isReadOnly || !isAttachedToWindow) return
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return
        val focusTwips = latestSelectionOverlay.caretRect?.takeIf { latestSelectionOverlay.isCaretVisible }
            ?: latestSelectionOverlay.cellCursor?.bounds
            ?: return
        val screenRect = viewportController.documentTwipRectToScreenRect(focusTwips)
        val minHeightPx = 16f * resources.displayMetrics.density
        val geom = computeCursorAnchorGeometry(screenRect, width, height, minHeightPx)
        getLocationOnScreen(anchorLocation)
        val sel = computeImeSelectionSnapshot(inputController.activeComposingText, inputController.isComposingNow)
        val dedupKey = "${anchorLocation[0]},${anchorLocation[1]}:${geom.horizontalPx.toInt()},${geom.topPx.toInt()},${geom.bottomPx.toInt()},${geom.isVisible}:${sel.selectionStart},${sel.candidatesEnd}:${inputController.activeComposingText}"
        if (!force && dedupKey == lastReportedAnchorKey) return
        lastReportedAnchorKey = dedupKey

        anchorMatrix.reset()
        anchorMatrix.setTranslate(anchorLocation[0].toFloat(), anchorLocation[1].toFloat())
        val builder = CursorAnchorInfo.Builder()
            .setMatrix(anchorMatrix)
            .setSelectionRange(sel.selectionStart, sel.selectionEnd)
            .setInsertionMarkerLocation(
                geom.horizontalPx,
                geom.topPx,
                geom.bottomPx,
                geom.bottomPx,
                if (geom.isVisible) CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION else CursorAnchorInfo.FLAG_HAS_INVISIBLE_REGION,
            )
        if (inputController.isComposingNow && inputController.activeComposingText.isNotEmpty()) {
            builder.setComposingText(0, inputController.activeComposingText)
        }
        imm.updateCursorAnchorInfo(this, builder.build())
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // A dead key pressed here must not combine with a letter typed after focus comes back.
        if (!gainFocus) {
            monitorCursorUpdates = false
            lastReportedSelection = null
            lastReportedAnchorKey = null
            inputController.dropPendingDeadKey()
        }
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
        lastReportedSelection = null
        lastReportedAnchorKey = null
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
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || !viewAttached || width <= 0 || height <= 0) return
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewAttached = true
        if (width > 0 && height > 0) {
            tileCache.adaptCapacityForViewport(width, height)
            viewportController.updateViewportSize(width, height, fitWidthIfUnset = true)
            dispatchMissingTilesAndInvalidate()
        } else {
            requestRedrawAndTiles()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val shrank = lastSurfaceHeight in (h + 1)..Int.MAX_VALUE
        lastSurfaceHeight = h
        tileCache.adaptCapacityForViewport(w, h)
        viewportController.updateViewportSize(w, h, fitWidthIfUnset = true)
        // The keyboard (or a bar above it) took space: bring the caret / active cell back into view.
        val focus = if (shrank) focusRectProvider?.invoke() else null
        if (focus != null) {
            viewportController.ensureVisible(focus, marginPx = FOCUS_MARGIN_DP * resources.displayMetrics.density)
            onViewportTransformed()
        } else {
            dispatchMissingTilesAndInvalidate()
        }
        if (monitorCursorUpdates && hasFocus() && !session.isReadOnly) {
            pushCursorAnchorInfo(force = false)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && viewAttached) {
            // Re-fetch tiles if the OS evicted the cache via TRIM_MEMORY_BACKGROUND while stopped.
            failedTileKeys.clear()
            requestRedrawAndTiles()
        }
    }

    override fun onDetachedFromWindow() {
        viewAttached = false
        monitorCursorUpdates = false
        lastReportedAnchorKey = null
        if (frameScheduled) {
            choreographer.removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        dismissMagnifier()
        super.onDetachedFromWindow()
    }

    fun onViewportTransformed() {
        failedTileKeys.clear()
        val snap = viewportController.currentSnapshot()
        // Keep the 1-tile prefetch ring alive while panning so prefetched buffers are not cancelled every frame.
        val prefetchBounds = viewportController.prefetchDocumentTwipRect(ringTiles = 1)
        if (snap.zoomMilli != lastCancelledZoomMilli || prefetchBounds != lastCancelledPrefetchBounds) {
            lastCancelledZoomMilli = snap.zoomMilli
            lastCancelledPrefetchBounds = prefetchBounds
            lokEngineGateway.cancelPendingTiles(
                sessionId = session.sessionId,
                keepZoomMilli = snap.zoomMilli,
                visibleBounds = prefetchBounds,
            )
        }
        requestRedrawAndTiles()
    }

    /**
     * Asks for one redraw on the next vsync. Pan/zoom gestures and tile completions arrive many
     * times per frame (120 Hz input, a burst of finished tiles); coalescing them keeps it to a single
     * draw and a single tile-request pass per frame instead of one per event.
     */
    fun requestRedrawAndTiles() {
        if (!viewAttached || frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    /** Drops cached tiles in [dirtyRect] and marks tiles still rendering there as stale. */
    fun invalidateTiles(partIndex: Int, dirtyRect: TwipRect?) {
        tileCache.invalidate(partIndex, dirtyRect)
        failedTileKeys.clear()
        invalidationSequence++
        recentInvalidations.addLast(TileInvalidation(invalidationSequence, partIndex, dirtyRect))
        while (recentInvalidations.size > MAX_TRACKED_INVALIDATIONS) recentInvalidations.removeFirst()
        requestRedrawAndTiles()
    }

    private fun isCurrentlyVisible(key: TileKey): Boolean {
        val snap = viewportController.currentSnapshot()
        if (key.partIndex != snap.partIndex || key.zoomMilli != snap.zoomMilli) return false
        return key.tileTwipRect.intersects(viewportController.visibleDocumentTwipRect())
    }

    private fun dispatchMissingTilesAndInvalidate() {
        if (!viewAttached) return
        val snap = viewportController.currentSnapshot()
        if (snap.viewportWidthPx > 0 && snap.viewportHeightPx > 0) {
            tileCache.adaptCapacityForViewport(snap.viewportWidthPx, snap.viewportHeightPx)
        }
        invalidate()
        if (monitorCursorUpdates && hasFocus() && !session.isReadOnly) {
            pushCursorAnchorInfo(force = false)
        }

        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = true)
        val useHardwareBuffer = TileRenderingStrategy.usesHardwareBufferTiles(Build.VERSION.SDK_INT)
        for (placement in placements) {
            if (tileCache.get(placement.key) != null) continue
            if (!inFlightKeys.add(placement.key)) continue

            val requestedAt = invalidationSequence
            scope.launch {
                try {
                    if (useHardwareBuffer) {
                        val buffer = tileCache.acquireBuffer(placement.key.pixelSize)
                        var bufferConsumed = false
                        try {
                            val renderRes = lokEngineGateway.renderTileToHardwareBuffer(
                                sessionId = session.sessionId,
                                key = placement.key,
                                buffer = buffer,
                                isSpeculativePrefetch = placement.isPrefetch,
                            )
                            if (renderRes.isSuccess && !invalidatedSince(requestedAt, placement.key)) {
                                bufferConsumed = true
                                failedTileKeys.remove(placement.key)
                                val cached = tileCache.put(placement.key, buffer)
                                if (cached != null && (!placement.isPrefetch || isCurrentlyVisible(placement.key))) {
                                    requestRedrawAndTiles()
                                }
                            } else if (renderRes.isSuccess) {
                                // Painted before the area changed: request it again with the new content.
                                requestRedrawAndTiles()
                            } else {
                                failedTileKeys.add(placement.key)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } finally {
                            if (!bufferConsumed) tileCache.recycleBuffer(buffer)
                        }
                    } else {
                        val bitmap = tileCache.acquireSoftwareBitmap(placement.key.pixelSize)
                        var committed = false
                        try {
                            val renderRes = lokEngineGateway.renderTileToBitmap(
                                sessionId = session.sessionId,
                                key = placement.key,
                                bitmap = bitmap,
                                isSpeculativePrefetch = placement.isPrefetch,
                            )
                            if (renderRes.isSuccess && !invalidatedSince(requestedAt, placement.key)) {
                                failedTileKeys.remove(placement.key)
                                tileCache.putBitmap(placement.key, bitmap)
                                committed = true
                                if (!placement.isPrefetch || isCurrentlyVisible(placement.key)) {
                                    requestRedrawAndTiles()
                                }
                            } else if (renderRes.isSuccess) {
                                requestRedrawAndTiles()
                            } else {
                                failedTileKeys.add(placement.key)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } finally {
                            if (!committed) tileCache.recycleSoftwareBitmap(bitmap)
                        }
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(deskBackgroundColor)
        val snapshot = viewportController.currentSnapshot()
        if (snapshot.viewportWidthPx <= 0 || snapshot.viewportHeightPx <= 0) return

        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = false)
        val hasInsets = snapshot.contentInsetLeftPx > 0f || snapshot.contentInsetTopPx > 0f
        if (hasInsets) {
            canvas.save()
            canvas.clipRect(
                snapshot.contentInsetLeftPx,
                snapshot.contentInsetTopPx,
                width.toFloat(),
                height.toFloat(),
            )
        }
        val dst = reusableDrawRect
        var hasMissingVisible = false
        var needsTileDispatch = false
        val exactTiles = ArrayList<Pair<TilePlacement, HardwareBufferTileCache.CachedTile>>(placements.size)
        for (placement in placements) {
            val cached = tileCache.get(placement.key)
            val bmp = cached?.bitmap
            if (bmp != null && !bmp.isRecycled) {
                exactTiles += placement to cached
            } else {
                hasMissingVisible = true
                if (placement.key !in inFlightKeys && placement.key !in failedTileKeys) {
                    needsTileDispatch = true
                }
                val size = placement.key.pixelSize.toFloat()
                dst.set(
                    placement.screenLeftPx,
                    placement.screenTopPx,
                    placement.screenLeftPx + size,
                    placement.screenTopPx + size,
                )
                canvas.drawRect(dst, placeholderPaint)
                canvas.drawRect(dst, tileBorderPaint)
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
                canvas.save()
                canvas.clipRect(docRect.left, docRect.top, docRect.right, docRect.bottom)
                for (fallback in fallbacks) {
                    val bmp = fallback.bitmap ?: continue
                    if (bmp.isRecycled) continue
                    val mapped = viewportController.documentTwipRectToScreenRect(fallback.key.tileTwipRect)
                    dst.set(mapped.left, mapped.top, mapped.right, mapped.bottom)
                    canvas.drawBitmap(bmp, null, dst, fallbackTilePaint)
                }
                canvas.restore()
            }
        }
        // Pass 3: crisp exact-zoom tiles paint over any fallback backdrop.
        for ((placement, cached) in exactTiles) {
            val bmp = cached.bitmap ?: continue
            if (bmp.isRecycled) continue
            val size = placement.key.pixelSize.toFloat()
            dst.set(
                placement.screenLeftPx,
                placement.screenTopPx,
                placement.screenLeftPx + size,
                placement.screenTopPx + size,
            )
            canvas.drawBitmap(bmp, null, dst, null)
        }
        if (hasInsets) {
            canvas.restore()
        }
        // Self-heal if the system evicted tiles (e.g. TRIM_MEMORY_BACKGROUND) and resumed straight into onDraw.
        if (needsTileDispatch && viewAttached && !frameScheduled) {
            requestRedrawAndTiles()
        }
    }
}
