package com.libreproject.core.canvas

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.libreproject.core.designsystem.LibreTheme
import com.libreproject.core.lok.testing.FakeLokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * End-to-end Compose touch-sequence replay and visual regression tests on [DocumentTiledSurface] (G20).
 * Replays real single-tap, single-finger pan, and two-finger pinch-zoom touch streams through
 * [DocumentPointerGestures] and captures canvas + selection overlay screenshots in light and dark mode.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class CanvasGestureReplayTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val roborazziOptions = RoborazziOptions(
        compareOptions = RoborazziOptions.CompareOptions(changeThreshold = 0.02f),
    )

    private fun sampleSession(family: DocumentFamily = DocumentFamily.WRITER) = DocumentSession(
        sessionId = SessionId("canvas-replay-1"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///docs/sample.odt"),
        workingFilePath = "/tmp/sample.odt",
        displayName = "sample.odt",
        mimeType = "application/vnd.oasis.opendocument.text",
        family = family,
        pageOrPartCount = 5,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Page 1", "p0")),
        documentSizeTwips = TwipRect(Twip.ZERO, Twip.ZERO, Twip(11_906L), Twip(84_190L)),
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
        runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT,
    )

    @Test
    fun singleTapReplay_convertsScreenCoordinatesToDocumentTwips() {
        val gateway = FakeLokEngineGateway()
        val viewport = ViewportController(dpi = 160f)
        val taps = mutableListOf<Pair<Twip, Twip>>()

        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                DocumentTiledSurface(
                    session = sampleSession(),
                    lokEngineGateway = gateway,
                    viewportController = viewport,
                    onZoomChanged = {},
                    onDocumentTap = { x, y -> taps += x to y },
                    openZoomMilli = 1000,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("document_canvas"),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("document_canvas").performTouchInput {
            click(Offset(220f, 260f))
        }
        // Single tap waits for the double-tap window before dispatching.
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.waitForIdle()

        assertEquals("Expected one single tap dispatched", 1, taps.size)
        assertTrue("Expected positive document X twip", taps.single().first.value > 0L)
        assertTrue("Expected positive document Y twip", taps.single().second.value > 0L)
    }

    @Test
    fun twoFingerPinchReplay_zoomsViewportAndNeverTriggersLongPress() {
        val gateway = FakeLokEngineGateway()
        val viewport = ViewportController(dpi = 160f)
        val longPressPhases = mutableListOf<LongPressDragPhase>()

        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                DocumentTiledSurface(
                    session = sampleSession(),
                    lokEngineGateway = gateway,
                    viewportController = viewport,
                    onZoomChanged = {},
                    onDocumentTap = { _, _ -> },
                    onDocumentLongPressDrag = { phase, _, _ -> longPressPhases += phase },
                    openZoomMilli = 1000,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("document_canvas"),
                )
            }
        }
        composeRule.waitForIdle()
        val initialZoom = viewport.currentSnapshot().zoomMilli

        // Replay two-finger pinch-out starting with a brief first-finger dwell (#27, G20).
        composeRule.onNodeWithTag("document_canvas").performTouchInput {
            down(pointerId = 0, position = Offset(240f, 360f))
            advanceEventTime(120L)
            down(pointerId = 1, position = Offset(360f, 360f))
            advanceEventTime(32L)
            for (step in 1..6) {
                val delta = step * 28f
                moveTo(pointerId = 0, position = Offset(240f - delta, 360f))
                moveTo(pointerId = 1, position = Offset(360f + delta, 360f))
                advanceEventTime(32L)
            }
            up(pointerId = 0)
            up(pointerId = 1)
        }
        composeRule.mainClock.advanceTimeBy(500L)
        composeRule.waitForIdle()

        assertTrue(
            "Expected pinch-out to zoom in beyond $initialZoom, got ${viewport.currentSnapshot().zoomMilli}",
            viewport.currentSnapshot().zoomMilli > initialZoom,
        )
        assertTrue(
            "Two-finger pinch must never trigger long-press selection (#27), got $longPressPhases",
            longPressPhases.isEmpty(),
        )
    }

    @Test
    fun singleFingerPanReplay_scrollsViewportWithoutTriggeringTap() {
        val gateway = FakeLokEngineGateway()
        val viewport = ViewportController(dpi = 160f)
        val taps = mutableListOf<Pair<Twip, Twip>>()

        composeRule.setContent {
            LibreTheme(darkTheme = false) {
                DocumentTiledSurface(
                    session = sampleSession(),
                    lokEngineGateway = gateway,
                    viewportController = viewport,
                    onZoomChanged = {},
                    onDocumentTap = { x, y -> taps += x to y },
                    openZoomMilli = 1000,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("document_canvas"),
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0f, viewport.currentSnapshot().scrollYPx, 0.5f)

        composeRule.onNodeWithTag("document_canvas").performTouchInput {
            swipeUp(startY = 720f, endY = 180f, durationMillis = 200L)
        }
        composeRule.mainClock.advanceTimeBy(450L)
        composeRule.waitForIdle()

        assertTrue(
            "Expected single-finger swipe up to scroll down, got scrollY=${viewport.currentSnapshot().scrollYPx}",
            viewport.currentSnapshot().scrollYPx > 50f,
        )
        assertTrue("Swipe must not fire a tap", taps.isEmpty())
    }

    @Test
    fun canvasWithSelectionOverlay_lightScreenshot() {
        renderSelectionScreenshot(darkTheme = false, fileName = "canvas_selection_light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-xxhdpi")
    fun canvasWithSelectionOverlay_darkScreenshot() {
        renderSelectionScreenshot(darkTheme = true, fileName = "canvas_selection_dark.png")
    }

    private fun renderSelectionScreenshot(darkTheme: Boolean, fileName: String) {
        val gateway = FakeLokEngineGateway()
        val viewport = ViewportController(dpi = 160f)
        val overlay = SelectionOverlayState(
            caretRect = TwipRect(Twip(1_440L), Twip(1_440L), Twip(30L), Twip(360L)),
            isCaretVisible = true,
            textSelectionRects = listOf(
                TwipRect(Twip(1_440L), Twip(2_200L), Twip(5_400L), Twip(360L)),
                TwipRect(Twip(1_440L), Twip(2_620L), Twip(3_600L), Twip(360L)),
            ),
            handleStart = TwipRect(Twip(1_440L), Twip(2_200L), Twip(30L), Twip(360L)),
            handleEnd = TwipRect(Twip(5_040L), Twip(2_620L), Twip(30L), Twip(360L)),
        )

        composeRule.setContent {
            LibreTheme(darkTheme = darkTheme) {
                DocumentTiledSurface(
                    session = sampleSession(),
                    lokEngineGateway = gateway,
                    viewportController = viewport,
                    selectionOverlay = overlay,
                    onZoomChanged = {},
                    onDocumentTap = { _, _ -> },
                    openZoomMilli = 1000,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onRoot().captureRoboImage(
            filePath = "src/test/snapshots/$fileName",
            roborazziOptions = roborazziOptions,
        )
    }
}
