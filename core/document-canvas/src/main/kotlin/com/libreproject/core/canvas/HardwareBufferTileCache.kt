package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlin.math.abs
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

    /**
     * Returns cached tiles for [viewId]/[partIndex] at zoom levels other than [currentZoomMilli]
     * intersecting [bounds], ordered farthest-to-closest zoom (painter's order; tie-breaking higher
     * zoom last for sharper downscaled fallback rendering during pinch-zoom).
     */
    fun findIntersectingFallbackTiles(
        viewId: ViewId,
        partIndex: Int,
        bounds: TwipRect,
        currentZoomMilli: Int,
    ): List<Pair<TileKey, T>> = synchronized(lock) {
        if (bounds.isEmpty) return emptyList()
        val matches = ArrayList<Pair<TileKey, T>>()
        for ((key, entry) in lru.entries) {
            if (key.viewId != viewId || key.partIndex != partIndex) continue
            if (key.zoomMilli == currentZoomMilli) continue
            if (key.tileTwipRect.intersects(bounds)) {
                matches += key to entry
            }
        }
        matches.sortWith(
            compareByDescending<Pair<TileKey, T>> { abs(it.first.zoomMilli - currentZoomMilli) }
                .thenBy { it.first.zoomMilli },
        )
        matches
    }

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

    private val freeListLock = Any()
    private val hardwareFreeList = ArrayDeque<HardwareBuffer>()
    private val bitmapFreeList = ArrayDeque<Bitmap>()

    private val pool = BoundedTilePool<CachedTile>(
        maxTiles = maxTiles,
        onRelease = ::releaseCachedTile,
    )

    fun get(key: TileKey): CachedTile? = pool.get(key)

    /** Cached tiles from other zoom levels intersecting [bounds] for flicker-free pinch zoom. */
    fun findFallbackTiles(
        viewId: ViewId,
        partIndex: Int,
        bounds: TwipRect,
        currentZoomMilli: Int,
    ): List<CachedTile> = pool
        .findIntersectingFallbackTiles(viewId, partIndex, bounds, currentZoomMilli)
        .map { it.second }

    fun allocateBuffer(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): HardwareBuffer =
        acquireBuffer(pixelSize)

    /** Acquires a recycled FIFO [HardwareBuffer] of [pixelSize] when available, otherwise allocates one. */
    fun acquireBuffer(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): HardwareBuffer {
        synchronized(freeListLock) {
            val iter = hardwareFreeList.iterator()
            while (iter.hasNext()) {
                val candidate = iter.next()
                iter.remove()
                if (!candidate.isClosed && candidate.width == pixelSize && candidate.height == pixelSize) {
                    return candidate
                }
                if (!candidate.isClosed) candidate.close()
            }
        }
        return HardwareBuffer.create(
            pixelSize,
            pixelSize,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_CPU_WRITE_OFTEN or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
    }

    /** Returns an unused or evicted [HardwareBuffer] to the bounded FIFO free-list for reuse. */
    fun recycleBuffer(buffer: HardwareBuffer) {
        if (buffer.isClosed) return
        var dropped: HardwareBuffer? = null
        synchronized(freeListLock) {
            if (hardwareFreeList.size >= MAX_RECYCLED_BUFFERS) {
                dropped = hardwareFreeList.removeFirstOrNull()
            }
            hardwareFreeList.addLast(buffer)
        }
        if (dropped != null && !dropped!!.isClosed) {
            dropped!!.close()
        }
    }

    fun allocateSoftwareBitmap(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): Bitmap =
        acquireSoftwareBitmap(pixelSize)

    /** Acquires a recycled FIFO `ARGB_8888` [Bitmap] of [pixelSize] when available, otherwise allocates one. */
    fun acquireSoftwareBitmap(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): Bitmap {
        synchronized(freeListLock) {
            val iter = bitmapFreeList.iterator()
            while (iter.hasNext()) {
                val candidate = iter.next()
                iter.remove()
                if (!candidate.isRecycled && candidate.width == pixelSize && candidate.height == pixelSize) {
                    return candidate
                }
                if (!candidate.isRecycled) candidate.recycle()
            }
        }
        return Bitmap.createBitmap(pixelSize, pixelSize, Bitmap.Config.ARGB_8888)
    }

    /** Returns an unused or evicted software [Bitmap] to the bounded FIFO free-list for reuse. */
    fun recycleSoftwareBitmap(bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        var dropped: Bitmap? = null
        synchronized(freeListLock) {
            if (bitmapFreeList.size >= MAX_RECYCLED_BUFFERS) {
                dropped = bitmapFreeList.removeFirstOrNull()
            }
            bitmapFreeList.addLast(bitmap)
        }
        if (dropped != null && !dropped!!.isRecycled) {
            dropped!!.recycle()
        }
    }

    private fun releaseCachedTile(tile: CachedTile) {
        if (tile.buffer != null) {
            // Release the Java hardware-bitmap wrapper first; the underlying HardwareBuffer returns to FIFO reuse.
            tile.bitmap?.recycle()
            recycleBuffer(tile.buffer)
        } else if (tile.bitmap != null) {
            recycleSoftwareBitmap(tile.bitmap)
        }
    }

    private fun drainRecyclePools() {
        val buffersToClose: List<HardwareBuffer>
        val bitmapsToRecycle: List<Bitmap>
        synchronized(freeListLock) {
            buffersToClose = hardwareFreeList.toList()
            hardwareFreeList.clear()
            bitmapsToRecycle = bitmapFreeList.toList()
            bitmapFreeList.clear()
        }
        buffersToClose.forEach { if (!it.isClosed) it.close() }
        bitmapsToRecycle.forEach { if (!it.isRecycled) it.recycle() }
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

    fun clearAll(): Int {
        val cleared = pool.clearAll()
        drainRecyclePools()
        return cleared
    }

    fun trimToVisible(visibleKeys: Set<TileKey>): Int = pool.trimToVisible(visibleKeys)

    fun trimForMemoryLevel(trimLevel: Int, visibleKeys: Set<TileKey>): Int {
        val removed = pool.trimForMemoryLevel(trimLevel, visibleKeys)
        if (TileMemoryTrimPolicy.decideAction(trimLevel) != TileTrimAction.NONE) {
            drainRecyclePools()
        }
        return removed
    }

    fun metrics(): TileCacheMetrics = pool.metrics()

    companion object {
        const val DEFAULT_MAX_TILES = 96
        const val MAX_ADAPTIVE_TILES = 256
        private const val ADAPTIVE_HEADROOM_TILES = 16
        private const val MAX_RECYCLED_BUFFERS = 24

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
