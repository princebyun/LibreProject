package com.libreproject.feature.suite.impress

import android.app.Presentation
import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import android.os.Bundle
import android.view.Display
import android.view.View
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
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
    val slideAspectRatio: Float = 16f / 9f,
    /** Width of the presenter's own stage; ink and laser take the same share of the slide out here. */
    val presenterStageWidthDp: Float = 0f,
    val isCovered: Boolean = false,
)

/** Pixels on a slide drawn [slideWidthPx] wide for one dp on the presenter's stage. */
internal fun annotationPxPerDp(slideWidthPx: Float, presenterStageWidthDp: Float): Float =
    slideWidthPx / (presenterStageWidthDp.takeIf { it > 0f } ?: DEFAULT_STAGE_WIDTH_DP)

private const val DEFAULT_STAGE_WIDTH_DP = 640f

/** Pixel rectangle of the letterboxed slide inside an external monitor canvas. */
internal data class SlideDisplayBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = (right - left).coerceAtLeast(1f)
    val height: Float get() = (bottom - top).coerceAtLeast(1f)
}

/**
 * Computes the centered letterbox rectangle for a slide with [slideAspectRatio] inside a display
 * of size [displayWidth] x [displayHeight]. Both the slide bitmap and normalized laser/ink
 * coordinates (`0f..1f`) share this exact rectangle so annotations never drift into letterbox bars.
 */
internal fun computeLetterboxedSlideBounds(
    displayWidth: Float,
    displayHeight: Float,
    slideAspectRatio: Float,
): SlideDisplayBounds {
    val safeW = displayWidth.coerceAtLeast(1f)
    val safeH = displayHeight.coerceAtLeast(1f)
    val safeAspect = slideAspectRatio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f)
    val displayAspect = safeW / safeH
    val drawnWidth: Float
    val drawnHeight: Float
    if (displayAspect >= safeAspect) {
        drawnHeight = safeH
        drawnWidth = safeH * safeAspect
    } else {
        drawnWidth = safeW
        drawnHeight = safeW / safeAspect
    }
    val left = (safeW - drawnWidth) * 0.5f
    val top = (safeH - drawnHeight) * 0.5f
    return SlideDisplayBounds(
        left = left,
        top = top,
        right = left + drawnWidth,
        bottom = top + drawnHeight,
    )
}

/** Maps a slide-normalized point `(0..1, 0..1)` into the letterboxed slide rectangle. */
internal fun mapNormalizedPointToSlideBounds(
    normX: Float,
    normY: Float,
    bounds: SlideDisplayBounds,
): Pair<Float, Float> =
    (bounds.left + normX.coerceIn(0f, 1f) * bounds.width) to
        (bounds.top + normY.coerceIn(0f, 1f) * bounds.height)

/**
 * Android [Presentation] window projected onto a secondary HDMI / Miracast / USB-C display,
 * mirroring the live slide, laser pointer dot, and stylus ink annotations in real time.
 */
internal class ExternalSlidePresentation(
    outerContext: Context,
    display: Display,
    private val onStageSize: (IntSize) -> Unit,
) : Presentation(outerContext, display) {

    private var stageView: ExternalSlideStageView? = null
    private var pendingFrame: ExternalSlideFrame? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = ExternalSlideStageView(context, onStageSize)
        stageView = view
        setContentView(view)
        pendingFrame?.let { view.setFrame(it) }
    }

    fun updateFrame(frame: ExternalSlideFrame) {
        pendingFrame = frame
        stageView?.setFrame(frame)
    }
}

private class ExternalSlideStageView(
    context: Context,
    private val onStageSize: (IntSize) -> Unit,
) : View(context) {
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

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        onStageSize(IntSize(w, h))
    }

    override fun onDraw(canvas: AndroidCanvas) {
        super.onDraw(canvas)
        canvas.drawColor(SlideshowColorTokens.Stage.toArgb())
        val f = frame ?: return
        if (f.isCovered) {
            canvas.drawColor(android.graphics.Color.BLACK)
            return
        }
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        val bitmap = f.slideBitmap?.takeUnless { it.isRecycled }
        val effectiveAspect = if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
            bitmap.width.toFloat() / bitmap.height.toFloat()
        } else {
            f.slideAspectRatio
        }
        val bounds = computeLetterboxedSlideBounds(w, h, effectiveAspect)
        slideRect.set(bounds.left, bounds.top, bounds.right, bounds.bottom)

        if (bitmap != null) {
            canvas.drawBitmap(bitmap, null, slideRect, bitmapPaint)
        } else {
            val centerX = bounds.left + bounds.width * 0.5f
            canvas.drawText(
                f.slideName.ifBlank { context.getString(R.string.suite_impress_slide_fallback, f.slideNumber) },
                centerX,
                bounds.top + bounds.height * 0.48f,
                titlePaint,
            )
            canvas.drawText(
                "${f.documentTitle} · ${f.slideNumber} / ${f.totalSlides}",
                centerX,
                bounds.top + bounds.height * 0.58f,
                subtitlePaint,
            )
        }

        // Clip annotations to the letterboxed slide area so strokes and laser stay aligned to content.
        canvas.save()
        canvas.clipRect(slideRect)
        val pxPerDp = annotationPxPerDp(bounds.width, f.presenterStageWidthDp)

        for (stroke in f.strokes) {
            if (stroke.points.size < 2) continue
            val cleanHex = stroke.colorHex.trim().removePrefix("#")
            val rgb = cleanHex.toLongOrNull(16) ?: 0xD32F2FL
            inkPaint.color = (0xFF000000L or (rgb and 0xFFFFFFL)).toInt()
            inkPaint.strokeWidth = stroke.strokeWidthDp * pxPerDp
            val path = AndroidPath().apply {
                val (sx, sy) = mapNormalizedPointToSlideBounds(stroke.points[0].normX, stroke.points[0].normY, bounds)
                moveTo(sx, sy)
                for (i in 1 until stroke.points.size) {
                    val (px, py) = mapNormalizedPointToSlideBounds(stroke.points[i].normX, stroke.points[i].normY, bounds)
                    lineTo(px, py)
                }
            }
            canvas.drawPath(path, inkPaint)
        }

        f.laserPoint?.let { lp ->
            val (lx, ly) = mapNormalizedPointToSlideBounds(lp.normX, lp.normY, bounds)
            canvas.drawCircle(lx, ly, LASER_HALO_RADIUS_DP * pxPerDp, laserGlowPaint)
            canvas.drawCircle(lx, ly, LASER_CORE_RADIUS_DP * pxPerDp, laserCorePaint)
        }

        canvas.restore()
    }
}
