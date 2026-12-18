package com.libreproject.core.canvas

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
 * Selects the tile pixel container for canvas rendering.
 *
 * Uses immutable native-heap `ARGB_8888` [Bitmap] tiles on all API levels (minSdk 26+):
 * LibreOfficeKit renders tiles on the CPU into `AndroidBitmap_lockPixels`, and Android HWUI
 * uploads/caches each immutable bitmap as a GPU texture inside the Activity's primary
 * `HardwareRenderer` with full driver synchronization—avoiding `Bitmap.wrapHardwareBuffer` +
 * `USAGE_CPU_WRITE_OFTEN` fence races and OEM Adreno/Mali black-tile driver glitches.
 */
object TileRenderingStrategy {
    fun usesHardwareBufferTiles(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = false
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

    /**
     * Tiles whose area the engine invalidated. They stay drawable until their re-render replaces
     * them: dropping them at once showed placeholders over the line being typed for 2-3 frames.
     */
    private val staleKeys = HashSet<TileKey>()

    private val lru = object : LinkedHashMap<TileKey, T>(capacity, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TileKey, T>?): Boolean {
            if (size > capacity && eldest != null) {
                staleKeys.remove(eldest.key)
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
            staleKeys.remove(key)
            estimatedBytes = (estimatedBytes - bytesPerTile(key)).coerceAtLeast(0L)
            evictionCount += 1L
            onRelease(entry)
            iterator.remove()
            evicted += 1
        }
        evicted
    }

    fun get(key: TileKey): T? = synchronized(lock) { lru[key] }

    /** Cached and not invalidated since: no re-render needed. */
    fun isFresh(key: TileKey): Boolean = synchronized(lock) { lru.containsKey(key) && key !in staleKeys }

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
            staleKeys.remove(key)
            if (previous != null) {
                onRelease(previous)
            } else {
                estimatedBytes += bytesPerTile(key)
            }
        }
        return value
    }

    /** Marks the cached tiles of [partIndex] in [dirtyRect] (all of them for `null`) stale; returns how many. */
    fun invalidate(partIndex: Int, dirtyRect: TwipRect?): Int = synchronized(lock) {
        var marked = 0
        for (key in lru.keys) {
            if (key.partIndex != partIndex) continue
            if (dirtyRect == null || key.tileTwipRect.intersects(dirtyRect)) {
                if (staleKeys.add(key)) marked += 1
            }
        }
        marked
    }

    fun clearAll(): Int = synchronized(lock) {
        val removed = lru.size
        lru.values.forEach(onRelease)
        lru.clear()
        staleKeys.clear()
        estimatedBytes = 0L
        removed
    }

    fun trimToVisible(visibleKeys: Set<TileKey>): Int = synchronized(lock) {
        var removed = 0
        val iterator = lru.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            if (key !in visibleKeys) {
                staleKeys.remove(key)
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
 * Bounded LRU tile pool backed by immutable native-heap `ARGB_8888` [Bitmap] tiles (with legacy
 * [HardwareBuffer] wrapping retained cleanly). Adapts its tile cap to cover the visible grid plus
 * 1-tile prefetch ring on QHD/4K screens (bounded at [MAX_ADAPTIVE_TILES]).
 *
 * Evicted or invalidated cached tiles are NEVER manually recycled or overwritten in place:
 * Android's HWUI RenderThread draws DisplayLists asynchronously, so dropping our cache reference
 * lets ART's `NativeAllocationRegistry` and Skia `sk_sp` free native pixel memory safely only
 * after the GPU finishes every frame that referenced the tile.
 */
class HardwareBufferTileCache(
    maxTiles: Int = DEFAULT_MAX_TILES,
) {
    class CachedTile(
        val key: TileKey,
        val buffer: HardwareBuffer?,
        val bitmap: Bitmap?,
        val imageBitmap: ImageBitmap? = bitmap?.asImageBitmap(),
    ) {
        fun release() {
            // Do not call bitmap.recycle() here: HWUI RenderThread may still be executing a
            // DisplayList referencing this immutable tile on the GPU. Close any dangling Java
            // HardwareBuffer handle (wrapped Bitmaps hold their own native AHardwareBuffer ref).
            if (buffer != null && !buffer.isClosed) {
                buffer.close()
            }
        }
    }

    private val pool = BoundedTilePool<CachedTile>(
        maxTiles = maxTiles,
        onRelease = ::releaseCachedTile,
    )

    /** The tile to draw for [key], possibly [stale][isFresh] (still shown until re-rendered). */
    fun get(key: TileKey): CachedTile? = pool.get(key)

    fun isFresh(key: TileKey): Boolean = pool.isFresh(key)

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

    /** Allocates a fresh [HardwareBuffer] of [pixelSize] (never reuses a previously wrapped buffer). */
    fun acquireBuffer(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): HardwareBuffer {
        return HardwareBuffer.create(
            pixelSize,
            pixelSize,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_CPU_WRITE_OFTEN or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )
    }

    /** Closes an unused/uncommitted [HardwareBuffer] that was never wrapped or cached. */
    fun recycleBuffer(buffer: HardwareBuffer) {
        if (!buffer.isClosed) {
            buffer.close()
        }
    }

    fun allocateSoftwareBitmap(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): Bitmap =
        acquireSoftwareBitmap(pixelSize)

    /** Allocates a fresh native-heap `ARGB_8888` [Bitmap] of [pixelSize] (immutable once cached). */
    fun acquireSoftwareBitmap(pixelSize: Int = TileKey.DEFAULT_TILE_PIXEL_SIZE): Bitmap {
        return Bitmap.createBitmap(pixelSize, pixelSize, Bitmap.Config.ARGB_8888)
    }

    /**
     * Intentionally does NOT call `bitmap.recycle()`: if a tile coroutine is cancelled while
     * `LokNativeCommandThread` is still inside `AndroidBitmap_lockPixels`, recycling from the main
     * thread would cause a native Use-After-Recycle race. Dropping the reference lets ART's
     * `NativeAllocationRegistry` release native pixel memory safely once no thread holds it.
     */
    @Suppress("UNUSED_PARAMETER")
    fun recycleSoftwareBitmap(bitmap: Bitmap) = Unit

    private fun releaseCachedTile(tile: CachedTile) {
        tile.release()
    }

    fun put(key: TileKey, buffer: HardwareBuffer): CachedTile? {
        val hardwareBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB))
        } else {
            null
        }
        // Bitmap.wrapHardwareBuffer acquires its own native AHardwareBuffer ref; close our Java handle immediately.
        if (!buffer.isClosed) {
            buffer.close()
        }
        if (hardwareBitmap == null) return null
        val entry = CachedTile(key, buffer = null, bitmap = hardwareBitmap)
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
