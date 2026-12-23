package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerType
import com.libreproject.core.model.DocumentFamily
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** At 96 dpi and 100 % one pixel is 15 twips. */
class MouseSelectionTest {

    @Test
    fun primaryPress_isAMouseOrTrackpadButtonButNeverAFingerOrAStylus() {
        assertTrue(MouseSelection.isPrimaryPress(PointerType.Mouse, isPrimaryPressed = true, isSecondaryPressed = false))
        assertTrue(
            "a trackpad click is reported as touch",
            MouseSelection.isPrimaryPress(PointerType.Touch, isPrimaryPressed = true, isSecondaryPressed = false),
        )
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Touch, isPrimaryPressed = false, isSecondaryPressed = false))
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Mouse, isPrimaryPressed = false, isSecondaryPressed = true))
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Mouse, isPrimaryPressed = true, isSecondaryPressed = true))
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Mouse, isPrimaryPressed = false, isSecondaryPressed = false))
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Stylus, isPrimaryPressed = true, isSecondaryPressed = false))
        assertFalse(MouseSelection.isPrimaryPress(PointerType.Eraser, isPrimaryPressed = true, isSecondaryPressed = false))
    }

    @Test
    fun support_needsTheFullEngineAndSomethingToSelect() {
        assertEquals(
            listOf(DocumentFamily.WRITER, DocumentFamily.CALC, DocumentFamily.IMPRESS, DocumentFamily.DRAW),
            DocumentFamily.entries.filter { MouseSelection.isSupported(session(it)) },
        )
        assertEquals(
            listOf(DocumentFamily.WRITER, DocumentFamily.CALC),
            DocumentFamily.entries.filter { MouseSelection.isSupported(session(it, isReadOnly = true)) },
        )
        assertTrue(
            DocumentFamily.entries.none {
                MouseSelection.isSupported(session(it, mode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE))
            },
        )
    }

    @Test
    fun clickCount_neverOpensAReadOnlyCellAndASheetDragIsPlain() {
        assertEquals(2, MouseSelection.clickCount(2, session(DocumentFamily.CALC)))
        assertEquals(1, MouseSelection.clickCount(2, session(DocumentFamily.CALC, isReadOnly = true)))
        assertEquals(3, MouseSelection.clickCount(3, session(DocumentFamily.WRITER, isReadOnly = true)))

        assertEquals(1, MouseSelection.dragClickCount(2, session(DocumentFamily.CALC)))
        assertEquals("a double click may open a field", 1, MouseSelection.dragClickCount(2, session(DocumentFamily.WRITER)))
        assertEquals(3, MouseSelection.dragClickCount(3, session(DocumentFamily.WRITER)))
    }

    @Test
    fun startsInsideSelection_countsTextAndCellsButNotAShape() {
        val text = SelectionOverlayState(textSelectionRects = listOf(rect(0, 0, 10, 10), rect(100, 0, 10, 10)))
        assertTrue(MouseSelection.startsInsideSelection(text, px(105), px(5)))
        assertFalse(MouseSelection.startsInsideSelection(text, px(50), px(5)))

        val cells = SelectionOverlayState(cellSelectionArea = rect(0, 0, 200, 40))
        assertTrue(MouseSelection.startsInsideSelection(cells, px(150), px(30)))
        assertFalse(MouseSelection.startsInsideSelection(cells, px(150), px(50)))
        assertFalse(MouseSelection.startsInsideSelection(SelectionOverlayState(), px(0), px(0)))
    }

    @Test
    fun clickCounter_countsToFourAndStartsOverAfterAPauseAMoveOrAReset() {
        val counter = MouseClickCounter()
        fun press(timeMs: Long, x: Float = 0f) = counter.press(timeMs, Offset(x, 0f), timeoutMs = 300L, slopPx = 8f)

        assertEquals(listOf(1, 2, 3, 4, 1), listOf(100L, 200L, 300L, 400L, 500L).map { press(it) })
        assertEquals(2, press(800L))
        assertEquals("too late", 1, press(1_101L))
        assertEquals("elsewhere", 1, press(1_200L, x = 9f))
        counter.reset()
        assertEquals(1, press(1_250L, x = 9f))
    }

    @Test
    fun contentBounds_leaveOutTheHeadersAndWhatIsFrozenWhileTheRestIsScrolled() {
        val controller = controller()
        controller.setContentInsets(40f, 20f)
        controller.setFrozenArea(px(200), px(100))
        val press = Offset(500f, 400f)

        assertEquals(Rect(40f, 20f, 799f, 599f), MouseSelection.contentBounds(controller.currentSnapshot(), press))

        controller.panBy(-50f, -50f)
        assertEquals(Rect(240f, 120f, 799f, 599f), MouseSelection.contentBounds(controller.currentSnapshot(), press))
        assertEquals(
            "a drag that began on the frozen cells stays free",
            Rect(40f, 20f, 799f, 599f),
            MouseSelection.contentBounds(controller.currentSnapshot(), Offset(100f, 60f)),
        )
    }

    @Test
    fun scrollVelocity_growsTowardsAndBeyondTheEdgeUpToALimit() {
        val controller = controller()
        fun velocity(x: Float, y: Float) = controller.scrollVelocity(press = Offset(400f, 300f), point = Offset(x, y))

        assertEquals(Offset.Zero, velocity(400f, 300f))
        assertEquals(Offset.Zero, velocity(10f, 589f))
        assertEquals(0f, velocity(400f, 594f).x, 0f)
        assertEquals(-50f, velocity(400f, 594f).y, 0.01f)
        assertEquals(100f, velocity(0f, 300f).x, 0.01f)
        assertEquals(-400f, velocity(5_000f, 300f).x, 0.01f)
        assertEquals(400f, velocity(400f, -5_000f).y, 0.01f)
    }

    @Test
    fun dragAlongTheFirstOrLastVisibleRow_scrollsOnlyWhenItMovesTowardsTheEdge() {
        val controller = controller()
        controller.panBy(-500f, -500f)

        val top = Offset(100f, 5f)
        assertEquals(Offset.Zero, controller.scrollVelocity(top, Offset(400f, 5f)))
        assertEquals("within the slop", Offset.Zero, controller.scrollVelocity(top, Offset(400f, 2f)))
        assertTrue(controller.scrollVelocity(top, Offset(400f, 0f)).y > 0f)
        assertTrue(controller.scrollVelocity(top, Offset(400f, -30f)).y > 0f)

        val bottom = Offset(100f, 594f)
        assertEquals(Offset.Zero, controller.scrollVelocity(bottom, Offset(400f, 596f)))
        assertTrue(controller.scrollVelocity(bottom, Offset(400f, 630f)).y < 0f)
    }

    @Test
    fun dragFromFrozenCells_neverScrollsTheRestBackToItsStart() {
        val controller = controller()
        controller.setFrozenArea(px(200), px(100))
        controller.panBy(-500f, -500f)

        val frozen = Offset(100f, 50f)
        assertEquals(Offset.Zero, controller.scrollVelocity(frozen, Offset(0f, 0f)))
        assertTrue(controller.scrollVelocity(frozen, Offset(400f, 620f)).y < 0f)
        // Only the columns are frozen where this one began.
        assertTrue(controller.scrollVelocity(Offset(100f, 300f), Offset(100f, 90f)).y > 0f)
    }

    @Test
    fun pointerBelowTheCanvas_scrollsDownAndMovesTheEndOfTheSelection() {
        val controller = controller()
        val press = Offset(400f, 300f)
        val pointer = Offset(400f, 650f)
        fun endOfSelection(): Twip {
            val point = MouseSelection.clamp(pointer, MouseSelection.contentBounds(controller.currentSnapshot(), press))
            return controller.screenPointToDocumentTwips(point.x, point.y).second
        }
        assertEquals(px(599), endOfSelection())

        val velocity = controller.scrollVelocity(press, pointer)
        controller.panBy(velocity.x, velocity.y)

        assertEquals(400f, controller.currentSnapshot().scrollYPx, 0.01f)
        assertEquals(px(999), endOfSelection())
    }

    private fun ViewportController.scrollVelocity(press: Offset, point: Offset) =
        MouseSelection.scrollVelocity(currentSnapshot(), press, point, edgePx = 10f, slopPx = 3f, pxPerS = 100f)

    private fun controller() = ViewportController(dpi = 96f).apply {
        configureDocument(rect(0, 0, 8_000, 8_000), partIndex = 0, fitToWidth = false)
        updateViewportSize(widthPx = 800, heightPx = 600, fitWidthIfUnset = false)
        setZoomMilli(1000)
    }

    private fun px(value: Int) = Twip(value * 15L)
    private fun rect(x: Int, y: Int, width: Int, height: Int) = TwipRect(px(x), px(y), px(width), px(height))

    private fun session(
        family: DocumentFamily,
        isReadOnly: Boolean = false,
        mode: EngineRuntimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT,
    ) = DocumentSession(
        sessionId = SessionId("doc"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("content://test/doc"),
        workingFilePath = "/tmp/doc",
        displayName = "doc",
        mimeType = "",
        family = family,
        pageOrPartCount = 1,
        currentPartIndex = 0,
        parts = emptyList(),
        documentSizeTwips = rect(0, 0, 800, 600),
        isReadOnly = isReadOnly,
        isModified = false,
        signatureState = SignatureState.NONE,
        runtimeMode = mode,
    )
}
