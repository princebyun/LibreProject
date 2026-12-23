package com.libreproject.core.lok

import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LokCommandDispatcherTest {

    private lateinit var dispatcher: LokCommandDispatcher

    @Before
    fun setUp() {
        dispatcher = LokCommandDispatcher()
    }

    @After
    fun tearDown() {
        dispatcher.shutdown()
    }

    @Test
    fun priorityQueue_executesP0BeforeP1AndP2_onSingleNativeThread() = runBlocking {
        val blockerStarted = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val threadIds = Collections.synchronizedSet(mutableSetOf<Long>())

        // Hold the worker thread so queued tasks accumulate and sort strictly by priority.
        val blocker = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                threadIds += Thread.currentThread().id
                blockerStarted.countDown()
                gate.await(2, TimeUnit.SECONDS)
                order += "blocker"
            }
        }
        assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))

        val p2 = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND) {
                threadIds += Thread.currentThread().id
                order += "P2"
            }
        }
        val p1 = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P1_UI_COMMAND) {
                threadIds += Thread.currentThread().id
                order += "P1"
            }
        }
        val p0 = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                threadIds += Thread.currentThread().id
                order += "P0"
            }
        }
        gate.countDown()

        awaitAll(blocker, p2, p1, p0)

        assertEquals(listOf("blocker", "P0", "P1", "P2"), order)
        assertEquals(1, threadIds.size)
    }

    @Test
    fun cancelPendingTiles_dropsStaleZoomAndOffscreenTiles_butKeepsVisibleTiles() = runBlocking {
        val blockerStarted = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val sessionId = SessionId("s1")
        val visibleBounds = TwipRect(Twip(0), Twip(0), Twip(4000), Twip(4000))

        val blocker = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                blockerStarted.countDown()
                gate.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))

        val staleZoomTile = TileKey(ViewId(0), 0, zoomMilli = 500, tileTwipRect = TwipRect(Twip(0), Twip(0), Twip(1000), Twip(1000)))
        val offscreenTile = TileKey(ViewId(0), 0, zoomMilli = 1000, tileTwipRect = TwipRect(Twip(9000), Twip(9000), Twip(1000), Twip(1000)))
        val visibleTile = TileKey(ViewId(0), 0, zoomMilli = 1000, tileTwipRect = TwipRect(Twip(500), Twip(500), Twip(1000), Twip(1000)))
        // A slideshow/thumbnail image of another slide: neither the canvas zoom nor its viewport applies.
        val wholePartImage = TileKey(
            ViewId(0),
            partIndex = 3,
            zoomMilli = TileKey.WHOLE_PART_ZOOM_MILLI,
            tileTwipRect = TwipRect(Twip(0), Twip(0), Twip(20000), Twip(20000)),
        )

        val staleJob = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND, LokCommandDispatcher.TileTaskTag(sessionId, staleZoomTile)) { "stale" }
        }
        val offscreenJob = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND, LokCommandDispatcher.TileTaskTag(sessionId, offscreenTile)) { "offscreen" }
        }
        val visibleJob = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND, LokCommandDispatcher.TileTaskTag(sessionId, visibleTile)) { "visible" }
        }
        val wholePartJob = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND, LokCommandDispatcher.TileTaskTag(sessionId, wholePartImage)) { "slide" }
        }

        val dropped = dispatcher.cancelPendingTiles(sessionId, keepZoomMilli = 1000, visibleBounds = listOf(visibleBounds))
        gate.countDown()

        assertEquals(2, dropped)
        blocker.await()
        assertEquals("visible", visibleJob.await())
        assertEquals("slide", wholePartJob.await())
        assertTrue(runCatching { staleJob.await() }.exceptionOrNull() is CancellationException)
        assertTrue(runCatching { offscreenJob.await() }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun promotedPrefetchTile_runsBeforeOtherTilesButAfterCommandsAndCanStillBeCancelled() = runBlocking {
        val blockerStarted = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        fun tag(y: Long) = LokCommandDispatcher.TileTaskTag(
            SessionId("s1"),
            TileKey(ViewId(0), 0, zoomMilli = 1000, tileTwipRect = TwipRect(Twip(0), Twip(y), Twip(1000), Twip(1000))),
        )
        fun queue(name: String, priority: LokCommandPriority, tag: LokCommandDispatcher.TileTaskTag? = null) =
            async(start = CoroutineStart.UNDISPATCHED) { dispatcher.execute(priority, tag) { order += name } }

        val blocker = async(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                blockerStarted.countDown()
                gate.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))
        val jobs = listOf(
            queue("prefetch 1", LokCommandPriority.P2_BACKGROUND, tag(1000)),
            queue("prefetch 2", LokCommandPriority.P2_BACKGROUND, tag(2000)),
            queue("visible", LokCommandPriority.P1_UI_COMMAND, tag(0)),
            queue("command", LokCommandPriority.P0_REALTIME),
        )
        val abandoned = queue("abandoned", LokCommandPriority.P2_BACKGROUND, tag(3000))

        assertTrue(dispatcher.promoteTile(tag(2000)))
        assertFalse("Already promoted", dispatcher.promoteTile(tag(2000)))
        assertFalse("Was never a prefetch", dispatcher.promoteTile(tag(0)))
        assertFalse("Not requested", dispatcher.promoteTile(tag(9000)))
        assertTrue(dispatcher.promoteTile(tag(3000)))
        abandoned.cancel()
        abandoned.join()
        gate.countDown()
        blocker.await()
        jobs.awaitAll()

        assertEquals(listOf("command", "prefetch 2", "visible", "prefetch 1"), order)
        assertFalse("Nothing waits any more", dispatcher.promoteTile(tag(1000)))
    }

    @Test
    fun exceptionInCommand_doesNotBreakSubsequentExecutions() = runBlocking {
        val failed = runCatching {
            dispatcher.execute<Unit>(LokCommandPriority.P1_UI_COMMAND) {
                throw IllegalStateException("Simulated native error")
            }
        }
        assertTrue(failed.isFailure)

        val next = dispatcher.execute(LokCommandPriority.P0_REALTIME) { 42 }
        assertEquals(42, next)
    }

    @Test
    fun callerCoroutineCancellation_cancelsAndRemovesQueuedTaskBeforeExecution() = runBlocking {
        val blockerStarted = CountDownLatch(1)
        val gate = CountDownLatch(1)
        val cancelledBlockExecuted = AtomicBoolean(false)

        val blocker = async(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P0_REALTIME) {
                blockerStarted.countDown()
                gate.await(2, TimeUnit.SECONDS)
            }
        }
        assertTrue(blockerStarted.await(2, TimeUnit.SECONDS))

        val cancelledJob = launch(start = CoroutineStart.UNDISPATCHED) {
            dispatcher.execute(LokCommandPriority.P2_BACKGROUND) {
                cancelledBlockExecuted.set(true)
            }
        }
        assertEquals(1, dispatcher.pendingCount())

        cancelledJob.cancel()
        cancelledJob.join()
        assertEquals(0, dispatcher.pendingCount())

        gate.countDown()
        blocker.await()
        // Drain worker thread to be sure the cancelled task never runs
        assertEquals("ok", dispatcher.execute(LokCommandPriority.P2_BACKGROUND) { "ok" })
        assertFalse("Cancelled caller's task block must not execute", cancelledBlockExecuted.get())
    }
}
