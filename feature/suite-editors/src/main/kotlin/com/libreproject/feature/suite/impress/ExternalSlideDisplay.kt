package com.libreproject.feature.suite.impress

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.os.Bundle
import android.view.Display
import android.view.View
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import com.libreproject.core.designsystem.SlideshowColorTokens
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationLaserPoint
import com.libreproject.feature.suite.R

internal data class ExternalSlideFrame(
    val documentTitle: String,
    val slideNumber: Int,
    val totalSlides: Int,
    val slideName: String,
    val laserPoint: PresentationLaserPoint?,
    val strokes: List<PresentationInkStroke>,
    val slideBitmap: android.graphics.Bitmap? = null,
)

/**
 * Android [Presentation] window projected onto a secondary HDMI / Miracast / USB-C display,
 * mirroring the live slide, laser pointer dot, and stylus ink annotations in real time.
 */
internal class ExternalSlidePresentation(
    outerContext: Context,
    display: Display,
) : Presentation(outerContext, display) {

    private var stageView: ExternalSlideStageView? = null
    private var pendingFrame: ExternalSlideFrame? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = ExternalSlideStageView(context)
        stageView = view
        setContentView(view)
        pendingFrame?.let { view.setFrame(it) }
    }

    fun updateFrame(frame: ExternalSlideFrame) {
        pendingFrame = frame
        stageView?.setFrame(frame)
    }
}

private class ExternalSlideStageView(context: Context) : View(context) {
    private var frame: ExternalSlideFrame? = null
    private val titlePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.OnStage.toArgb()
        textAlign = AndroidPaint.Align.CENTER
        textSize = 72f
    }
    private val subtitlePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.SlideBorder.toArgb()
        textAlign = AndroidPaint.Align.CENTER
        textSize = 32f
    }
    private val inkPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    private val laserGlowPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.LaserHaloExternal.toArgb()
        style = AndroidPaint.Style.FILL
    }
    private val bitmapPaint = AndroidPaint(AndroidPaint.FILTER_BITMAP_FLAG)
    private val slideRect = android.graphics.RectF()
    private val laserCorePaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        color = SlideshowColorTokens.Laser.toArgb()
        style = AndroidPaint.Style.FILL
    }

    fun setFrame(next: ExternalSlideFrame) {
        frame = next
        invalidate()
    }

    override fun onDraw(canvas: AndroidCanvas) {
        super.onDraw(canvas)
        canvas.drawColor(SlideshowColorTokens.Stage.toArgb())
        val f = frame ?: return
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        val bitmap = f.slideBitmap?.takeUnless { it.isRecycled }
        if (bitmap != null) {
            // Letterboxed to the display, like a projector.
            val scale = minOf(w / bitmap.width, h / bitmap.height)
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            slideRect.set((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            canvas.drawBitmap(bitmap, null, slideRect, bitmapPaint)
        } else {
            canvas.drawText(f.slideName.ifBlank { context.getString(R.string.suite_impress_slide_fallback, f.slideNumber) }, w * 0.5f, h * 0.48f, titlePaint)
            canvas.drawText("${f.documentTitle} · ${f.slideNumber} / ${f.totalSlides}", w * 0.5f, h * 0.58f, subtitlePaint)
        }

        for (stroke in f.strokes) {
            if (stroke.points.size < 2) continue
            val cleanHex = stroke.colorHex.trim().removePrefix("#")
            val rgb = cleanHex.toLongOrNull(16) ?: 0xD32F2FL
            inkPaint.color = (0xFF000000L or (rgb and 0xFFFFFFL)).toInt()
            inkPaint.strokeWidth = stroke.strokeWidthDp * 2.5f
            val path = AndroidPath().apply {
                moveTo(stroke.points[0].normX * w, stroke.points[0].normY * h)
                for (i in 1 until stroke.points.size) {
                    lineTo(stroke.points[i].normX * w, stroke.points[i].normY * h)
                }
            }
            canvas.drawPath(path, inkPaint)
        }

        f.laserPoint?.let { lp ->
            val lx = lp.normX * w
            val ly = lp.normY * h
            canvas.drawCircle(lx, ly, 26f, laserGlowPaint)
            canvas.drawCircle(lx, ly, 10f, laserCorePaint)
        }
    }
}
