package com.libreproject.feature.editorshell

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlin.math.roundToInt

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

    /** The longer side of a slide on a 4K external display. */
    const val MAX_PIXELS = 3840

    data class PixelSize(val width: Int, val height: Int)

    /** The part's own shape, [targetWidthPx] wide where the limits allow; null while it has no size. */
    fun pixelSize(partSizeTwips: TwipRect, targetWidthPx: Int): PixelSize? {
        val w = partSizeTwips.width.value.toDouble()
        val h = partSizeTwips.height.value.toDouble()
        if (w <= 0.0 || h <= 0.0 || targetWidthPx <= 0) return null
        val longerSide = targetWidthPx * maxOf(w, h) / w
        val scale = longerSide.coerceIn(MIN_PIXELS.toDouble(), MAX_PIXELS.toDouble()) / maxOf(w, h)
        return PixelSize(
            width = (w * scale).roundToInt().coerceAtLeast(1),
            height = (h * scale).roundToInt().coerceAtLeast(1),
        )
    }

    /** Null when the engine cannot render the part or the image does not fit in memory. */
    suspend fun render(
        gateway: LokEngineGateway,
        session: DocumentSession,
        partIndex: Int,
        targetWidthPx: Int,
        purpose: Purpose = Purpose.SLIDESHOW,
    ): ImageBitmap? {
        val partSize = session.documentSizeTwips
        val pixels = pixelSize(partSize, targetWidthPx) ?: return null
        val bitmap = try {
            Bitmap.createBitmap(pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            return null
        }
        val key = TileKey(
            viewId = session.primaryViewId,
            partIndex = partIndex,
            zoomMilli = TileKey.WHOLE_PART_ZOOM_MILLI,
            tileTwipRect = TwipRect(Twip.ZERO, Twip.ZERO, partSize.width, partSize.height),
            pixelSize = pixels.width,
        )
        val rendered = gateway.renderTileToBitmap(
            session.sessionId,
            key,
            bitmap,
            isSpeculativePrefetch = purpose == Purpose.THUMBNAIL,
        )
        // Drop uncommitted Bitmaps without calling recycle() so ART NativeAllocationRegistry frees
        // native pixel memory safely without risking a Use-After-Recycle race with LokNativeCommandThread.
        return if (rendered.isSuccess) bitmap.asImageBitmap() else null
    }
}
