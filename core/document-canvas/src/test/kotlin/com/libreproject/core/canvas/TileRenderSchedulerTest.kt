package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TileRenderSchedulerTest {

    private class ManualFrameScheduler : FrameDispatchScheduler {
        private var pending: (() -> Unit)? = null
        var scheduledCount: Int = 0
            private set
        var cancelledCount: Int = 0
            private set

        override fun schedule(onFrame: () -> Unit) {
            if (pending != null) return
            scheduledCount++
            pending = onFrame
        }

        override fun cancel() {
            if (pending != null) {
                pending = null
                cancelledCount++
            }
        }

        fun runFrameIfScheduled(): Boolean {
            val block = pending ?: return false
            pending = null
            block()
            return true
        }
    }

    private class FakeTileRenderExecutor(
        private val onRender: suspend (TileKey, Boolean, () -> Boolean) -> TileRenderOutcome,
    ) : TileRenderExecutor {
        val cache = LinkedHashSet<TileKey>()
        val requestedKeys = mutableListOf<TileKey>()
        val promotedKeys = mutableListOf<TileKey>()
        var invalidatedCount = 0

        /** The engine's invalidation sequence; a render reads it as it starts, like the engine does. */
        var engineSequence = 0L

        /** Until this completes, requested tiles wait in the engine's queue. */
        var queueGate: CompletableDeferred<Unit>? = null

        override fun hasCached(key: TileKey): Boolean = key in cache

        override fun invalidate(partIndex: Int, dirtyRect: TwipRect?, sequence: Long) {
            invalidatedCount++
            cache.removeAll { key ->
                key.partIndex == partIndex && (dirtyRect == null || key.tileTwipRect.intersects(dirtyRect))
            }
        }

        override fun adaptCapacity(viewportWidthPx: Int, viewportHeightPx: Int) = Unit

        override fun releaseTiles() = cache.clear()

        override suspend fun renderTile(
            sessionId: SessionId,
            key: TileKey,
            isPrefetch: Boolean,
            canCommit: (paintedAt: Long) -> Boolean,
        ): TileRenderOutcome {
            requestedKeys += key
            queueGate?.await()
            val paintedAt = engineSequence
            val outcome = onRender(key, isPrefetch) { canCommit(paintedAt) }
            if (outcome == TileRenderOutcome.COMMITTED) {
                cache += key
            }
            return outcome
        }

        override fun promote(sessionId: SessionId, key: TileKey) {
            promotedKeys += key
        }
    }

    private fun sampleSession(
        size: TwipRect = TwipRect(Twip.ZERO, Twip.ZERO, Twip(15_875L), Twip(8_930L)),
    ): DocumentSession = DocumentSession(
        sessionId = SessionId("s1"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///deck.pptx"),
        workingFilePath = "/tmp/deck.pptx",
        displayName = "deck.pptx",
        mimeType = "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        family = DocumentFamily.IMPRESS,
        pageOrPartCount = 1,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Slide 1", "h0")),
        documentSizeTwips = size,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )

    @Test
    fun beforeDocumentConfigured_viewportSizeChangeDoesNotFirePrematureA4TileWave() = runTest {
        val session = sampleSession()
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        val frames = ManualFrameScheduler()
        var cancelCalls = 0
        var visualChanges = 0
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }

        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> cancelCalls++ },
            scope = this,
            onTilesVisualChanged = { visualChanges++ },
            frameScheduler = frames,
        )
        controller.setRevisionListener { scheduler.onViewportTransformed() }

        // Layout sizes the viewport before LaunchedEffect configures the real slide dimensions.
        controller.updateViewportSize(widthPx = 1080, heightPx = 720, fitWidthIfUnset = true)
        assertFalse(scheduler.isDocumentConfigured)
        assertEquals(0, frames.scheduledCount)
        assertEquals(0, cancelCalls)
        assertTrue(executor.requestedKeys.isEmpty())

        // Now LaunchedEffect configures the real slide size and marks the document configured.
        controller.configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = true, resetScroll = true)
        scheduler.markDocumentConfigured(session)
        val realZoom = controller.currentSnapshot().zoomMilli

        assertTrue(scheduler.isDocumentConfigured)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()

        assertTrue(executor.requestedKeys.isNotEmpty())
        assertTrue(
            "Every initial tile must use the real configured zoom ($realZoom), never premature A4 zoom",
            executor.requestedKeys.all { it.zoomMilli == realZoom },
        )
        assertTrue(visualChanges > 0)
        scheduler.close()
    }

    @Test
    fun transientTileFailure_retriesUpToMaxRetriesAndThenStopsLooping() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        var attempts = 0
        val executor = FakeTileRenderExecutor { _, _, _ ->
            attempts++
            TileRenderOutcome.FAILED
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
            maxRetries = 2,
            retryDelayBaseMs = 100L,
        )

        scheduler.markDocumentConfigured(session)
        // Initial attempt (1)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(1, attempts)

        // Backoff retry #1 (100ms) does not fire prematurely, then fires at 100ms -> attempt 2
        advanceTimeBy(99L)
        runCurrent()
        assertFalse(frames.runFrameIfScheduled())
        advanceTimeBy(1L)
        runCurrent()
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(2, attempts)

        // Backoff retry #2 (200ms) -> attempt 3 (exhausts maxRetries=2)
        advanceTimeBy(200L)
        runCurrent()
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(3, attempts)

        // Further frames / draw queries must not spin infinitely.
        val key = controller.computeTileGrid(session.primaryViewId, includePrefetchRing = false).first().key
        assertFalse(scheduler.shouldRequestTile(key))
        advanceTimeBy(5_000L)
        runCurrent()
        assertFalse(frames.runFrameIfScheduled())
        assertEquals(3, attempts)

        // Panning does not refill the budget: every pan frame used to clear it, re-requesting the tile per frame.
        repeat(5) {
            controller.panBy(1f, 0f)
            scheduler.onViewportTransformed()
            frames.runFrameIfScheduled()
            runCurrent()
        }
        assertFalse(scheduler.shouldRequestTile(key))
        assertEquals(3, attempts)

        // Returning window to VISIBLE resets failure budget and allows recovery.
        scheduler.onWindowVisible()
        assertTrue(scheduler.shouldRequestTile(key))
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(4, attempts)
        // Drain pending retry coroutine cleanly after closing scheduler.
        scheduler.close()
        advanceTimeBy(500L)
        runCurrent()
    }

    @Test
    fun transientTileFailure_recoversOnSecondAttemptAndTriggersVisualRedraw() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        var attempts = 0
        var visualChanges = 0
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            attempts++
            if (attempts == 1) TileRenderOutcome.FAILED
            else if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = { visualChanges++ },
            frameScheduler = frames,
            maxRetries = 2,
            retryDelayBaseMs = 50L,
        )

        scheduler.markDocumentConfigured(session)
        val baselineVisual = visualChanges
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(1, attempts)
        assertEquals(baselineVisual, visualChanges)

        advanceTimeBy(50L)
        runCurrent()
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(2, attempts)
        assertEquals(1, executor.cache.size)
        assertEquals(baselineVisual + 1, visualChanges)
        scheduler.close()
    }

    @Test
    fun invalidationDuringInFlightRender_marksResultStaleAndRefetchesFreshTile() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val firstRenderGate = CompletableDeferred<Unit>()
        var renderCalls = 0
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            renderCalls++
            if (renderCalls == 1) {
                firstRenderGate.await()
            }
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
        )

        scheduler.markDocumentConfigured(session)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(1, renderCalls)

        // Document edits invalidate tiles while render #1 is still in flight.
        scheduler.invalidateTiles(partIndex = 0, dirtyRect = null, sequence = ++executor.engineSequence)
        // Release render #1: canCommit() must now return false (STALE) and schedule render #2.
        firstRenderGate.complete(Unit)
        runCurrent()
        assertEquals(0, executor.cache.size)

        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(2, renderCalls)
        assertEquals(1, executor.cache.size)
        scheduler.close()
    }

    @Test
    fun tilePaintedAfterAChange_isKeptWhetherTheChangeIsReportedBeforeOrAfterThePaint() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val renderGate = CompletableDeferred<Unit>()
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            renderGate.await()
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val queueGate = CompletableDeferred<Unit>().also { executor.queueGate = it }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
        )
        scheduler.markDocumentConfigured(session)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(1, executor.requestedKeys.size)

        // More changes than are remembered while the tile waits in the queue, numbered with gaps (other
        // documents share the engine). The last two are reported only once the tile is being painted.
        val changes = (1L..100L).map { it * 3 }
        changes.dropLast(2).forEach { scheduler.invalidateTiles(partIndex = 0, dirtyRect = null, sequence = it) }
        executor.engineSequence = changes.last()
        queueGate.complete(Unit)
        runCurrent()
        changes.takeLast(2).forEach { scheduler.invalidateTiles(partIndex = 0, dirtyRect = null, sequence = it) }
        renderGate.complete(Unit)
        runCurrent()

        assertEquals(executor.requestedKeys.toSet(), executor.cache.toSet())
        frames.runFrameIfScheduled()
        runCurrent()
        assertEquals("Painted once", 1, executor.requestedKeys.size)
        scheduler.close()
    }

    @Test
    fun tilePaintedBeforeMoreChangesThanAreRemembered_isPaintedAgain() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val renderGate = CompletableDeferred<Unit>()
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            renderGate.await()
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
        )
        scheduler.markDocumentConfigured(session)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()

        // Only the first change touches the tile, and it is forgotten by the time the paint ends.
        scheduler.invalidateTiles(partIndex = 0, dirtyRect = null, sequence = 1L)
        (2L..100L).forEach { scheduler.invalidateTiles(partIndex = 5, dirtyRect = null, sequence = it) }
        executor.engineSequence = 100L
        renderGate.complete(Unit)
        runCurrent()
        assertTrue(executor.cache.isEmpty())

        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertEquals(2, executor.requestedKeys.size)
        assertEquals(1, executor.cache.size)
        scheduler.close()
    }

    @Test
    fun prefetchTileEnteringViewportDuringRender_notifiesVisualChangeImmediately() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000L), Twip(12_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val prefetchGate = CompletableDeferred<Unit>()
        var visualChanges = 0
        var prefetchStarted = 0
        val executor = FakeTileRenderExecutor { _, isPrefetch, canCommit ->
            if (isPrefetch) {
                prefetchStarted++
                prefetchGate.await()
            }
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = { visualChanges++ },
            frameScheduler = frames,
        )

        scheduler.markDocumentConfigured(session)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertTrue("Expected at least one speculative prefetch tile to start", prefetchStarted > 0)
        val afterVisibleCommits = visualChanges

        // Pan deep enough into the prefetch ring (col 2 starts at 512 px) before those prefetch tiles finish.
        controller.panBy(deltaXPx = -300f, deltaYPx = 0f)
        prefetchGate.complete(Unit)
        runCurrent()

        assertTrue(
            "Prefetch tile that entered viewport before completing must trigger redraw",
            visualChanges > afterVisibleCommits,
        )
        scheduler.close()
    }

    @Test
    fun waitingPrefetchTiles_arePromotedOnceWhenTheyComeOnScreen() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(30_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val gate = CompletableDeferred<Unit>()
        val prefetched = mutableSetOf<TileKey>()
        val executor = FakeTileRenderExecutor { key, isPrefetch, _ ->
            if (isPrefetch) prefetched += key
            gate.await()
            TileRenderOutcome.COMMITTED
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
        )
        fun dispatchFrame() {
            scheduler.onViewportTransformed()
            frames.runFrameIfScheduled()
            runCurrent()
        }
        fun visibleKeys() = controller.computeTileGrid(session.primaryViewId, includePrefetchRing = false).map { it.key }.toSet()

        scheduler.markDocumentConfigured(session)
        dispatchFrame()
        val visibleAtFirst = visibleKeys()
        assertTrue(prefetched.isNotEmpty())
        assertTrue("Nothing moved yet", executor.promotedKeys.isEmpty())

        controller.panBy(deltaXPx = 0f, deltaYPx = -256f)
        val cameOnScreen = visibleKeys().intersect(prefetched)
        assertTrue(cameOnScreen.isNotEmpty())
        val requestedBefore = executor.requestedKeys.toList()
        dispatchFrame()
        dispatchFrame()

        assertEquals("Once each, and only what was prefetched", cameOnScreen, executor.promotedKeys.toSet())
        assertEquals(cameOnScreen.size, executor.promotedKeys.size)
        assertTrue(executor.promotedKeys.none { it in visibleAtFirst })
        assertTrue("Not requested twice", executor.requestedKeys.drop(requestedBefore.size).none { it in requestedBefore })

        gate.complete(Unit)
        runCurrent()
        scheduler.close()
    }

    @Test
    fun hiddenWindow_requestsNothingAndDropsItsTilesOnlyWhenItStaysHidden() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
            hiddenReleaseDelayMs = 1_000L,
        )
        fun runFrame() {
            frames.runFrameIfScheduled()
            runCurrent()
        }
        scheduler.markDocumentConfigured(session)
        runFrame()
        assertEquals(1, executor.requestedKeys.size)

        // Back in time: the tiles are still there and nothing is painted again.
        scheduler.onWindowHidden()
        advanceTimeBy(900L)
        scheduler.onWindowVisible()
        advanceTimeBy(5_000L)
        runFrame()
        assertEquals(1, executor.cache.size)
        assertEquals(1, executor.requestedKeys.size)

        // A change while hidden waits until somebody can see it.
        scheduler.onWindowHidden()
        scheduler.invalidateTiles(partIndex = 0, dirtyRect = null, sequence = ++executor.engineSequence)
        runFrame()
        assertEquals(1, executor.requestedKeys.size)
        scheduler.onWindowVisible()
        runFrame()
        assertEquals(2, executor.requestedKeys.size)
        assertEquals(1, executor.cache.size)

        // Hidden for long, reported twice: dropped on time, and painted again on return.
        scheduler.onWindowHidden()
        advanceTimeBy(600L)
        scheduler.onWindowHidden()
        advanceTimeBy(401L)
        assertTrue(executor.cache.isEmpty())
        runFrame()
        assertEquals(2, executor.requestedKeys.size)
        scheduler.onWindowVisible()
        runFrame()
        assertEquals(3, executor.requestedKeys.size)
        assertEquals(1, executor.cache.size)
        scheduler.close()
    }

    @Test
    fun tilePaintedAfterAHiddenWindowDroppedItsTiles_doesNotFillTheCacheAgain() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(3_000L), Twip(3_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256).apply {
            updateViewportSize(256, 256, fitWidthIfUnset = false)
            configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true)
        }
        val frames = ManualFrameScheduler()
        val executor = FakeTileRenderExecutor { _, _, canCommit ->
            if (canCommit()) TileRenderOutcome.COMMITTED else TileRenderOutcome.STALE
        }
        val queueGate = CompletableDeferred<Unit>().also { executor.queueGate = it }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
            hiddenReleaseDelayMs = 1_000L,
        )
        scheduler.markDocumentConfigured(session)
        frames.runFrameIfScheduled()
        runCurrent()

        // The engine is busy with another document until after the release.
        scheduler.onWindowHidden()
        advanceTimeBy(1_001L)
        queueGate.complete(Unit)
        runCurrent()
        frames.runFrameIfScheduled()
        runCurrent()
        assertTrue(executor.cache.isEmpty())
        assertEquals(1, executor.requestedKeys.size)

        scheduler.onWindowVisible()
        frames.runFrameIfScheduled()
        runCurrent()
        assertEquals(1, executor.cache.size)

        // Closing while hidden leaves no timer behind.
        scheduler.onWindowHidden()
        scheduler.close()
        advanceTimeBy(5_000L)
        assertEquals(1, executor.cache.size)
    }

    @Test
    fun pinchZoom_holdsTileRequestsUntilThePinchPausesOrEnds() = runTest {
        val session = sampleSession()
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        val frames = ManualFrameScheduler()
        val cancelledAtZoom = mutableListOf<Int>()
        val executor = FakeTileRenderExecutor { _, _, _ -> TileRenderOutcome.COMMITTED }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, zoom, _ -> cancelledAtZoom += zoom },
            scope = this,
            onTilesVisualChanged = {},
            frameScheduler = frames,
            zoomSettleDelayMs = 150L,
        )
        controller.setRevisionListener { scheduler.onViewportTransformed() }
        controller.updateViewportSize(widthPx = 1080, heightPx = 720, fitWidthIfUnset = true)
        controller.configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = true, resetScroll = true)
        scheduler.markDocumentConfigured(session)
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        val framesBefore = frames.scheduledCount
        val cancelsBefore = cancelledAtZoom.size
        val requestsBefore = executor.requestedKeys.size

        // Pinching: every frame changes the zoom, but nothing is cancelled or requested.
        scheduler.beginZoomGesture()
        assertTrue(scheduler.isZoomGestureActive)
        repeat(6) {
            controller.zoomAt(1.08f, 540f, 360f)
            advanceTimeBy(16L)
            scheduler.scheduleDispatch() // a draw-phase gap mid-pinch is deferred too
        }
        runCurrent()
        assertEquals(framesBefore, frames.scheduledCount)
        assertEquals(cancelsBefore, cancelledAtZoom.size)
        assertEquals(requestsBefore, executor.requestedKeys.size)

        // Fingers held still: one settle pass for the zoom they rest at.
        advanceTimeBy(151L)
        runCurrent()
        val settledZoom = controller.currentSnapshot().zoomMilli
        assertEquals(listOf(settledZoom), cancelledAtZoom.drop(cancelsBefore))
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        val settledRequests = executor.requestedKeys.drop(requestsBefore)
        assertTrue(settledRequests.isNotEmpty())
        assertTrue(settledRequests.all { it.zoomMilli == settledZoom })

        // Pinching further, then lifting: the final zoom is requested immediately, without waiting.
        controller.zoomAt(1.1f, 540f, 360f)
        runCurrent()
        val finalZoom = controller.currentSnapshot().zoomMilli
        assertFalse(frames.runFrameIfScheduled())
        scheduler.endZoomGesture()
        assertFalse(scheduler.isZoomGestureActive)
        assertEquals(finalZoom, cancelledAtZoom.last())
        assertTrue(frames.runFrameIfScheduled())
        runCurrent()
        assertTrue(executor.requestedKeys.last().zoomMilli == finalZoom)

        // Ending a pinch that changed nothing since the last pass does not dispatch again.
        scheduler.beginZoomGesture()
        scheduler.endZoomGesture()
        assertFalse(frames.runFrameIfScheduled())
        scheduler.close()
    }

    @Test
    fun clientZoomAndVisibleArea_syncOnConfigureDebouncedOnPanAndHeldDuringPinch() = runTest {
        val session = sampleSession(TwipRect(Twip.ZERO, Twip.ZERO, Twip(24_000L), Twip(24_000L)))
        val controller = ViewportController(dpi = 96f, tileSizePx = 256)
        val frames = ManualFrameScheduler()
        val zoomReports = mutableListOf<Pair<Int, Int>>()
        val visibleReports = mutableListOf<TwipRect>()
        val executor = FakeTileRenderExecutor { _, _, _ -> TileRenderOutcome.COMMITTED }
        val scheduler = TileRenderScheduler(
            session = session,
            viewportController = controller,
            executor = executor,
            cancelPendingTiles = { _, _, _ -> },
            scope = this,
            onTilesVisualChanged = {},
            onClientZoomChanged = { _, tilePx, tileTwips -> zoomReports += tilePx to tileTwips },
            onClientVisibleAreaChanged = { _, rect -> visibleReports += rect },
            frameScheduler = frames,
            zoomSettleDelayMs = 150L,
            visibleAreaSyncDelayMs = 100L,
        )
        controller.setRevisionListener { scheduler.onViewportTransformed() }
        controller.updateViewportSize(widthPx = 512, heightPx = 512, fitWidthIfUnset = false)
        controller.configureDocument(session.documentSizeTwips, partIndex = 0, fitToWidth = false, resetScroll = true, initialZoomMilli = 1000)

        // Initial configure reports both zoom (256px = 3840 twips at 96 DPI 100%) and visible area immediately.
        scheduler.markDocumentConfigured(session)
        assertEquals(listOf(256 to 3840), zoomReports)
        assertEquals(1, visibleReports.size)

        // Rapid pan frames coalesce into one visible-area report after debounce, and never resend identical zoom.
        repeat(4) {
            controller.panBy(deltaXPx = -64f, deltaYPx = -32f)
            advanceTimeBy(20L)
        }
        runCurrent()
        assertEquals(1, zoomReports.size)
        assertEquals(1, visibleReports.size)

        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1, zoomReports.size)
        assertEquals(2, visibleReports.size)
        assertTrue(visibleReports.last().x.value > 0L)

        // Pinch gesture defers client zoom until the gesture ends, then sends once with the settled tile twips.
        scheduler.beginZoomGesture()
        controller.zoomAt(2.0f, 256f, 256f)
        runCurrent()
        assertEquals(1, zoomReports.size)
        scheduler.endZoomGesture()
        assertEquals(2, zoomReports.size)
        assertEquals(256 to 1920, zoomReports.last())
        scheduler.close()
    }
}
