package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect

/**
 * Snapshot of tile pool residency, estimated VRAM footprint, and reclamation counters
 * for large-document memory profiling and onTrimMemory diagnostics.
 */
data class TileCacheMetrics(
    val cachedTileCount: Int,
    val maxTiles: Int,
    val estimatedVramBytes: Long,
    val evictionCount: Long,
    val trimReclaimedCount: Long,
)

enum class TileTrimAction {
    NONE,
    KEEP_VISIBLE_ONLY,
    CLEAR_ALL,
}

/**
 * Maps Android [ComponentCallbacks2] memory pressure levels to deterministic tile pool
 * reclamation actions, cleanly testable in pure JVM unit tests.
 */
object TileMemoryTrimPolicy {
    fun decideAction(trimLevel: Int): TileTrimAction = when {
        trimLevel >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            trimLevel == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> TileTrimAction.CLEAR_ALL
        trimLevel >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> TileTrimAction.KEEP_VISIBLE_ONLY
        else -> TileTrimAction.NONE
    }
}

/**
 * Pure JVM thread-safe bounded LRU tile pool backing [HardwareBufferTileCache] so
 * VRAM eviction, partial invalidation, and memory-trim profiling run identically under
 * both Android hardware buffers and JVM stress tests.
 */
class BoundedTilePool<T>(
    private val maxTiles: Int = HardwareBufferTileCache.DEFAULT_MAX_TILES,
    private val bytesPerTile: (TileKey) -> Long = { key ->
        key.pixelSize.toLong() * key.pixelSize.toLong() * 4L
    },
    private val onRelease: (T) -> Unit,
) {
    private val lock = Any()
    private var evictionCount: Long = 0L
    private var trimReclaimedCount: Long = 0L
    private var estimatedBytes: Long = 0L

    private val lru = object : LinkedHashMap<TileKey, T>(maxTiles, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, T>?): Boolean {
            if (size > maxTiles && eldest != null) {
                estimatedBytes = (estimatedBytes - bytesPerTile(eldest.key)).coerceAtLeast(0L)
                evictionCount += 1L
                onRelease(eldest.value)
                return true
            }
            return false
        }
    }

    fun get(key: TileKey): T? = synchronized(lock) { lru[key] }

    fun put(key: TileKey, value: T): T {
        synchronized(lock) {
            val previous = lru.put(key, value)
            if (previous != null) {
                onRelease(previous)
            } else {
                estimatedBytes += bytesPerTile(key)
            }
        }
        return value
    }

    fun invalidate(partIndex: Int, dirtyRect: TwipRect?): Int = synchronized(lock) {
        var removed = 0
        val iterator = lru.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key.partIndex != partIndex) continue
            if (dirtyRect == null || key.tileTwipRect.intersects(dirtyRect)) {
                estimatedBytes = (estimatedBytes - bytesPerTile(key)).coerceAtLeast(0L)
                onRelease(entry)
                iterator.remove()
                removed += 1
            }
        }
        removed
    }

    fun clearAll(): Int = synchronized(lock) {
        val removed = lru.size
        lru.values.forEach(onRelease)
        lru.clear()
        estimatedBytes = 0L
        removed
    }

    fun trimToVisible(visibleKeys: Set<TileKey>): Int = synchronized(lock) {
        var removed = 0
        val iterator = lru.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key !in visibleKeys) {
                estimatedBytes = (estimatedBytes - bytesPerTile(key)).coerceAtLeast(0L)
                onRelease(entry)
                iterator.remove()
                removed += 1
            }
        }
        trimReclaimedCount += removed
        removed
    }

    fun trimForMemoryLevel(trimLevel: Int, visibleKeys: Set<TileKey>): Int {
        return when (TileMemoryTrimPolicy.decideAction(trimLevel)) {
            TileTrimAction.NONE -> 0
            TileTrimAction.KEEP_VISIBLE_ONLY -> trimToVisible(visibleKeys)
            TileTrimAction.CLEAR_ALL -> synchronized(lock) {
                val cleared = clearAll()
                trimReclaimedCount += cleared
                cleared
            }
        }
    }

    fun metrics(): TileCacheMetrics = synchronized(lock) {
        TileCacheMetrics(
            cachedTileCount = lru.size,
            maxTiles = maxTiles,
            estimatedVramBytes = estimatedBytes,
            evictionCount = evictionCount,
            trimReclaimedCount = trimReclaimedCount,
        )
    }
}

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

    private val pool = BoundedTilePool<CachedTile>(
        maxTiles = maxTiles,
        onRelease = { it.release() },
    )

    fun get(key: TileKey): CachedTile? = pool.get(key)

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
        return pool.put(key, entry)
    }

    fun invalidate(partIndex: Int, dirtyRect: TwipRect?): Int = pool.invalidate(partIndex, dirtyRect)

    fun clearAll(): Int = pool.clearAll()

    fun trimToVisible(visibleKeys: Set<TileKey>): Int = pool.trimToVisible(visibleKeys)

    fun trimForMemoryLevel(trimLevel: Int, visibleKeys: Set<TileKey>): Int =
        pool.trimForMemoryLevel(trimLevel, visibleKeys)

    fun metrics(): TileCacheMetrics = pool.metrics()

    companion object {
        const val DEFAULT_MAX_TILES = 96
    }
}
