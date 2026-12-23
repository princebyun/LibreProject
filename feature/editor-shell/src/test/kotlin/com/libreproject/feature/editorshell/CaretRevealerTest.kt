package com.libreproject.feature.editorshell

import com.libreproject.core.canvas.ViewportController
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CaretRevealerTest {

    /** 15 twips are one pixel; the document is 800 x 4,000 px and the canvas 800 x 1,000 px. */
    private val viewport = ViewportController(dpi = 96f, tileSizePx = 256).apply {
        configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 0)
        updateViewportSize(widthPx = 800, heightPx = 1_000, fitWidthIfUnset = false)
    }
    private val caret = MutableStateFlow<TwipRect?>(caretAt(100))

    private fun caretAt(topPx: Long) = TwipRect(Twip(1_500), Twip(topPx * 15), Twip(15), Twip(300))
    private fun scrollY() = viewport.currentSnapshot().scrollYPx
    private val match = MutableStateFlow<TwipRect?>(caretAt(100))
    private fun TestScope.revealer() = CaretRevealer(backgroundScope, viewport, caret, match)

    @Test
    fun followsTheCursorThroughEveryStepOfTheMove() = runTest {
        revealer().reveal()
        advanceTimeBy(100)
        caret.value = caretAt(2_000)
        advanceTimeBy(50)
        assertEquals(0f, scrollY(), 0.5f)
        // The first command leads elsewhere, the engine takes its time for the next one.
        caret.value = caretAt(1_500)
        advanceTimeBy(CaretRevealer.MOVED_REST_MS + 1)
        assertEquals(1_500f - 24f, scrollY(), 0.5f)
        advanceTimeBy(1_000)
        caret.value = caretAt(2_500)
        advanceTimeBy(CaretRevealer.MOVED_REST_MS + 1)
        assertEquals(2_500f - 24f, scrollY(), 0.5f)
    }

    @Test
    fun scrollsBackToACursorThatIsAlreadyThere() = runTest {
        viewport.panBy(0f, -2_000f)
        caret.value = caretAt(800)
        revealer().reveal()
        advanceTimeBy(CaretRevealer.UNMOVED_REST_MS + 1)
        assertEquals(800f - 24f, scrollY(), 0.5f)
    }

    @Test
    fun leavesTheViewToTheUserOnceTheyMoveIt() = runTest {
        revealer().reveal()
        runCurrent()
        viewport.panBy(0f, -300f)
        caret.value = caretAt(2_000)
        advanceTimeBy(CaretRevealer.WATCH_MS)
        assertEquals(300f, scrollY(), 0.5f)
    }

    @Test
    fun aSearchMatchOnlyScrollsWhenItIsOffScreen() = runTest {
        revealer().revealSearchMatch()
        runCurrent()
        match.value = caretAt(600)
        advanceTimeBy(CaretRevealer.MOVED_REST_MS + 1)
        assertEquals("already on screen", 0f, scrollY(), 0.5f)
        match.value = caretAt(2_000)
        advanceTimeBy(CaretRevealer.MOVED_REST_MS + 1)
        assertEquals("as little as possible", 2_000f + 20f + 24f - 1_000f, scrollY(), 0.5f)
    }

    @Test
    fun followsASearchMatchOnToAnotherSheet() = runTest {
        viewport.panBy(0f, -300f)
        revealer().revealSearchMatch()
        runCurrent()
        viewport.configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(12_000), Twip(60_000)), partIndex = 1)
        viewport.panBy(0f, 300f)
        match.value = caretAt(2_000)
        advanceTimeBy(CaretRevealer.MOVED_REST_MS + 1)
        assertEquals(2_000f + 20f + 24f - 1_000f, scrollY(), 0.5f)
    }

    @Test
    fun stopsWhenCancelledAndAfterAWhile() = runTest {
        val revealer = revealer()
        revealer.reveal()
        runCurrent()
        revealer.cancel()
        caret.value = caretAt(2_000)
        advanceTimeBy(CaretRevealer.WATCH_MS)
        assertEquals(0f, scrollY(), 0.5f)

        caret.value = caretAt(0)
        revealer.reveal()
        advanceTimeBy(CaretRevealer.WATCH_MS + 1)
        caret.value = caretAt(3_000)
        advanceTimeBy(CaretRevealer.WATCH_MS)
        assertEquals(0f, scrollY(), 0.5f)
    }
}
