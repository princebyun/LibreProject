package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect

import kotlin.math.ceil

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
 * Decides whether the runtime can wrap [HardwareBuffer] directly into a GPU-backed [Bitmap]
 * (Android 10 / API 29+) or must use the software `ARGB_8888` [Bitmap] tile path (API 26-28).
 */
object TileRenderingStrategy {
    fun usesHardwareBufferTiles(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.Q
}

/**
 * Pure JVM thread-safe bounded LRU tile pool backing [HardwareBufferTileCache] so
 * VRAM eviction, partial invalidation, and memory-trim profiling run identically under
 * both Android hardware buffers and JVM stress tests.
 */
class BoundedTilePool<T>(
    maxTiles: Int = HardwareBufferTileCache.DEFAULT_MAX_TILES,
    private val bytesPerTile: (TileKey) -> Long = { key ->
        key.pixelSize.toLong() * key.pixelSize.toLong() * 4L
    },
    private val onRelease: (T) -> Unit,
) {
    private val lock = Any()
    private var capacity: Int = maxTiles.coerceAtLeast(1)
    private var evictionCount: Long = 0L
    private var trimReclaimedCount: Long = 0L
    private var estimatedBytes: Long = 0L

    private val lru = object : LinkedHashMap<TileKey, T>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, T>?): Boolean {
            if (size > capacity && eldest != null) {
                estimatedBytes = (estimatedBytes - bytesPerTile(eldest.key)).coerceAtLeast(0L)
                evictionCount += 1L
                onRelease(eldest.value)
                return true
            }
            return false
        }
    }

    /** Updates the tile capacity cap, immediately evicting eldest entries if shrunk. */
    fun resize(newMaxTiles: Int): Int = synchronized(lock) {
        val clamped = newMaxTiles.coerceAtLeast(1)
        capacity = clamped
        var evicted = 0
        val iterator = lru.entries.iterator()
        while (lru.size > capacity && iterator.hasNext()) {
            val (key, entry) = iterator.next()
            estimatedBytes = (estimatedBytes - bytesPerTile(key)).coerceAtLeast(0L)
            evictionCount += 1L
            onRelease(entry)
            iterator.remove()
            evicted += 1
        }
        evicted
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
            maxTiles = capacity,
            estimatedVramBytes = estimatedBytes,
            evictionCount = evictionCount,
            trimReclaimedCount = trimReclaimedCount,
        )
    }
}

/**
 * Bounded LRU tile pool backed by NDK-compatible AHardwareBuffer instances (API 29+) or
 * software ARGB_8888 Bitmaps (API 26-28). Adapts its tile cap to cover the visible grid plus
 * 1-tile prefetch ring on QHD/4K screens (bounded at [MAX_ADAPTIVE_TILES]) and cleanly
 * releases buffers/bitmaps on eviction or system memory trim callbacks.
 */
class HardwareBufferTileCache(
    maxTiles: Int = DEFAULT_MAX_TILES,
) {
    class CachedTile(
        val key: TileKey,
        val buffer: HardwareBuffer?,
        val bitmap: Bitmap?,
    ) {
        fun release() {
            bitmap?.recycle()
            if (buffer != null && !buffer.isClosed) {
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

    fun allocateSoftwareBitmap(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): Bitmap {
        return Bitmap.createBitmap(pixelSize, pixelSize, Bitmap.Config.ARGB_8888)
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

    fun putBitmap(key: TileKey, bitmap: Bitmap): CachedTile {
        val entry = CachedTile(key, buffer = null, bitmap = bitmap)
        return pool.put(key, entry)
    }

    /** Ensures capacity covers a high-DPI viewport grid + prefetch ring without thrashing. */
    fun adaptCapacityForViewport(
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        tileSizePx: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE,
    ) {
        val recommended = recommendedCapacityForViewport(viewportWidthPx, viewportHeightPx, tileSizePx)
        if (recommended != pool.metrics().maxTiles) {
            pool.resize(recommended)
        }
    }

    fun invalidate(partIndex: Int, dirtyRect: TwipRect?): Int = pool.invalidate(partIndex, dirtyRect)

    fun clearAll(): Int = pool.clearAll()

    fun trimToVisible(visibleKeys: Set<TileKey>): Int = pool.trimToVisible(visibleKeys)

    fun trimForMemoryLevel(trimLevel: Int, visibleKeys: Set<TileKey>): Int =
        pool.trimForMemoryLevel(trimLevel, visibleKeys)

    fun metrics(): TileCacheMetrics = pool.metrics()

    companion object {
        const val DEFAULT_MAX_TILES = 96
        const val MAX_ADAPTIVE_TILES = 256
        private const val ADAPTIVE_HEADROOM_TILES = 16

        /**
         * Computes a thrash-free tile cache capacity covering every visible tile plus its 1-tile
         * prefetch ring and pan headroom, bounded between [DEFAULT_MAX_TILES] (24 MiB at 256px)
         * and [MAX_ADAPTIVE_TILES] (64 MiB at 256px).
         */
        fun recommendedCapacityForViewport(
            viewportWidthPx: Int,
            viewportHeightPx: Int,
            tileSizePx: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE,
        ): Int {
            if (viewportWidthPx <= 0 || viewportHeightPx <= 0 || tileSizePx <= 0) return DEFAULT_MAX_TILES
            val visibleCols = ceil(viewportWidthPx.toDouble() / tileSizePx).toInt() + 1
            val visibleRows = ceil(viewportHeightPx.toDouble() / tileSizePx).toInt() + 1
            val withPrefetchRing = (visibleCols + 2) * (visibleRows + 2)
            return (withPrefetchRing + ADAPTIVE_HEADROOM_TILES).coerceIn(DEFAULT_MAX_TILES, MAX_ADAPTIVE_TILES)
        }
    }
}
