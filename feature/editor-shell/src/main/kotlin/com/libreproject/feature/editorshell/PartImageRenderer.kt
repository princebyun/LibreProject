package com.libreproject.feature.editorshell

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect

/**
 * Renders a whole slide/page as one engine tile, for the slideshow stage, its next-slide preview
 * and the external display: the same pixels the editor canvas shows, not a text placeholder.
 */
internal object PartImageRenderer {
    const val MIN_PIXELS = 64
    const val MAX_PIXELS = 2048

    /**
     * One square tile covers the part from its origin; [cropWidth] x [cropHeight] of it is the part.
     * Null when the part has no size yet.
     */
    data class Plan(val squareTwips: Long, val tilePixels: Int, val cropWidth: Int, val cropHeight: Int)

    fun plan(partSizeTwips: TwipRect, targetWidthPx: Int): Plan? {
        val w = partSizeTwips.width.value
        val h = partSizeTwips.height.value
        if (w <= 0L || h <= 0L || targetWidthPx <= 0) return null
        val square = maxOf(w, h)
        val tilePixels = (targetWidthPx.toDouble() * square / w).toInt().coerceIn(MIN_PIXELS, MAX_PIXELS)
        val cropWidth = (tilePixels.toDouble() * w / square).toInt().coerceIn(1, tilePixels)
        val cropHeight = (tilePixels.toDouble() * h / square).toInt().coerceIn(1, tilePixels)
        return Plan(square, tilePixels, cropWidth, cropHeight)
    }

    suspend fun render(
        gateway: LokEngineGateway,
        session: DocumentSession,
        partIndex: Int,
        targetWidthPx: Int,
    ): ImageBitmap? {
        val plan = plan(session.documentSizeTwips, targetWidthPx) ?: return null
        val key = TileKey(
            viewId = session.primaryViewId,
            partIndex = partIndex,
            zoomMilli = 0,
            tileTwipRect = TwipRect(Twip.ZERO, Twip.ZERO, Twip(plan.squareTwips), Twip(plan.squareTwips)),
            pixelSize = plan.tilePixels,
        )
        val software = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            renderViaHardwareBuffer(gateway, session, key, plan)
        } else {
            renderViaSoftwareBitmap(gateway, session, key, plan)
        } ?: return null

        val cropped = if (plan.cropWidth == plan.tilePixels && plan.cropHeight == plan.tilePixels) {
            software
        } else {
            Bitmap.createBitmap(software, 0, 0, plan.cropWidth, plan.cropHeight).also {
                if (it !== software) software.recycle()
            }
        }
        return cropped.asImageBitmap()
    }

    private suspend fun renderViaHardwareBuffer(
        gateway: LokEngineGateway,
        session: DocumentSession,
        key: TileKey,
        plan: Plan,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val buffer = HardwareBuffer.create(
            plan.tilePixels,
            plan.tilePixels,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_CPU_WRITE_OFTEN or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
        return try {
            gateway.renderTileToHardwareBuffer(session.sessionId, key, buffer).getOrNull() ?: return null
            val hardware = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB)) ?: return null
            // A software copy outlives the buffer, which goes back right away.
            val copy = hardware.copy(Bitmap.Config.ARGB_8888, false)
            hardware.recycle()
            copy
        } finally {
            buffer.close()
        }
    }

    private suspend fun renderViaSoftwareBitmap(
        gateway: LokEngineGateway,
        session: DocumentSession,
        key: TileKey,
        plan: Plan,
    ): Bitmap? {
        val software = Bitmap.createBitmap(plan.tilePixels, plan.tilePixels, Bitmap.Config.ARGB_8888)
        val rendered = gateway.renderTileToBitmap(session.sessionId, key, software)
        if (rendered.isFailure) {
            software.recycle()
            return null
        }
        return software
    }
}
