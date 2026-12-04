package com.libreproject.core.lok

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface

/**
 * Paints embedded-preview tiles with Android's text stack, so every script the system fonts cover
 * (Hangul, CJK, Arabic, emoji…) is drawn as real glyphs. The finished tile is copied into the
 * tile's HardwareBuffer by the native bridge.
 *
 * Only used from the single LOK command thread; not thread-safe.
 */
internal class EmbeddedPreviewRenderer {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
    private val fillPaint = Paint().apply { style = Paint.Style.FILL }
    private val measurer = TextWidthMeasurer { text, sizeTwips ->
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = sizeTwips.toFloat()
        textPaint.measureText(text)
    }
    private val layouts = HashMap<Pair<Long, Int>, PreviewPartLayout>()
    private var scratch: Bitmap? = null

    /** Renders the tile into a reused bitmap and returns it (valid until the next call). */
    fun renderTile(
        docHandle: Long,
        model: EmbeddedPreviewModel,
        partIndex: Int,
        tileXTwips: Long,
        tileYTwips: Long,
        tileWidthTwips: Long,
        tileHeightTwips: Long,
        widthPx: Int,
        heightPx: Int,
    ): Bitmap {
        val bitmap = scratch?.takeIf { it.width == widthPx && it.height == heightPx }
            ?: Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888).also {
                scratch?.recycle()
                scratch = it
            }
        val layout = layouts.getOrPut(docHandle to partIndex) {
            EmbeddedPreviewLayout.layoutPart(model, partIndex, measurer)
        }
        val canvas = Canvas(bitmap)
        canvas.drawColor(EmbeddedPreviewLayout.DESK_COLOR)
        canvas.save()
        canvas.scale(
            widthPx.toFloat() / tileWidthTwips.coerceAtLeast(1L),
            heightPx.toFloat() / tileHeightTwips.coerceAtLeast(1L),
        )
        canvas.translate(-tileXTwips.toFloat(), -tileYTwips.toFloat())
        val ops = layout.opsIntersecting(
            tileXTwips,
            tileYTwips,
            tileXTwips + tileWidthTwips,
            tileYTwips + tileHeightTwips,
        )
        for (op in ops) {
            when (op) {
                is PreviewOp.Fill -> {
                    fillPaint.color = op.color
                    canvas.drawRect(op.left.toFloat(), op.top.toFloat(), op.right.toFloat(), op.bottom.toFloat(), fillPaint)
                }
                is PreviewOp.Text -> {
                    textPaint.color = op.color
                    textPaint.textSize = op.sizeTwips.toFloat()
                    textPaint.typeface = if (op.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    canvas.save()
                    canvas.clipRect(op.left.toFloat(), op.top.toFloat(), op.right.toFloat(), op.bottom.toFloat())
                    canvas.drawText(op.text, op.x.toFloat(), op.baseline.toFloat(), textPaint)
                    canvas.restore()
                }
            }
        }
        canvas.restore()
        return bitmap
    }

    fun forget(docHandle: Long) {
        layouts.keys.removeAll { it.first == docHandle }
    }

    fun trimMemory() {
        layouts.clear()
        scratch?.recycle()
        scratch = null
    }
}
