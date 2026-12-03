package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionOverlayHitTestTest {

    private fun createController(): ViewportController {
        return ViewportController(dpi = 144f).apply {
            configureDocument(TwipRect.A4_PAGE, partIndex = 0)
            updateViewportSize(widthPx = 1000, heightPx = 1400, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
    }

    @Test
    fun resolveSelectionHandles_fallsBackToSelectionRectEdgesWhenExplicitHandlesMissing() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            textSelectionRects = listOf(
                TwipRect(Twip(1440), Twip(1440), Twip(2880), Twip(288)),
                TwipRect(Twip(1440), Twip(1728), Twip(1440), Twip(288)),
            ),
        )

        val resolved = resolveSelectionHandles(overlay, controller)
        assertNotNull(resolved.startAnchor)
        assertNotNull(resolved.endAnchor)

        // Leading edge of first rect (x=1440) vs trailing edge of last rect (x=1440+1440=2880)
        val (expectedStartX, _) = controller.documentTwipPointToScreenPx(Twip(1440), Twip(1440))
        val (expectedEndX, _) = controller.documentTwipPointToScreenPx(Twip(2880), Twip(1728))
        assertEquals(expectedStartX, resolved.startAnchor!!.left, 0.5f)
        assertEquals(expectedEndX, resolved.endAnchor!!.right, 0.5f)
    }

    @Test
    fun hitTestWaterdropHandle_identifiesStartEndMissAndClosestDisambiguation() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            textSelectionRects = listOf(TwipRect(Twip(1440), Twip(1440), Twip(2880), Twip(288))),
            handleStart = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(288)),
            handleEnd = TwipRect(Twip(4320), Twip(1440), Twip.ZERO, Twip(288)),
        )

        val radius = 20f
        val padding = 24f
        val resolved = resolveSelectionHandles(overlay, controller)
        val startGeom = computeWaterdropGeometry(resolved.startAnchor!!, SelectionHandleKind.START, radius)
        val endGeom = computeWaterdropGeometry(resolved.endAnchor!!, SelectionHandleKind.END, radius)

        assertEquals(
            SelectionHandleKind.START,
            hitTestWaterdropHandle(startGeom.centerXPx, startGeom.centerYPx, overlay, controller, radius, padding),
        )
        assertEquals(
            SelectionHandleKind.END,
            hitTestWaterdropHandle(endGeom.centerXPx, endGeom.centerYPx, overlay, controller, radius, padding),
        )
        assertNull(
            hitTestWaterdropHandle(0f, 0f, overlay, controller, radius, padding),
        )

        // When handles are very close together, closer handle wins
        val narrowOverlay = SelectionOverlayState(
            textSelectionRects = listOf(TwipRect(Twip(1440), Twip(1440), Twip(60), Twip(288))),
            handleStart = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(288)),
            handleEnd = TwipRect(Twip(1500), Twip(1440), Twip.ZERO, Twip(288)),
        )
        val narrowResolved = resolveSelectionHandles(narrowOverlay, controller)
        val narrowEndGeom = computeWaterdropGeometry(narrowResolved.endAnchor!!, SelectionHandleKind.END, radius)
        assertEquals(
            SelectionHandleKind.END,
            hitTestWaterdropHandle(narrowEndGeom.centerXPx + 2f, narrowEndGeom.centerYPx, narrowOverlay, controller, radius, padding),
        )
    }

    @Test
    fun computeCommentPinPlacement_docksAtRightMarginAndHidesOffscreenAnchors() {
        val controller = createController()
        val visibleComment = DocumentComment(
            id = "c1",
            author = "Alice",
            dateTime = "2026-12-03",
            text = "Visible comment",
            anchorRect = TwipRect(Twip(1440), Twip(2000), Twip.ZERO, Twip(280)),
        )
        val placement = computeCommentPinPlacement(
            comment = visibleComment,
            viewportController = controller,
            pinSizePx = 64f,
            edgeMarginPx = 16f,
        )
        assertNotNull(placement)
        // Viewport width = 1000 -> docked X = 1000 - 64 - 16 = 920
        assertEquals(920f, placement!!.xPx, 0.5f)
        assertTrue(placement.yPx > 0f)

        val noAnchorComment = visibleComment.copy(anchorRect = null)
        assertNull(computeCommentPinPlacement(noAnchorComment, controller, 64f, 16f))
    }
}
