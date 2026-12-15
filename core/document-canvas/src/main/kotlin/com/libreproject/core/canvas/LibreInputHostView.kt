package com.libreproject.core.canvas

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.text.InputType
import android.view.DragEvent
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Magnifier
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip

/**
 * Transparent, non-drawing (`setWillNotDraw(true)`) Android [View] host paired beneath the pure
 * Compose Draw-Phase tile compositor (ADR-04).
 *
 * Performs zero drawing of its own—eliminating all `AndroidView` drawing/clipping interop issues—
 * while supplying Android platform APIs that require a native [View]:
 * - Hangul/CJK composing IME (`LokInputConnection` & `CursorAnchorInfo`)
 * - Hardware keyboard `KeyEvent` dispatch (`LokInputController`)
 * - Cross-window Drag & Drop (`View.OnDragListener`, `startDragAndDrop`)
 * - Touch `Magnifier` (which copies composited pixels from the Activity window Surface via `PixelCopy`)
 */
internal class LibreInputHostView(
    context: Context,
    @Volatile private var session: DocumentSession,
    @Volatile private var viewportController: ViewportController,
    private val inputController: LokInputController,
    private val onDroppedText: (String, Twip, Twip) -> Unit,
    private val onDroppedImageUri: (String, Twip, Twip, () -> Unit) -> Unit,
    private val onWindowVisible: () -> Unit,
) : View(context), View.OnDragListener {

    private val anchorMatrix = Matrix()
    private val anchorLocation = IntArray(2)
    private var latestSelectionOverlay = SelectionOverlayState()
    private var monitorCursorUpdates = false
    private var lastReportedSelection: ImeSelectionSnapshot? = null
    private var lastReportedAnchorKey: String? = null

    @Volatile
    private var viewAttached = false
    private var magnifier: Magnifier? = null

    init {
        setWillNotDraw(true)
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
        val shadow = TextPillDragShadowBuilder(selectedText, resources.displayMetrics.density)
        return startDragAndDrop(
            clip,
            shadow,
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

    fun updateViewportController(updated: ViewportController) {
        if (viewportController === updated) return
        viewportController = updated
        notifyViewportChanged()
    }

    /** Refreshes IME CursorAnchorInfo when the viewport pans, zooms, or resizes. */
    fun notifyViewportChanged() {
        if (monitorCursorUpdates && hasFocus() && !session.isReadOnly) {
            pushCursorAnchorInfo(force = false)
        }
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
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE && viewAttached) {
            onWindowVisible()
        }
    }

    override fun onDetachedFromWindow() {
        viewAttached = false
        monitorCursorUpdates = false
        lastReportedAnchorKey = null
        dismissMagnifier()
        super.onDetachedFromWindow()
    }
}

/** Lightweight pill drag shadow used because [LibreInputHostView] does not draw itself. */
private class TextPillDragShadowBuilder(
    rawText: String,
    density: Float,
) : View.DragShadowBuilder() {
    private val previewText = rawText.trim().replace('\n', ' ').let { clean ->
        if (clean.length > 28) "${clean.take(27)}…" else clean
    }
    private val padH = 12f * density
    private val padV = 8f * density
    private val cornerRadius = 10f * density
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 32, 36, 40)
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * density
    }
    private val shadowWidth = (textPaint.measureText(previewText) + padH * 2f).toInt().coerceAtLeast((64f * density).toInt())
    private val shadowHeight = ((textPaint.descent() - textPaint.ascent()) + padV * 2f).toInt().coerceAtLeast((32f * density).toInt())

    override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
        outShadowSize.set(shadowWidth, shadowHeight)
        outShadowTouchPoint.set(shadowWidth / 2, shadowHeight / 2)
    }

    override fun onDrawShadow(canvas: Canvas) {
        val rect = RectF(0f, 0f, shadowWidth.toFloat(), shadowHeight.toFloat())
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint)
        val baseline = shadowHeight * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText(previewText, padH, baseline, textPaint)
    }
}
