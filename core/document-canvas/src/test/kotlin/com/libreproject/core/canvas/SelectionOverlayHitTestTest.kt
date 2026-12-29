package com.libreproject.core.canvas

import androidx.compose.ui.geometry.Offset
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.GraphicHandleRole
import com.libreproject.core.model.GraphicSelectionState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipPoint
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
            hitTestWaterdropHandleTarget(startGeom.centerXPx, startGeom.centerYPx, overlay, controller, radius, padding)?.kind,
        )
        assertEquals(
            SelectionHandleKind.END,
            hitTestWaterdropHandleTarget(endGeom.centerXPx, endGeom.centerYPx, overlay, controller, radius, padding)?.kind,
        )
        assertNull(
            hitTestWaterdropHandleTarget(0f, 0f, overlay, controller, radius, padding),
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
            hitTestWaterdropHandleTarget(narrowEndGeom.centerXPx + 2f, narrowEndGeom.centerYPx, narrowOverlay, controller, radius, padding)?.kind,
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
            hitTestCalcHandleTarget(handles!!.autoFillKnobCenter.x, handles.autoFillKnobCenter.y, overlay, controller, 24f)?.kind,
        )
        assertEquals(
            SelectionHandleKind.CELL_RANGE_TOP_LEFT,
            hitTestCalcHandleTarget(handles.topLeftKnobCenter.x, handles.topLeftKnobCenter.y, overlay, controller, 24f)?.kind,
        )
        assertNull(hitTestCalcHandleTarget(950f, 1350f, overlay, controller, 24f))
    }

    @Test
    fun calcHeadersOverlayGeometry_handlesLargeRowIndicesDividerHitAndClamping() {
        val largeSheetController = ViewportController(dpi = 144f).apply {
            configureDocument(TwipRect(Twip.ZERO, Twip.ZERO, Twip(50_000L), Twip(20_000_000L)), partIndex = 0)
            updateViewportSize(widthPx = 1000, heightPx = 1000, fitWidthIfUnset = false)
            setZoomMilli(1000)
        }
        val calcState = CalcSpreadsheetState(
            sheetGeometry = sheetGeometry(columns = mapOf(0 to 2000L), rows = mapOf(0 to 500L)),
        )

        // The engine cuts each row to whole pixels: 256 twips are 25 px (250 twips) here, not 25.6.
        val rows = CalcSheetLayout(calcState.sheetGeometry).at(largeSheetController).rows
        assertEquals(500L + 49_999L * 250L, rows.startTwipOf(50_000))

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
    fun hitTestGraphicHandle_identifiesResizeKnobsWithoutSyntheticTopStem() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(1440), Twip(2880), Twip(2880), Twip(1440)),
                rotationAngleHundredths = 4500,
                isChartOrOle = true,
            ),
        )
        val resolved = resolveGraphicHandles(overlay, controller)
        assertNotNull(resolved)
        assertEquals(45.0f, resolved!!.rotationAngleDegrees, 0.01f)
        assertEquals(8, resolved.knobs.size)
        assertNull(resolved.rotationPivot)

        val nw = resolved.knobs[SelectionHandleKind.GRAPHIC_NW]!!
        val se = resolved.knobs[SelectionHandleKind.GRAPHIC_SE]!!

        assertEquals(
            SelectionHandleKind.GRAPHIC_NW,
            hitTestGraphicHandleTarget(nw.x, nw.y, overlay, controller, 20f)?.kind,
        )
        assertEquals(
            SelectionHandleKind.GRAPHIC_SE,
            hitTestGraphicHandleTarget(se.x, se.y, overlay, controller, 20f)?.kind,
        )
        // No synthetic stem handle exists above the shape's top edge (clicking there would deselect).
        assertNull(
            hitTestGraphicHandleTarget(resolved.bounds.centerX, resolved.bounds.top - 48f, overlay, controller, 20f),
        )
        assertNull(hitTestGraphicHandleTarget(950f, 1350f, overlay, controller, 20f))
    }

    @Test
    fun hitTestCalcHandleTarget_usesTighterRadiusDisambiguatesClosestKnobAndRespectsReadOnly() {
        val controller = createController()
        // Narrow single cell where both knobs are ~20px apart horizontally, ~17px vertically.
        val overlay = SelectionOverlayState(
            cellCursor = CellCursorState(
                bounds = TwipRect(Twip(1280), Twip(512), Twip(200), Twip(170)),
                column = 1,
                row = 2,
                addressLabel = "B3",
                formulaText = "",
            ),
        )
        val handles = requireNotNull(resolveCalcHandles(overlay, controller))
        val tightRadiusPx = CALC_HANDLE_HIT_RADIUS_DP // density = 1f for dp == px check

        // Point 22dp away from AutoFill misses the tightened 18dp radius (previously captured at 28dp).
        assertNull(
            hitTestCalcHandleTarget(
                handles.autoFillKnobCenter.x + 22f,
                handles.autoFillKnobCenter.y,
                overlay,
                controller,
                tightRadiusPx,
            ),
        )

        // When both knobs lie inside hitRadiusPx, the closer knob wins; exact midpoint breaks to AutoFill.
        val nearTopLeft = hitTestCalcHandleTarget(
            handles.topLeftKnobCenter.x + 1f,
            handles.topLeftKnobCenter.y + 1f,
            overlay,
            controller,
            hitRadiusPx = 40f,
        )
        assertEquals(SelectionHandleKind.CELL_RANGE_TOP_LEFT, nearTopLeft?.kind)
        assertEquals(handles.topLeftKnobCenter, nearTopLeft?.knobCenter)

        val mid = Offset(
            (handles.topLeftKnobCenter.x + handles.autoFillKnobCenter.x) / 2f,
            (handles.topLeftKnobCenter.y + handles.autoFillKnobCenter.y) / 2f,
        )
        assertEquals(
            SelectionHandleKind.CELL_AUTO_FILL,
            hitTestCalcHandleTarget(mid.x, mid.y, overlay, controller, hitRadiusPx = 40f)?.kind,
        )

        // Read-only mode disables AutoFill while keeping range selection handle active.
        assertNull(
            hitTestCalcHandleTarget(
                handles.autoFillKnobCenter.x,
                handles.autoFillKnobCenter.y,
                overlay,
                controller,
                hitRadiusPx = 10f,
                allowAutoFill = false,
            ),
        )
        assertEquals(
            SelectionHandleKind.CELL_RANGE_TOP_LEFT,
            hitTestCalcHandleTarget(
                handles.topLeftKnobCenter.x,
                handles.topLeftKnobCenter.y,
                overlay,
                controller,
                hitRadiusPx = 10f,
                allowAutoFill = false,
            )?.kind,
        )
    }

    @Test
    fun calcKnobUnderAMouse_isTakenOnlyWhereItIsDrawnButAfterAnyHold() {
        val down = Offset(100f, 100f)
        fun decision(x: Float, heldMs: Long) = evaluateCalcHandleTouchDecision(
            downPosition = down,
            currentPosition = Offset(x, 100f),
            touchSlopPx = MouseSelection.DRAG_SLOP_DP,
            elapsedMillis = heldMs,
            longPressTimeoutMillis = 1_000_000_000L,
            pointerPressed = true,
            activePointerCount = 1,
            eventConsumed = false,
        )
        // The selection drag underneath starts past the same slop: both must agree on the exact edge.
        assertEquals(CalcHandleTouchDecision.PENDING, decision(103f, 50L))
        assertEquals(CalcHandleTouchDecision.CLAIM_DRAG, decision(103.1f, 5_000L))
        assertTrue(MouseSelection.HANDLE_HIT_RADIUS_DP < CALC_HANDLE_HIT_RADIUS_DP)
    }

    @Test
    fun evaluateCalcHandleTouchDecision_passesThroughTapsLongPressAndMultiTouchAndClaimsQuickDrag() {
        val down = Offset(100f, 100f)
        val slop = 16f
        val longPressMs = 400L

        // Slight jitter inside slop before timeout stays pending.
        assertEquals(
            CalcHandleTouchDecision.PENDING,
            evaluateCalcHandleTouchDecision(down, Offset(108f, 104f), slop, 50L, longPressMs, true, 1, false),
        )

        // Tap (pointer lifted before crossing slop) passes through to document tap/double-tap.
        assertEquals(
            CalcHandleTouchDecision.PASS_THROUGH,
            evaluateCalcHandleTouchDecision(down, Offset(104f, 102f), slop, 80L, longPressMs, false, 1, false),
        )

        // Quick single-finger move past slop before timeout claims the Calc handle drag.
        assertEquals(
            CalcHandleTouchDecision.CLAIM_DRAG,
            evaluateCalcHandleTouchDecision(down, Offset(120f, 100f), slop, 120L, longPressMs, true, 1, false),
        )

        // Holding until long-press timeout passes through to document long press, even if moving at timeout.
        assertEquals(
            CalcHandleTouchDecision.PASS_THROUGH,
            evaluateCalcHandleTouchDecision(down, Offset(100f, 100f), slop, 400L, longPressMs, true, 1, false),
        )
        assertEquals(
            CalcHandleTouchDecision.PASS_THROUGH,
            evaluateCalcHandleTouchDecision(down, Offset(140f, 100f), slop, 400L, longPressMs, true, 1, false),
        )

        // Second finger (pinch zoom) passes through even past touch slop.
        assertEquals(
            CalcHandleTouchDecision.PASS_THROUGH,
            evaluateCalcHandleTouchDecision(down, Offset(140f, 100f), slop, 60L, longPressMs, true, 2, false),
        )

        // Event already consumed by an overlay above passes through.
        assertEquals(
            CalcHandleTouchDecision.PASS_THROUGH,
            evaluateCalcHandleTouchDecision(down, Offset(140f, 100f), slop, 60L, longPressMs, true, 1, true),
        )
    }

    @Test
    fun computeCalcHandleDragPoint_anchorsAtKnobCenterAndTranslatesFingerDeltaContinuously() {
        val knob = Offset(200f, 150f)
        val fingerDown = Offset(212f, 158f) // finger landed 12px right, 8px below knob

        // Zero finger delta lands exactly on the knob center (DOWN anchor).
        assertEquals(knob, computeCalcHandleDragPoint(knob, fingerDown, fingerDown))

        // Dragging finger +0px horizontally and +60px vertically moves knob point by (0, +60).
        assertEquals(
            Offset(200f, 210f),
            computeCalcHandleDragPoint(knob, fingerDown, Offset(212f, 218f)),
        )

        // Dragging off the top-left edge clamps cleanly to 0f.
        assertEquals(
            Offset(0f, 0f),
            computeCalcHandleDragPoint(knob, fingerDown, Offset(0f, 0f)),
        )
    }

    @Test
    fun resolveGraphicHandles_usesExactEngineSubsetAndRotationPivotWhenPresent() {
        val controller = createController()
        // 1. Standard rotate mode with Ref1 pivot & exact rotated handle coordinates.
        val rotateOverlay = SelectionOverlayState(
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(1440), Twip(2880), Twip(2880), Twip(1440)),
                rotationAngleHundredths = 3000,
                handles = mapOf(
                    GraphicHandleRole.NW to TwipPoint(Twip(1800), Twip(2600)),
                    GraphicHandleRole.SE to TwipPoint(Twip(4000), Twip(4500)),
                ),
                rotationPivot = TwipPoint(Twip(2900), Twip(3550)),
                isRotateMode = true,
            ),
        )
        val resolved = requireNotNull(resolveGraphicHandles(rotateOverlay, controller))
        assertTrue(resolved.isRotateMode)
        assertEquals(setOf(SelectionHandleKind.GRAPHIC_NW, SelectionHandleKind.GRAPHIC_SE), resolved.knobs.keys)
        val (expectedNwX, expectedNwY) = controller.documentTwipPointToScreenPx(Twip(1800), Twip(2600))
        val (expectedSeX, expectedSeY) = controller.documentTwipPointToScreenPx(Twip(4000), Twip(4500))
        val (expectedPivotX, expectedPivotY) = controller.documentTwipPointToScreenPx(Twip(2900), Twip(3550))
        assertEquals(expectedNwX, resolved.knobs[SelectionHandleKind.GRAPHIC_NW]!!.x, 0.5f)
        assertEquals(expectedNwY, resolved.knobs[SelectionHandleKind.GRAPHIC_NW]!!.y, 0.5f)
        assertEquals(expectedSeX, resolved.knobs[SelectionHandleKind.GRAPHIC_SE]!!.x, 0.5f)
        assertEquals(expectedSeY, resolved.knobs[SelectionHandleKind.GRAPHIC_SE]!!.y, 0.5f)
        assertEquals(expectedPivotX, resolved.rotationPivot!!.x, 0.5f)
        assertEquals(expectedPivotY, resolved.rotationPivot!!.y, 0.5f)

        // 2. Writer image limited rotate mode (no Ref1, strictly 4 corners) falls back pivot to center.
        val limitedOverlay = SelectionOverlayState(
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(1440), Twip(2880), Twip(2880), Twip(1440)),
                handles = mapOf(
                    GraphicHandleRole.NW to TwipPoint(Twip(1440), Twip(2880)),
                    GraphicHandleRole.NE to TwipPoint(Twip(4320), Twip(2880)),
                    GraphicHandleRole.SW to TwipPoint(Twip(1440), Twip(4320)),
                    GraphicHandleRole.SE to TwipPoint(Twip(4320), Twip(4320)),
                ),
                rotationPivot = null,
                isRotateMode = true,
            ),
        )
        val limitedResolved = requireNotNull(resolveGraphicHandles(limitedOverlay, controller))
        assertTrue(limitedResolved.isRotateMode)
        assertEquals(4, limitedResolved.knobs.size)
        assertNull(limitedResolved.knobs[SelectionHandleKind.GRAPHIC_N])
        assertEquals(limitedResolved.bounds.centerX, limitedResolved.rotationPivot!!.x, 0.5f)
        assertEquals(limitedResolved.bounds.centerY, limitedResolved.rotationPivot!!.y, 0.5f)
    }

    @Test
    fun hitTestGraphicAndWaterdropTargets_anchorDragsAtExactHandleAndCaretWithoutInitialJump() {
        val controller = createController()
        val overlay = SelectionOverlayState(
            textSelectionRects = listOf(TwipRect(Twip(1440), Twip(1440), Twip(2880), Twip(288))),
            handleStart = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(288)),
            handleEnd = TwipRect(Twip(4320), Twip(1440), Twip.ZERO, Twip(288)),
            graphicSelection = GraphicSelectionState(
                bounds = TwipRect(Twip(1440), Twip(2880), Twip(2880), Twip(1440)),
            ),
        )

        // Graphic handle: thumb lands 18px off-center of SE knob, but anchor stays on exact SE knob.
        val resolvedGraphic = requireNotNull(resolveGraphicHandles(overlay, controller))
        val seKnob = resolvedGraphic.knobs[SelectionHandleKind.GRAPHIC_SE]!!
        val fingerDownGraphic = Offset(seKnob.x + 15f, seKnob.y + 10f)
        val graphicHit = requireNotNull(
            hitTestGraphicHandleTarget(
                touchXPx = fingerDownGraphic.x,
                touchYPx = fingerDownGraphic.y,
                overlay = overlay,
                viewportController = controller,
                hitRadiusPx = 30f,
            ),
        )
        assertEquals(SelectionHandleKind.GRAPHIC_SE, graphicHit.kind)
        assertEquals(seKnob, graphicHit.knobCenter)
        assertEquals(
            seKnob,
            computeAnchoredHandleDragPoint(graphicHit.knobCenter, fingerDownGraphic, fingerDownGraphic),
        )
        assertEquals(
            Offset(seKnob.x + 25f, seKnob.y - 12f),
            computeAnchoredHandleDragPoint(
                graphicHit.knobCenter,
                fingerDownGraphic,
                Offset(fingerDownGraphic.x + 25f, fingerDownGraphic.y - 12f),
            ),
        )

        // Waterdrop handle: thumb grabs the slanted bulb below-left of START, but anchor is exact caret center.
        val resolvedText = resolveSelectionHandles(overlay, controller)
        val startAnchorRect = requireNotNull(resolvedText.startAnchor)
        val bulb = computeWaterdropGeometry(startAnchorRect, SelectionHandleKind.START, radiusPx = 20f)
        val fingerDownText = Offset(bulb.centerXPx - 6f, bulb.centerYPx + 4f)
        val waterdropHit = requireNotNull(
            hitTestWaterdropHandleTarget(
                touchXPx = fingerDownText.x,
                touchYPx = fingerDownText.y,
                overlay = overlay,
                viewportController = controller,
                handleRadiusPx = 20f,
                hitPaddingPx = 24f,
            ),
        )
        assertEquals(SelectionHandleKind.START, waterdropHit.kind)
        assertEquals(startAnchorRect.left, waterdropHit.anchorPoint.x, 0.5f)
        assertEquals(startAnchorRect.centerY, waterdropHit.anchorPoint.y, 0.5f)
        // Moving the thumb +18px right moves the engine caret target by exactly +18px right, zero jump.
        val moved = computeAnchoredHandleDragPoint(
            waterdropHit.anchorPoint,
            fingerDownText,
            Offset(fingerDownText.x + 18f, fingerDownText.y),
        )
        assertEquals(startAnchorRect.left + 18f, moved.x, 0.5f)
        assertEquals(startAnchorRect.centerY, moved.y, 0.5f)
    }

    @Test
    fun resizePreview_movesOnlyTheSidesOfTheDraggedHandle() {
        val frame = ScreenRectPx(100f, 100f, 300f, 200f)
        fun preview(handle: SelectionHandleKind, x: Float, y: Float) = previewResizedBounds(frame, handle, Offset(x, y))

        assertEquals(ScreenRectPx(100f, 100f, 350f, 260f), preview(SelectionHandleKind.GRAPHIC_SE, 350f, 260f))
        assertEquals(ScreenRectPx(80f, 70f, 300f, 200f), preview(SelectionHandleKind.GRAPHIC_NW, 80f, 70f))
        assertEquals(ScreenRectPx(100f, 60f, 300f, 200f), preview(SelectionHandleKind.GRAPHIC_N, 999f, 60f))
        assertEquals(ScreenRectPx(120f, 100f, 300f, 200f), preview(SelectionHandleKind.GRAPHIC_W, 120f, 999f))
        assertEquals("past the other side", ScreenRectPx(300f, 200f, 400f, 250f), preview(SelectionHandleKind.GRAPHIC_NW, 400f, 250f))
        for (handle in SelectionHandleKind.entries.filterNot { it.name.startsWith("GRAPHIC_") }) {
            assertNull("$handle", preview(handle, 350f, 260f))
        }
    }
}
