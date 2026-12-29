package com.libreproject.feature.suite.impress

import android.util.LruCache
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.SlideViewMode

/**
 * The slides rendered for one screen of the slideshow, by [DocumentPart.hash]. A picture stays until
 * a larger one is ready, so turning the device or opening the keyboard never blanks the slide.
 */
@Stable
internal class SlideImages {
    private data class Rendered(val image: ImageBitmap, val requestedWidthPx: Int)

    private val bySlide = mutableStateMapOf<String, Rendered>()

    operator fun get(slide: DocumentPart?): ImageBitmap? = slide?.let { bySlide[it.hash]?.image }

    fun keepOnly(slides: List<DocumentPart>) {
        val wanted = slides.mapTo(HashSet()) { it.hash }
        bySlide.keys.filter { it !in wanted }.forEach(bySlide::remove)
    }

    /** Renders [slide] unless a picture at least [widthPx] wide is there already; 0 means no screen. */
    suspend fun load(slide: DocumentPart, widthPx: Int, render: suspend (partIndex: Int, widthPx: Int) -> ImageBitmap?) {
        if (!needsRender(bySlide[slide.hash]?.requestedWidthPx, widthPx)) return
        render(slide.index, widthPx)?.let { bySlide[slide.hash] = Rendered(it, widthPx) }
    }

    companion object {
        /** Compares requested widths: the renderer may return less, and asking again changes nothing. */
        fun needsRender(renderedWidthPx: Int?, wantedWidthPx: Int): Boolean =
            wantedWidthPx > 0 && (renderedWidthPx == null || renderedWidthPx < wantedWidthPx)
    }
}

/**
 * Thumbnails kept while the slide sorter scrolls or its sheet is closed. The same slide looks
 * different as a master or notes page, so the view is part of the key.
 */
internal class SlideThumbnailCache {
    private data class Key(val slideHash: String, val viewMode: SlideViewMode)

    data class Thumbnail(val image: ImageBitmap, val revision: Int, val requestedWidthPx: Int)

    private val images = object : LruCache<Key, Thumbnail>(MAX_BYTES) {
        override fun sizeOf(key: Key, value: Thumbnail): Int = value.image.width * value.image.height * BYTES_PER_PIXEL
    }

    operator fun get(slideHash: String, viewMode: SlideViewMode): Thumbnail? = images.get(Key(slideHash, viewMode))

    fun put(slideHash: String, viewMode: SlideViewMode, thumbnail: Thumbnail) {
        images.put(Key(slideHash, viewMode), thumbnail)
    }

    companion object {
        private const val MAX_BYTES = 16 * 1024 * 1024
        private const val BYTES_PER_PIXEL = 4
        private const val WIDTH_STEP_PX = 80
        private const val MIN_WIDTH_PX = 240
        private const val MAX_WIDTH_PX = 640

        /** What to render for a card [cardWidthPx] wide, in steps so a slowly resized panel seldom renders again; 0 = not laid out. */
        fun renderWidthPx(cardWidthPx: Int): Int =
            if (cardWidthPx <= 0) {
                0
            } else {
                ((cardWidthPx + WIDTH_STEP_PX - 1) / WIDTH_STEP_PX * WIDTH_STEP_PX).coerceIn(MIN_WIDTH_PX, MAX_WIDTH_PX)
            }
    }
}
