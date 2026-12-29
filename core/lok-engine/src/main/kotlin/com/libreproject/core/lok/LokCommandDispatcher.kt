package com.libreproject.core.lok

import com.libreproject.core.common.AppDiagnosticsLog
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/** Emitted when the single native engine thread exceeds its watchdog threshold without returning (G25). */
data class EngineWatchdogStall(
    val taskKind: String,
    val elapsedMillis: Long,
    val recovered: Boolean = false,
)

enum class LokCommandPriority(val rank: Int) {
    /**
     * All session lifecycle, input, UNO, JSDialog, part switch, and save operations share this
     * single FIFO tier so document state mutations never overtake one another.
     */
    P0_REALTIME(0),

    /** Visible viewport tile paints — prioritized ahead of speculative prefetch, behind user commands. */
    P1_UI_COMMAND(1),

    /** Speculative prefetch tiles and background memory trim requests. */
    P2_BACKGROUND(2),
}

/**
 * Serializes every LibreOfficeKit call onto a single dedicated native worker thread
 * to honor LibreOffice's global SolarMutex without blocking the Android Main thread.
 * Supports 3-tier priority ordering and instant cancellation of obsolete offscreen/zoom tiles.
 */
@Singleton
class LokCommandDispatcher internal constructor(
    private val watchdogPollIntervalMs: Long,
) {
    @Inject
    constructor() : this(WATCHDOG_POLL_MS)

    private val sequenceGen = AtomicLong(0L)
    private val queue = PriorityBlockingQueue<QueuedTask<*>>()
    private val running = AtomicBoolean(true)

    @Volatile
    private var activeTaskKind: String? = null
    private val activeTaskStartedAtMs = AtomicLong(0L)
    @Volatile
    private var activeTaskThresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS
    private val activeTaskStalled = AtomicBoolean(false)

    private val _stalls = MutableSharedFlow<EngineWatchdogStall>(extraBufferCapacity = 8)
    val stalls: SharedFlow<EngineWatchdogStall> = _stalls.asSharedFlow()

    private val workerThread = Thread({
        while (running.get() || !queue.isEmpty()) {
            val task = try {
                queue.take()
            } catch (_: InterruptedException) {
                if (!running.get()) break else continue
            }
            if (task.cancelled.get()) {
                continue
            }
            activeTaskKind = task.kind
            activeTaskThresholdMs = task.stallThresholdMs
            activeTaskStalled.set(false)
            activeTaskStartedAtMs.set(System.currentTimeMillis())
            try {
                task.execute()
            } finally {
                val startedAt = activeTaskStartedAtMs.getAndSet(0L)
                val wasStalled = activeTaskStalled.getAndSet(false)
                val finishedKind = activeTaskKind ?: task.kind
                activeTaskKind = null
                if (wasStalled && startedAt > 0L) {
                    val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(0L)
                    AppDiagnosticsLog.record("WATCHDOG", "recovered kind=$finishedKind elapsedMs=$elapsed")
                    _stalls.tryEmit(EngineWatchdogStall(finishedKind, elapsed, recovered = true))
                }
            }
        }
    }, "LokNativeCommandThread").apply {
        isDaemon = true
        priority = Thread.NORM_PRIORITY + 1
        start()
    }

    private val watchdogThread = Thread({
        while (running.get()) {
            try {
                Thread.sleep(watchdogPollIntervalMs)
            } catch (_: InterruptedException) {
                if (!running.get()) break else continue
            }
            val started = activeTaskStartedAtMs.get()
            if (started <= 0L) continue
            val elapsed = System.currentTimeMillis() - started
            val threshold = activeTaskThresholdMs
            if (elapsed >= threshold && activeTaskStalled.compareAndSet(false, true)) {
                val kind = activeTaskKind ?: "engine"
                AppDiagnosticsLog.record("WATCHDOG", "stalled kind=$kind elapsedMs=$elapsed pending=${queue.size}")
                _stalls.tryEmit(EngineWatchdogStall(kind, elapsed, recovered = false))
            }
        }
    }, "LokEngineWatchdog").apply {
        isDaemon = true
        start()
    }

    suspend fun <T> execute(
        priority: LokCommandPriority,
        tileTag: TileTaskTag? = null,
        taskKind: String = if (tileTag != null) "tile" else "command",
        stallThresholdMs: Long = DEFAULT_STALL_THRESHOLD_MS,
        block: () -> T,
    ): T {
        val deferred = CompletableDeferred<T>()
        val task = QueuedTask(
            priority = priority,
            sequence = sequenceGen.getAndIncrement(),
            tileTag = tileTag,
            kind = taskKind,
            stallThresholdMs = stallThresholdMs,
            deferred = deferred,
            block = block,
        )
        deferred.invokeOnCompletion { cause ->
            if (cause is CancellationException) {
                task.cancelled.set(true)
                queue.remove(task)
            }
        }
        queue.offer(task)
        return try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            task.cancelled.set(true)
            queue.remove(task)
            deferred.cancel(cancelled)
            throw cancelled
        }
    }

    /**
     * Queues [block] without waiting for it: for engine work started from a native callback thread,
     * which must never block on the engine thread. A failure is logged by nobody; [block] handles it.
     */
    fun submit(priority: LokCommandPriority, taskKind: String = "async", block: () -> Unit) {
        queue.offer(
            QueuedTask(
                priority = priority,
                sequence = sequenceGen.getAndIncrement(),
                tileTag = null,
                kind = taskKind,
                stallThresholdMs = DEFAULT_STALL_THRESHOLD_MS,
                deferred = CompletableDeferred<Unit>(),
                block = block,
            ),
        )
    }

    /**
     * Drops queued tile render requests for [sessionId] whose zoom differs from [keepZoomMilli]
     * or whose twip rectangle no longer intersects any of [visibleBounds].
     */
    fun cancelPendingTiles(
        sessionId: SessionId,
        keepZoomMilli: Int,
        visibleBounds: List<TwipRect>,
    ): Int {
        var cancelledCount = 0
        val iterator = queue.iterator()
        while (iterator.hasNext()) {
            val task = iterator.next()
            val tag = task.tileTag ?: continue
            if (tag.sessionId != sessionId) continue
            // Whole-part images (slideshow, thumbnails) do not belong to the canvas viewport.
            if (tag.tileKey.zoomMilli == TileKey.WHOLE_PART_ZOOM_MILLI) continue

            val staleZoom = tag.tileKey.zoomMilli != keepZoomMilli
            val offscreen = visibleBounds.isNotEmpty() && visibleBounds.none { tag.tileKey.tileTwipRect.intersects(it) }
            if (staleZoom || offscreen) {
                if (task.cancelled.compareAndSet(false, true)) {
                    iterator.remove()
                    task.deferred.cancel(CancellationException("Obsolete tile request dropped"))
                    cancelledCount++
                }
            }
        }
        return cancelledCount
    }

    /**
     * Moves a prefetch tile that still waits up to the tiles on screen, ahead of those requested after
     * it. `false` when it is not waiting any more, or not as a prefetch.
     */
    fun promoteTile(tag: TileTaskTag): Boolean {
        val task = queue.firstOrNull { it.tileTag == tag && it.priority == LokCommandPriority.P2_BACKGROUND } ?: return false
        // The queue sorts on insertion only: the priority may change just while the task is out of it.
        if (!queue.remove(task)) return false
        task.priority = LokCommandPriority.P1_UI_COMMAND
        queue.offer(task)
        return true
    }

    fun pendingCount(): Int = queue.size

    fun shutdown() {
        running.set(false)
        workerThread.interrupt()
        watchdogThread.interrupt()
    }

    data class TileTaskTag(
        val sessionId: SessionId,
        val tileKey: TileKey,
    )

    private class QueuedTask<T>(
        @Volatile var priority: LokCommandPriority,
        val sequence: Long,
        val tileTag: TileTaskTag?,
        val kind: String,
        val stallThresholdMs: Long,
        val deferred: CompletableDeferred<T>,
        val block: () -> T,
    ) : Comparable<QueuedTask<*>> {
        val cancelled = AtomicBoolean(false)

        override fun compareTo(other: QueuedTask<*>): Int {
            val prioCmp = priority.rank.compareTo(other.priority.rank)
            return if (prioCmp != 0) prioCmp else sequence.compareTo(other.sequence)
        }

        fun execute() {
            if (cancelled.get() || deferred.isCancelled) return
            try {
                val value = block()
                deferred.complete(value)
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
            }
        }
    }

    companion object {
        const val DEFAULT_STALL_THRESHOLD_MS = 15_000L
        const val HEAVY_OP_STALL_THRESHOLD_MS = 45_000L
        private const val WATCHDOG_POLL_MS = 1_000L
    }
}
