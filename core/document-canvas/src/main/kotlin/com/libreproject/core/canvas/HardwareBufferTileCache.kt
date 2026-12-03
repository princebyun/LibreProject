package com.libreproject.core.canvas

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect

/**
 * Bounded LRU tile pool backed by NDK-compatible AHardwareBuffer instances.
 * Enforces an upper VRAM cap (default 96 tiles ≈ 24 MB at 256x256 RGBA_8888) and
 * cleanly closes GPU buffers on eviction or system memory trim callbacks.
 */
class HardwareBufferTileCache(
    private val maxTiles: Int = DEFAULT_MAX_TILES,
) {
    class CachedTile(
        val key: TileKey,
        val buffer: HardwareBuffer,
        val bitmap: Bitmap?,
    ) {
        fun release() {
            bitmap?.recycle()
            if (!buffer.isClosed) {
                buffer.close()
            }
        }
    }

    private val lock = Any()
    private val lru = object : LinkedHashMap<TileKey, CachedTile>(maxTiles, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, CachedTile>?): Boolean {
            if (size > maxTiles) {
                eldest?.value?.release()
                return true
            }
            return false
        }
    }

    fun get(key: TileKey): CachedTile? = synchronized(lock) { lru[key] }

    fun allocateBuffer(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): HardwareBuffer {
        return HardwareBuffer.create(
            pixelSize,
            pixelSize,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_CPU_WRITE_OFTEN or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
    }

    fun put(key: TileKey, buffer: HardwareBuffer): CachedTile {
        val hardwareBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
        } else {
            null
        }
        val entry = CachedTile(key, buffer, hardwareBitmap)
        synchronized(lock) {
            lru.put(key, entry)?.release()
        }
        return entry
    }

    fun invalidate(partIndex: Int, dirtyRect: TwipRect?) {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                val (key, entry) = iterator.next()
                if (key.partIndex != partIndex) continue
                if (dirtyRect == null || key.tileTwipRect.intersects(dirtyRect)) {
                    entry.release()
                    iterator.remove()
                }
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            lru.values.forEach { it.release() }
            lru.clear()
        }
    }

    fun trimToVisible(visibleKeys: Set<TileKey>) {
        synchronized(lock) {
            val iterator = lru.entries.iterator()
            while (iterator.hasNext()) {
                val (key, entry) = iterator.next()
                if (key !in visibleKeys) {
                    entry.release()
                    iterator.remove()
                }
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_TILES = 96
    }
}
