package com.libreproject.feature.editorshell

import android.graphics.Bitmap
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
    /**
     * Who is waiting for the image. The slideshow stage renders as a visible UI tile (P1); slide
     * thumbnails yield to the canvas as background work (P2), so scrolling the sorter never delays
     * the document's own tiles.
     */
    enum class Purpose { SLIDESHOW, THUMBNAIL }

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
        purpose: Purpose = Purpose.SLIDESHOW,
    ): ImageBitmap? {
        val plan = plan(session.documentSizeTwips, targetWidthPx) ?: return null
        val key = TileKey(
            viewId = session.primaryViewId,
            partIndex = partIndex,
            zoomMilli = TileKey.WHOLE_PART_ZOOM_MILLI,
            tileTwipRect = TwipRect(Twip.ZERO, Twip.ZERO, Twip(plan.squareTwips), Twip(plan.squareTwips)),
            pixelSize = plan.tilePixels,
        )
        val software = renderViaSoftwareBitmap(gateway, session, key, plan, purpose) ?: return null

        val cropped = if (plan.cropWidth == plan.tilePixels && plan.cropHeight == plan.tilePixels) {
            software
        } else {
            Bitmap.createBitmap(software, 0, 0, plan.cropWidth, plan.cropHeight)
        }
        return cropped.asImageBitmap()
    }

    private suspend fun renderViaSoftwareBitmap(
        gateway: LokEngineGateway,
        session: DocumentSession,
        key: TileKey,
        plan: Plan,
        purpose: Purpose,
    ): Bitmap? {
        val software = Bitmap.createBitmap(plan.tilePixels, plan.tilePixels, Bitmap.Config.ARGB_8888)
        val rendered = gateway.renderTileToBitmap(
            session.sessionId,
            key,
            software,
            isSpeculativePrefetch = purpose == Purpose.THUMBNAIL,
        )
        // Drop uncommitted Bitmaps without calling recycle() so ART NativeAllocationRegistry frees
        // native pixel memory safely without risking a Use-After-Recycle race with LokNativeCommandThread.
        if (rendered.isFailure) return null
        return software
    }
}
