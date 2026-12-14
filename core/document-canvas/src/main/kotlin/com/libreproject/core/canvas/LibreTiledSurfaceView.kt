package com.libreproject.core.canvas

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Paint
import android.graphics.Rect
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import com.libreproject.core.designsystem.DocumentCanvasColors
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Collections

private class TileInvalidation(val sequence: Long, val partIndex: Int, val dirtyRect: TwipRect?)

private const val MAX_TRACKED_INVALIDATIONS = 64

internal class LibreTiledSurfaceView(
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

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // A dead key pressed here must not combine with a letter typed after focus comes back.
        if (!gainFocus) inputController.dropPendingDeadKey()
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
        tileCache.adaptCapacityForViewport(width, height)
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
        val snap = viewportController.currentSnapshot()
        tileCache.adaptCapacityForViewport(snap.viewportWidthPx, snap.viewportHeightPx)
        val placements = viewportController.computeTileGrid(session.primaryViewId, includePrefetchRing = true)
        drawFrame(placements, snap)

        val useHardwareBuffer = TileRenderingStrategy.usesHardwareBufferTiles(Build.VERSION.SDK_INT)
        for (placement in placements) {
            if (tileCache.get(placement.key) != null) continue
            if (!inFlightKeys.add(placement.key)) continue

            val requestedAt = invalidationSequence
            scope.launch {
                try {
                    if (useHardwareBuffer) {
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
                    } else {
                        val bitmap = tileCache.allocateSoftwareBitmap(placement.key.pixelSize)
                        val renderRes = lokEngineGateway.renderTileToBitmap(
                            sessionId = session.sessionId,
                            key = placement.key,
                            bitmap = bitmap,
                            isSpeculativePrefetch = placement.isPrefetch,
                        )
                        if (renderRes.isSuccess && !invalidatedSince(requestedAt, placement.key)) {
                            tileCache.putBitmap(placement.key, bitmap)
                            if (!placement.isPrefetch) requestRedrawAndTiles()
                        } else {
                            if (!bitmap.isRecycled) bitmap.recycle()
                            if (renderRes.isSuccess) requestRedrawAndTiles()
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

    private fun drawFrame(placements: List<TilePlacement>, snapshot: ViewportSnapshot) {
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
            val hasInsets = snapshot.contentInsetLeftPx > 0f || snapshot.contentInsetTopPx > 0f
            if (hasInsets) {
                canvas.save()
                canvas.clipRect(
                    snapshot.contentInsetLeftPx,
                    snapshot.contentInsetTopPx,
                    canvas.width.toFloat(),
                    canvas.height.toFloat(),
                )
            }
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
            if (hasInsets) {
                canvas.restore()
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
