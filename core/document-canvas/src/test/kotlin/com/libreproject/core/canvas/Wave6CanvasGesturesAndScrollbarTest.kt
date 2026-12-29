package com.libreproject.core.canvas

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.lok.testing.FakeLokEngineGateway
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.GraphicSelectionState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class Wave6CanvasGesturesAndScrollbarTest {

    @Test
    fun longPressWaitAndDragCancelImmediatelyWhenSecondFingerLands() {
        val down = Offset(100f, 100f)
        // Single finger holding still stays eligible
        assertTrue(
            canContinueLongPressWait(
                downPosition = down,
                currentPosition = Offset(104f, 102f),
                touchSlopPx = 12f,
                pointerPressed = true,
                activePointerCount = 1,
                eventConsumed = false,
            ),
        )
        // Second finger down immediately cancels pending long-press (#27)
        assertFalse(
            canContinueLongPressWait(
                downPosition = down,
                currentPosition = Offset(102f, 101f),
                touchSlopPx = 12f,
                pointerPressed = true,
                activePointerCount = 2,
                eventConsumed = false,
            ),
        )
        // Active long-press drag cancels cleanly when a second finger touches down for pinch (#27)
        assertEquals(
            LongPressDragStepDecision.CANCEL_ABORTED,
            evaluateActiveLongPressDragStep(
                pointerPresent = true,
                pointerPressed = true,
                activePointerCount = 2,
                eventConsumed = false,
            ),
        )
        assertEquals(
            LongPressDragStepDecision.END_LIFTED,
            evaluateActiveLongPressDragStep(
                pointerPresent = true,
                pointerPressed = false,
                activePointerCount = 0,
                eventConsumed = false,
            ),
        )
    }

    @Test
    fun isPointInsideActiveSelectionMatchesTextCellsAndGraphics() {
        val overlay = SelectionOverlayState(
            textSelectionRects = listOf(TwipRect(Twip(100), Twip(100), Twip(500), Twip(200))),
            cellSelectionArea = TwipRect(Twip(1000), Twip(1000), Twip(400), Twip(400)),
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(2000), Twip(2000), Twip(600), Twip(600)),
            ),
        )
        assertTrue(isPointInsideActiveSelection(overlay, Twip(250), Twip(150)))
        assertTrue(isPointInsideActiveSelection(overlay, Twip(1200), Twip(1200)))
        assertTrue(isPointInsideActiveSelection(overlay, Twip(2300), Twip(2300)))
        assertFalse(isPointInsideActiveSelection(overlay, Twip(10), Twip(10)))
    }

    @Test
    fun computeVisibleCalcHeadersExceedsLegacy160HeaderCapWhenZoomedOut() {
        val controller = ViewportController(dpi = 96f).apply {
            configureDocument(
                documentSizeTwips = TwipRect(Twip.ZERO, Twip.ZERO, Twip(100_000L), Twip(1_000_000L)),
                partIndex = 0,
                initialZoomMilli = 250,
            )
            updateViewportSize(widthPx = 1200, heightPx = 1600, fitWidthIfUnset = false)
        }
        val layoutIndex = CalcAxisLayoutIndex(
            axis = CalcHeaderAxis.ROW,
            spans = listOf(CalcSizeSpan(lastIndex = 10_000, sizeTwips = 256L)),
            pixelsPerTwip = 1.0 / 60.0,
        )
        val headers = computeVisibleCalcHeaders(
            axis = CalcHeaderAxis.ROW,
            layoutIndex = layoutIndex,
            viewportController = controller,
        )
        assertTrue("Expected > 160 visible rows at 25% zoom, got ${headers.size}", headers.size > 160)
    }

    @Test
    fun fastScrollbarMathComputesMetricsThumbPositionAndPageLookup() {
        val controller = ViewportController(dpi = 96f).apply {
            configureDocument(
                documentSizeTwips = TwipRect(Twip.ZERO, Twip.ZERO, Twip(11_906L), Twip(84_190L)), // 5 A4 pages
                partIndex = 0,
                initialZoomMilli = 1000,
            )
            updateViewportSize(widthPx = 800, heightPx = 1000, fitWidthIfUnset = false)
        }
        val topMetrics = FastScrollbarMath.compute(controller.currentSnapshot(), trackHeightPx = 900f, minThumbHeightPx = 44f)
        assertTrue(topMetrics.visible)
        assertEquals(0f, topMetrics.scrollFraction, 0.01f)

        controller.scrollToVerticalFraction(0.5f)
        val midMetrics = FastScrollbarMath.compute(controller.currentSnapshot(), trackHeightPx = 900f, minThumbHeightPx = 44f)
        assertEquals(0.5f, midMetrics.scrollFraction, 0.02f)

        val pages = List(5) { idx ->
            TwipRect(Twip.ZERO, Twip(idx * 16_838L), Twip(11_906L), Twip(16_838L))
        }
        val page = FastScrollbarMath.currentPageNumber(controller.visibleDocumentTwipRect(), pages)
        assertNotNull(page)
        assertTrue("Expected page near middle (2..4), got $page", page!! in 2..4)

        // Short document hides scrollbar
        val shortController = ViewportController(dpi = 96f).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(5_000L), Twip(5_000L)), partIndex = 0, initialZoomMilli = 1000)
            updateViewportSize(widthPx = 800, heightPx = 1000, fitWidthIfUnset = false)
        }
        assertFalse(FastScrollbarMath.compute(shortController.currentSnapshot(), 900f, 44f).visible)
        assertNull(FastScrollbarMath.currentPageNumber(shortController.visibleDocumentTwipRect(), emptyList()))
    }

    @Test
    fun lokInputControllerCoalescesExcessQueuedRepeatsAndNotifiesInputActivity() = runTest {
        val gateway = FakeLokEngineGateway()
        gateway.openSession(SessionId("s1"), "s1.odt", "s1.odt", "", "file:///s1.odt", null, false).getOrThrow()
        val activityCount = AtomicInteger(0)
        val controller = LokInputController(
            sessionIdProvider = { SessionId("s1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = gateway,
            scope = this,
            onInputActivity = { activityCount.incrementAndGet() },
        )

        // Burst 10 repeat right-arrow events before consumer drains -> capped to MAX_QUEUED_REPEAT_KEYS (#51, G19)
        repeat(10) {
            controller.onKeyEvent(
                androidKeyCode = KeyEvent.KEYCODE_DPAD_RIGHT,
                action = KeyEvent.ACTION_DOWN,
                unicodeChar = 0,
                isCtrlPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
                isRepeat = true,
            )
        }
        advanceUntilIdle()
        val pressEvents = gateway.keyEvents.count { it.type == LokEngineGateway.KeyAction.PRESS }
        assertEquals(LokInputController.MAX_QUEUED_REPEAT_KEYS, pressEvents)
        assertTrue(activityCount.get() >= LokInputController.MAX_QUEUED_REPEAT_KEYS)
        controller.close()
    }
}
