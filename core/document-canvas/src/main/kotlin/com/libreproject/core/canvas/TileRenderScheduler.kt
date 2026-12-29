package com.libreproject.core.canvas

import android.view.Choreographer
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

private class TileInvalidation(val sequence: Long, val partIndex: Int, val dirtyRect: TwipRect?)

private const val MAX_TRACKED_INVALIDATIONS = 64

/** Twips one tile of [tilePx] covers: with [tilePx] the scale the engine is told to lay out for. */
internal fun clientZoomTileTwips(tilePx: Int, snapshot: ViewportSnapshot): Int =
    TwipConverter.pxToTwip(tilePx.toDouble(), snapshot.dpi, snapshot.zoomMilli)
        .value
        .coerceIn(1L, Int.MAX_VALUE.toLong())
        .toInt()

internal enum class TileRenderOutcome {
    COMMITTED,
    STALE,
    FAILED,
}

internal interface TileRenderExecutor {
    fun hasCached(key: TileKey): Boolean
    fun invalidate(partIndex: Int, dirtyRect: TwipRect?, sequence: Long)
    fun adaptCapacity(viewportWidthPx: Int, viewportHeightPx: Int)

    /** Drops every cached tile. */
    fun releaseTiles()

    /** [canCommit] takes the invalidation sequence the engine had reached when it painted the tile. */
    suspend fun renderTile(
        sessionId: SessionId,
        key: TileKey,
        isPrefetch: Boolean,
        canCommit: (paintedAt: Long) -> Boolean,
    ): TileRenderOutcome

    /** The tile [key], requested as a prefetch, is on screen now. */
    fun promote(sessionId: SessionId, key: TileKey)
}

internal interface FrameDispatchScheduler {
    fun schedule(onFrame: () -> Unit)
    fun cancel()
}

internal class ChoreographerFrameScheduler : FrameDispatchScheduler {
    private val choreographer = Choreographer.getInstance()
    private var pendingCallback: Choreographer.FrameCallback? = null

    override fun schedule(onFrame: () -> Unit) {
        if (pendingCallback != null) return
        val callback = Choreographer.FrameCallback {
            pendingCallback = null
            onFrame()
        }
        pendingCallback = callback
        choreographer.postFrameCallback(callback)
    }

    override fun cancel() {
        val current = pendingCallback ?: return
        pendingCallback = null
        choreographer.removeFrameCallback(current)
    }
}

internal class AndroidTileRenderExecutor(
    private val tileCache: HardwareBufferTileCache,
    private val lokEngineGateway: LokEngineGateway,
) : TileRenderExecutor {
    // A stale tile stays on screen but still needs its re-render.
    override fun hasCached(key: TileKey): Boolean = tileCache.isFresh(key)

    override fun invalidate(partIndex: Int, dirtyRect: TwipRect?, sequence: Long) {
        tileCache.invalidate(partIndex, dirtyRect, sequence)
    }

    override fun adaptCapacity(viewportWidthPx: Int, viewportHeightPx: Int) {
        tileCache.adaptCapacityForViewport(viewportWidthPx, viewportHeightPx)
    }

    override fun releaseTiles() {
        tileCache.clearAll()
    }

    override suspend fun renderTile(
        sessionId: SessionId,
        key: TileKey,
        isPrefetch: Boolean,
        canCommit: (paintedAt: Long) -> Boolean,
    ): TileRenderOutcome {
        // Defer bitmap allocation until the native queue starts painting so cancelled tiles allocate nothing (#53).
        val rendered = lokEngineGateway.renderTileToBitmap(
            sessionId = sessionId,
            key = key,
            bitmapProvider = { tileCache.acquireSoftwareBitmap(key.pixelSize) },
            isSpeculativePrefetch = isPrefetch,
        )
        // Never call bitmap.recycle() on cancellation, failure, or staleness: LokNativeCommandThread
        // may still hold locked pixels on coroutine cancellation, and ART NativeAllocationRegistry
        // reclaims native pixel memory deterministically once all references are dropped.
        val (bitmap, paintedAt) = rendered.getOrElse { return TileRenderOutcome.FAILED }
        if (!canCommit(paintedAt)) return TileRenderOutcome.STALE
        tileCache.putBitmap(key, bitmap, paintedAt)
        return TileRenderOutcome.COMMITTED
    }

    override fun promote(sessionId: SessionId, key: TileKey) = lokEngineGateway.promoteTile(sessionId, key)
}

/**
 * Coordinates tile grid dispatch, invalidation staleness checks, bounded retry on transient
 * failures, and initial document-configuration gating (preventing an `A4_PAGE` double tile wave)
 * for the pure Compose Draw-Phase tile compositor (ADR-04).
 */
internal class TileRenderScheduler(
    @Volatile private var session: DocumentSession,
    @Volatile private var viewportController: ViewportController,
    private val executor: TileRenderExecutor,
    private val cancelPendingTiles: (SessionId, Int, List<TwipRect>) -> Unit,
    private val scope: CoroutineScope,
    private val onTilesVisualChanged: () -> Unit,
    private val onClientZoomChanged: (SessionId, tilePx: Int, tileTwips: Int) -> Unit = { _, _, _ -> },
    private val onClientVisibleAreaChanged: (SessionId, TwipRect) -> Unit = { _, _ -> },
    private val frameScheduler: FrameDispatchScheduler = ChoreographerFrameScheduler(),
    private val maxRetries: Int = DEFAULT_MAX_TILE_RETRIES,
    private val retryDelayBaseMs: Long = DEFAULT_RETRY_DELAY_BASE_MS,
    private val zoomSettleDelayMs: Long = DEFAULT_ZOOM_SETTLE_DELAY_MS,
    private val visibleAreaSyncDelayMs: Long = DEFAULT_VISIBLE_AREA_SYNC_DELAY_MS,
    private val hiddenReleaseDelayMs: Long = DEFAULT_HIDDEN_RELEASE_DELAY_MS,
) {
    /** The requested tiles, and whether each still waits as a prefetch. */
    private val inFlightTiles = ConcurrentHashMap<TileKey, Boolean>()
    private val retryPendingKeys = ConcurrentHashMap.newKeySet<TileKey>()
    private val failedAttempts = ConcurrentHashMap<TileKey, Int>()

    private val invalidationLock = Any()
    private val recentInvalidations = ArrayDeque<TileInvalidation>()

    /** The latest sequence no longer in [recentInvalidations]. */
    private var forgottenInvalidation = 0L

    @Volatile
    private var documentConfigured = false

    @Volatile
    private var active = true

    /** Nobody sees this window (other task, home screen, screen off): no tile is requested meanwhile. */
    @Volatile
    private var windowHidden = false

    /** Hidden so long that the tiles were dropped: late renders must not fill the cache again. */
    @Volatile
    private var tilesReleased = false
    private var hiddenReleaseJob: Job? = null

    private var lastCancelledZoomMilli: Int = -1
    private var lastCancelledPrefetchBounds: List<TwipRect> = emptyList()
    private var lastSentClientZoomTilePx: Int = -1
    private var lastSentClientZoomTileTwips: Int = -1
    private var lastSentVisibleArea: TwipRect = TwipRect.EMPTY
    private var visibleAreaSyncJob: Job? = null

    /**
     * True while fingers pinch. Every pinch frame changes the zoom, so requesting the exact-zoom grid
     * each frame would only queue work the next frame cancels; instead the compositor shows the
     * cached tiles scaled (draw pass 2) and the real tiles are requested once the pinch pauses for
     * [zoomSettleDelayMs] or ends.
     */
    @Volatile
    private var zoomGestureActive = false
    private var deferredWhileZooming = false
    private var zoomSettleJob: Job? = null

    /** The fingers started changing the zoom: hold tile requests until [endZoomGesture] or a pause. */
    fun beginZoomGesture() {
        if (!active || zoomGestureActive) return
        zoomGestureActive = true
        deferredWhileZooming = false
    }

    /** The pinch ended: request the tiles for the final zoom in one pass. */
    fun endZoomGesture() {
        if (!zoomGestureActive) return
        zoomGestureActive = false
        zoomSettleJob?.cancel()
        zoomSettleJob = null
        if (deferredWhileZooming) {
            deferredWhileZooming = false
            onViewportTransformed()
        }
    }

    private fun flushSettledZoom() {
        if (!active || !zoomGestureActive || !deferredWhileZooming) return
        deferredWhileZooming = false
        applyViewportTransform()
    }

    val isDocumentConfigured: Boolean
        get() = documentConfigured

    /** Marks that [ViewportController.configureDocument] has run with real session dimensions. */
    fun markDocumentConfigured(updatedSession: DocumentSession) {
        if (!active) return
        session = updatedSession
        documentConfigured = true
        failedAttempts.clear()
        onTilesVisualChanged()
        onViewportTransformed()
    }

    fun updateViewportController(updated: ViewportController) {
        if (viewportController === updated) return
        viewportController = updated
        if (documentConfigured) {
            onViewportTransformed()
        }
    }

    fun onViewportTransformed() {
        if (!active || !documentConfigured) return
        if (zoomGestureActive) {
            deferredWhileZooming = true
            zoomSettleJob?.cancel()
            zoomSettleJob = scope.launch {
                delay(zoomSettleDelayMs)
                flushSettledZoom()
            }
            return
        }
        applyViewportTransform()
    }

    private fun applyViewportTransform() {
        // Not a reason to retry failed tiles: panning does not change their content, and clearing the
        // budget here on every pan frame let a tile that keeps failing be requested again each frame.
        val snap = viewportController.currentSnapshot()
        if (snap.viewportWidthPx > 0 && snap.viewportHeightPx > 0) {
            syncClientZoomAndVisibleArea(snap)
        }
        // Keep the 1-tile prefetch ring alive while panning so prefetched tiles are not cancelled every frame.
        val prefetchBounds = viewportController.prefetchDocumentTwipRects(ringTiles = 1)
        if (snap.zoomMilli != lastCancelledZoomMilli || prefetchBounds != lastCancelledPrefetchBounds) {
            lastCancelledZoomMilli = snap.zoomMilli
            lastCancelledPrefetchBounds = prefetchBounds
            cancelPendingTiles(session.sessionId, snap.zoomMilli, prefetchBounds)
        }
        // Not scheduleDispatch(): a settle pass mid-pinch must dispatch, not be deferred again.
        scheduleDispatchNow()
    }

    private fun syncClientZoomAndVisibleArea(snap: ViewportSnapshot) {
        val tilePx = viewportController.tileSizePx.coerceAtLeast(1)
        val tileTwips = clientZoomTileTwips(tilePx, snap)
        if (tilePx != lastSentClientZoomTilePx || tileTwips != lastSentClientZoomTileTwips) {
            lastSentClientZoomTilePx = tilePx
            lastSentClientZoomTileTwips = tileTwips
            onClientZoomChanged(session.sessionId, tilePx, tileTwips)
        }
        val visibleRect = viewportController.visibleDocumentTwipRect()
        if (visibleRect.isEmpty || visibleRect == lastSentVisibleArea) return
        if (lastSentVisibleArea.isEmpty || visibleAreaSyncDelayMs <= 0L) {
            visibleAreaSyncJob?.cancel()
            visibleAreaSyncJob = null
            lastSentVisibleArea = visibleRect
            onClientVisibleAreaChanged(session.sessionId, visibleRect)
        } else {
            visibleAreaSyncJob?.cancel()
            visibleAreaSyncJob = scope.launch {
                delay(visibleAreaSyncDelayMs)
                if (!active || !documentConfigured) return@launch
                val currentVisible = viewportController.visibleDocumentTwipRect()
                if (!currentVisible.isEmpty && currentVisible != lastSentVisibleArea) {
                    lastSentVisibleArea = currentVisible
                    onClientVisibleAreaChanged(session.sessionId, currentVisible)
                }
            }
        }
    }

    /**
     * Marks tiles intersecting [dirtyRect] and painted before [sequence] stale and requests them again.
     * This arrives some time after the change: tiles the engine painted in between already show it.
     */
    fun invalidateTiles(partIndex: Int, dirtyRect: TwipRect?, sequence: Long) {
        if (!active) return
        executor.invalidate(partIndex, dirtyRect, sequence)
        failedAttempts.clear()
        synchronized(invalidationLock) {
            recentInvalidations.addLast(TileInvalidation(sequence, partIndex, dirtyRect))
            while (recentInvalidations.size > MAX_TRACKED_INVALIDATIONS) {
                forgottenInvalidation = maxOf(forgottenInvalidation, recentInvalidations.removeFirst().sequence)
            }
        }
        onTilesVisualChanged()
        if (documentConfigured) {
            scheduleDispatch()
        }
    }

    /**
     * The host window is no longer visible. Its tiles stay for [hiddenReleaseDelayMs], so a quick look at
     * another window costs nothing, and are then dropped: each open document window holds 24-64 MiB.
     */
    fun onWindowHidden() {
        if (!active || windowHidden) return
        windowHidden = true
        hiddenReleaseJob = scope.launch {
            delay(hiddenReleaseDelayMs)
            tilesReleased = true
            executor.releaseTiles()
        }
    }

    /** The host window is visible (again): requests what was dropped or changed while it was hidden. */
    fun onWindowVisible() {
        if (!active) return
        hiddenReleaseJob?.cancel()
        hiddenReleaseJob = null
        windowHidden = false
        tilesReleased = false
        failedAttempts.clear()
        onTilesVisualChanged()
        if (documentConfigured) {
            scheduleDispatch()
        }
    }

    /** Called after memory-trim evicted cached tiles so visible gaps refetch immediately. */
    fun onCacheTrimmed() {
        if (!active) return
        failedAttempts.clear()
        onTilesVisualChanged()
        if (documentConfigured) {
            scheduleDispatch()
        }
    }

    /** Draw-phase query checking whether a missing visible tile should trigger a coalesced dispatch. */
    fun shouldRequestTile(key: TileKey): Boolean {
        if (!active || !documentConfigured) return false
        if (inFlightTiles.containsKey(key) || key in retryPendingKeys) return false
        val attempts = failedAttempts[key] ?: 0
        return attempts <= maxRetries
    }

    /** Coalesces bursts of viewport/tile events into a single tile-dispatch pass on the next vsync. */
    fun scheduleDispatch() {
        if (!active || !documentConfigured) return
        if (zoomGestureActive) {
            // Invalidations and draw-phase gaps during a pinch are served by the settle/end pass.
            deferredWhileZooming = true
            return
        }
        scheduleDispatchNow()
    }

    private fun scheduleDispatchNow() {
        frameScheduler.schedule {
            dispatchMissingTiles()
        }
    }

    fun close() {
        active = false
        zoomGestureActive = false
        zoomSettleJob?.cancel()
        zoomSettleJob = null
        visibleAreaSyncJob?.cancel()
        visibleAreaSyncJob = null
        hiddenReleaseJob?.cancel()
        hiddenReleaseJob = null
        frameScheduler.cancel()
        inFlightTiles.clear()
        retryPendingKeys.clear()
        failedAttempts.clear()
    }

    internal fun dispatchMissingTiles() {
        if (!active || !documentConfigured || windowHidden) return
        val snap = viewportController.currentSnapshot()
        if (snap.viewportWidthPx <= 0 || snap.viewportHeightPx <= 0) return
        executor.adaptCapacity(snap.viewportWidthPx, snap.viewportHeightPx)

        val activeSession = session
        val placements = viewportController.computeTileGrid(activeSession.primaryViewId, includePrefetchRing = true)
        for (placement in placements) {
            val key = placement.key
            if (executor.hasCached(key)) continue
            if (!placement.isPrefetch && inFlightTiles.replace(key, true, false)) {
                executor.promote(activeSession.sessionId, key)
                continue
            }
            if (!shouldRequestTile(key)) continue
            if (inFlightTiles.putIfAbsent(key, placement.isPrefetch) != null) continue

            scope.launch {
                try {
                    val outcome = executor.renderTile(
                        sessionId = activeSession.sessionId,
                        key = key,
                        isPrefetch = placement.isPrefetch,
                        canCommit = { paintedAt -> active && !tilesReleased && !invalidatedSince(paintedAt, key) },
                    )
                    inFlightTiles.remove(key)
                    when (outcome) {
                        TileRenderOutcome.COMMITTED -> {
                            failedAttempts.remove(key)
                            if (!placement.isPrefetch || isCurrentlyVisible(key)) {
                                onTilesVisualChanged()
                            }
                        }
                        TileRenderOutcome.STALE -> {
                            // Rendered content predates an invalidation: refetch fresh tile next frame.
                            scheduleDispatch()
                        }
                        TileRenderOutcome.FAILED -> {
                            handleTileFailure(key)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } finally {
                    inFlightTiles.remove(key)
                }
            }
        }
    }

    private fun handleTileFailure(key: TileKey) {
        val nextAttempt = (failedAttempts[key] ?: 0) + 1
        failedAttempts[key] = nextAttempt
        if (nextAttempt <= maxRetries && active) {
            if (retryPendingKeys.add(key)) {
                scope.launch {
                    try {
                        delay(retryDelayBaseMs * nextAttempt)
                        retryPendingKeys.remove(key)
                        if (active) {
                            scheduleDispatch()
                        }
                    } finally {
                        retryPendingKeys.remove(key)
                    }
                }
            }
        }
    }

    private fun isCurrentlyVisible(key: TileKey): Boolean {
        val snap = viewportController.currentSnapshot()
        if (key.partIndex != snap.partIndex || key.zoomMilli != snap.zoomMilli) return false
        return viewportController.isVisible(key.tileTwipRect)
    }

    private fun invalidatedSince(sequence: Long, key: TileKey): Boolean = synchronized(invalidationLock) {
        if (forgottenInvalidation > sequence) return true // where it was is no longer known: assume stale
        return recentInvalidations.any { inv ->
            inv.sequence > sequence &&
                (inv.partIndex < 0 || inv.partIndex == key.partIndex) &&
                (inv.dirtyRect == null || inv.dirtyRect.intersects(key.tileTwipRect))
        }
    }

    companion object {
        const val DEFAULT_MAX_TILE_RETRIES = 2
        const val DEFAULT_RETRY_DELAY_BASE_MS = 180L

        /** A pinch held still this long gets its exact-zoom tiles without lifting the fingers. */
        const val DEFAULT_ZOOM_SETTLE_DELAY_MS = 150L

        /** Coalesces rapid pan/fling frames before reporting the client visible area to LOK. */
        const val DEFAULT_VISIBLE_AREA_SYNC_DELAY_MS = 100L

        /** How long a hidden window keeps its tiles for a return without re-rendering. */
        const val DEFAULT_HIDDEN_RELEASE_DELAY_MS = 60_000L
    }
}
