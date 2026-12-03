package com.libreproject.core.canvas

import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.GraphicSelectionState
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

    @Test
    fun hitTestCalcHandle_prioritizesAutoFillAndSupportsMultiCellRange() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            cellCursor = CellCursorState(
                bounds = TwipRect(Twip(1280), Twip(256), Twip(1280), Twip(256)),
                column = 1,
                row = 1,
                addressLabel = "B2",
                formulaText = "10",
            ),
            cellSelectionArea = TwipRect(Twip(1280), Twip(256), Twip(3840), Twip(768)),
        )
        val handles = resolveCalcHandles(overlay, controller)
        assertNotNull(handles)

        assertEquals(
            SelectionHandleKind.CELL_AUTO_FILL,
            hitTestCalcHandle(handles!!.autoFillKnobCenter.x, handles.autoFillKnobCenter.y, overlay, controller, 24f),
        )
        assertEquals(
            SelectionHandleKind.CELL_RANGE_TOP_LEFT,
            hitTestCalcHandle(handles.topLeftKnobCenter.x, handles.topLeftKnobCenter.y, overlay, controller, 24f),
        )
        assertNull(hitTestCalcHandle(950f, 1350f, overlay, controller, 24f))
    }

    @Test
    fun calcHeadersOverlayGeometry_handlesLargeRowIndicesDividerHitAndClamping() {
        val largeSheetController = ViewportController(dpi = 144f).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(50_000L), Twip(20_000_000L)), partIndex = 0)
            updateViewportSize(widthPx = 1000, heightPx = 1000, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
        val calcState = CalcSpreadsheetState(
            columnWidthsTwips = mapOf(0 to 2000L),
            rowHeightsTwips = mapOf(0 to 500L),
        )

        // O(custom) offset math at row 50,000
        val row50kStart = computeCalcHeaderStartTwip(
            index = 50_000,
            defaultSizeTwips = CalcSpreadsheetState.DEFAULT_ROW_HEIGHT_TWIPS,
            customSizesTwips = calcState.rowHeightsTwips,
        )
        assertEquals(50_000L * 256L + (500L - 256L), row50kStart)

        val visibleCols = computeVisibleCalcHeaders(CalcHeaderAxis.COLUMN, calcState, largeSheetController)
        assertTrue(visibleCols.isNotEmpty())
        assertEquals("A", visibleCols[0].label)
        assertEquals(Twip(2000L), visibleCols[0].sizeTwip)
        assertEquals(Twip(2000L), visibleCols[1].startTwip)

        // Divider hit-test on column A trailing edge (x = 2000 twips -> 200px at 144dpi / 1.0x)
        val colAEndPx = largeSheetController.documentTwipPointToScreenPx(Twip(2000L), Twip.ZERO).first
        val hitDivider = hitTestCalcHeaderDivider(
            pointerPx = colAEndPx - 2f,
            axis = CalcHeaderAxis.COLUMN,
            visibleHeaders = visibleCols,
            viewportController = largeSheetController,
            hitSlopPx = 12f,
        )
        assertEquals(0, hitDivider?.index)

        // Clamping min/max bounds on resize
        val tooSmall = computeResizedHeaderTwips(CalcHeaderAxis.COLUMN, visibleCols[0], Twip(50L))
        assertEquals(Twip(CalcSpreadsheetState.MIN_COLUMN_WIDTH_TWIPS), tooSmall)
        val tooLarge = computeResizedHeaderTwips(CalcHeaderAxis.COLUMN, visibleCols[0], Twip(99_999L))
        assertEquals(Twip(CalcSpreadsheetState.MAX_COLUMN_WIDTH_TWIPS), tooLarge)
    }

    @Test
    fun hitTestGraphicHandle_identifiesResizeKnobsAndTopRotationHandle() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(1440), Twip(2880), Twip(2880), Twip(1440)),
                rotationAngleHundredths = 4500,
                isChartOrOle = true,
            ),
        )
        val rotateStemPx = 48f
        val resolved = resolveGraphicHandles(overlay, controller, rotateStemPx)
        assertNotNull(resolved)
        assertEquals(45.0f, resolved!!.rotationAngleDegrees, 0.01f)
        assertEquals(9, resolved.knobs.size)

        val nw = resolved.knobs[SelectionHandleKind.GRAPHIC_NW]!!
        val se = resolved.knobs[SelectionHandleKind.GRAPHIC_SE]!!
        val rot = resolved.knobs[SelectionHandleKind.GRAPHIC_ROTATE]!!

        assertEquals(
            SelectionHandleKind.GRAPHIC_NW,
            hitTestGraphicHandle(nw.x, nw.y, overlay, controller, rotateStemPx, 20f),
        )
        assertEquals(
            SelectionHandleKind.GRAPHIC_SE,
            hitTestGraphicHandle(se.x, se.y, overlay, controller, rotateStemPx, 20f),
        )
        assertEquals(
            SelectionHandleKind.GRAPHIC_ROTATE,
            hitTestGraphicHandle(rot.x, rot.y, overlay, controller, rotateStemPx, 20f),
        )
        assertNull(hitTestGraphicHandle(950f, 1350f, overlay, controller, rotateStemPx, 20f))
    }
}
