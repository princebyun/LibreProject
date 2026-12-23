package com.libreproject.core.lok

import com.libreproject.core.model.GraphicHandleRole
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipPoint
import com.libreproject.core.model.TwipRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LokSelectionCallbackParserTest {

    @Test
    fun parseVisibleCursor_supportsLegacyCsvModernJsonAndEmpty() {
        val csv = LokSelectionCallbackParser.parseVisibleCursor("1440, 2880, 0, 276")
        assertTrue(csv is LokSelectionCallbackParser.RectParseResult.Rect)
        assertEquals(
            TwipRect(Twip(1440), Twip(2880), Twip(0), Twip(276)),
            (csv as LokSelectionCallbackParser.RectParseResult.Rect).rect,
        )

        val jsonPayload = """{"rectangle": "2000, 3000, 15, 320", "mispelledWord": 0}"""
        val jsonRes = LokSelectionCallbackParser.parseVisibleCursor(jsonPayload)
        assertTrue(jsonRes is LokSelectionCallbackParser.RectParseResult.Rect)
        assertEquals(
            TwipRect(Twip(2000), Twip(3000), Twip(15), Twip(320)),
            (jsonRes as LokSelectionCallbackParser.RectParseResult.Rect).rect,
        )

        assertEquals(
            LokSelectionCallbackParser.RectParseResult.Clear,
            LokSelectionCallbackParser.parseVisibleCursor("""{"rectangle": "EMPTY"}"""),
        )
        assertEquals(
            LokSelectionCallbackParser.RectParseResult.Clear,
            LokSelectionCallbackParser.parseVisibleCursor("EMPTY"),
        )
        assertEquals(
            LokSelectionCallbackParser.RectParseResult.Ignored,
            LokSelectionCallbackParser.parseVisibleCursor("malformed-payload"),
        )
        assertEquals(
            LokSelectionCallbackParser.RectParseResult.Ignored,
            LokSelectionCallbackParser.parseVisibleCursor("100, 200, 0, 0"),
        )
    }

    @Test
    fun parseTextSelectionRects_parsesMultiLineRectsAndEmpty() {
        val rects = LokSelectionCallbackParser.parseTextSelectionRects(
            "1440, 1440, 4200, 280; 1440, 1720, 2100, 280; ",
        )
        assertNotNull(rects)
        assertEquals(2, rects!!.size)
        assertEquals(TwipRect(Twip(1440), Twip(1440), Twip(4200), Twip(280)), rects[0])
        assertEquals(TwipRect(Twip(1440), Twip(1720), Twip(2100), Twip(280)), rects[1])

        assertEquals(emptyList<TwipRect>(), LokSelectionCallbackParser.parseTextSelectionRects("EMPTY"))
        assertEquals(emptyList<TwipRect>(), LokSelectionCallbackParser.parseTextSelectionRects("   "))
        assertNull(LokSelectionCallbackParser.parseTextSelectionRects("not-valid"))
    }

    @Test
    fun parseCellCursor_readsPositionAndFormula() {
        val parsed = LokSelectionCallbackParser.parseCellCursor("1200, 250, 1280, 256, 1, 13", "=SUM(A1:A10)")
        assertTrue(parsed is LokSelectionCallbackParser.CellCursorParseResult.Cursor)
        val cell = (parsed as LokSelectionCallbackParser.CellCursorParseResult.Cursor).cursor
        assertEquals(1, cell.column)
        assertEquals(13, cell.row)
        assertEquals("B14", cell.addressLabel)
        assertEquals("=SUM(A1:A10)", cell.formulaText)
    }

    @Test
    fun parseSearchResultSelection_filtersByActivePart() {
        val payload = """
            {
              "searchString": "Libre",
              "highlightAll": "true",
              "searchResultSelection": [
                {"part": "0", "rectangles": "100, 200, 500, 240; 100, 500, 600, 240"},
                {"part": "1", "rectangles": "300, 400, 700, 240"}
              ]
            }
        """.trimIndent()

        val part0 = LokSelectionCallbackParser.parseSearchResultSelection(payload, activePartIndex = 0)
        assertEquals(2, part0?.size)
        val part1 = LokSelectionCallbackParser.parseSearchResultSelection(payload, activePartIndex = 1)
        assertEquals(1, part1?.size)
        assertEquals(Twip(300), part1?.first()?.x)
    }

    @Test
    fun viewSelectionStateReducer_mergesIncrementalCursorSelectionAndHandles() {
        val reducer = ViewSelectionStateReducer()

        // Caret arrives without prior CURSOR_VISIBLE -> visible by default
        val s1 = reducer.reduce(
            LokSelectionCallbackParser.CALLBACK_INVALIDATE_VISIBLE_CURSOR,
            "1440, 1440, 0, 280",
            activePartIndex = 0,
        )!!
        assertTrue(s1.isCaretVisible)
        assertEquals(Twip(1440), s1.caretRect?.x)

        // Explicit hide respected on subsequent cursor invalidation
        val s2 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CURSOR_VISIBLE, "false", 0)!!
        assertFalse(s2.isCaretVisible)
        val s3 = reducer.reduce(
            LokSelectionCallbackParser.CALLBACK_INVALIDATE_VISIBLE_CURSOR,
            "2000, 1440, 0, 280",
            0,
        )!!
        assertFalse(s3.isCaretVisible)
        assertEquals(Twip(2000), s3.caretRect?.x)

        // Text selection + start/end handles accumulate
        reducer.reduce(LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION, "1440, 1440, 3000, 280", 0)!!
        reducer.reduce(LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_START, "1440, 1440, 0, 280", 0)!!
        val s4 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_END, "4440, 1440, 0, 280", 0)!!
        assertEquals(1, s4.textSelectionRects.size)
        assertEquals(Twip(1440), s4.handleStart?.x)
        assertEquals(Twip(4440), s4.handleEnd?.x)

        // Clearing text selection also clears handles
        val s5 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION, "EMPTY", 0)!!
        assertTrue(s5.textSelectionRects.isEmpty())
        assertNull(s5.handleStart)
        assertNull(s5.handleEnd)

        // Cell formula before cell cursor attaches once cell cursor arrives
        assertNull(reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_FORMULA, "=A1+B1", 0))
        val s6 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_CURSOR, "0, 0, 1280, 256, 2, 0", 0)!!
        assertEquals("C1", s6.cellCursor?.addressLabel)
        assertEquals("=A1+B1", s6.cellCursor?.formulaText)

        // Graphic selection with rotation
        val s7 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_GRAPHIC_SELECTION, "500, 600, 2000, 1500, 4500", 0)!!
        assertEquals(4500, s7.graphicSelection?.rotationAngleHundredths)
        val s8 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_GRAPHIC_SELECTION, "INVISIBLE", 0)!!
        assertNull(s8.graphicSelection)
    }

    @Test
    fun viewSelectionStateReducer_knowsWhetherTheCurrentCellHasAListButton() {
        val reducer = ViewSelectionStateReducer()
        val button = LokSelectionCallbackParser.CALLBACK_VALIDITY_LIST_BUTTON
        val cursor = LokSelectionCallbackParser.CALLBACK_CELL_CURSOR
        assertTrue(LokSelectionCallbackParser.isSelectionCallback(button))

        assertFalse(reducer.reduce(cursor, "1280, 256, 1280, 256, 1, 1", 0)!!.isListButtonShown)
        assertTrue(reducer.reduce(button, "1, 1, 1", 0)!!.isListButtonShown)
        // The engine reports the button of the next cell before the end of the old one.
        assertFalse(reducer.reduce(button, "1, 2, 1", 0)!!.isListButtonShown)
        assertNull(reducer.reduce(button, "1, 1, 0", 0))
        assertTrue(reducer.reduce(cursor, "1280, 512, 1280, 256, 1, 2", 0)!!.isListButtonShown)
        assertFalse(reducer.reduce(button, "1, 2, 0", 0)!!.isListButtonShown)
        assertNull(reducer.reduce(button, "EMPTY", 0))
    }

    @Test
    fun viewSelectionStateReducer_handlesCalcAddressRangeSelectionAndAutoFillArea() {
        val reducer = ViewSelectionStateReducer()

        // Pending cell address attaches when cell cursor arrives
        assertNull(reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS, "B2:D5", 0))
        val s1 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_CURSOR, "1280, 256, 1280, 256, 1, 1", 0)!!
        assertEquals("B2:D5", s1.cellCursor?.addressLabel)

        // Multi-cell selection area + AutoFill preview area
        val s2 = reducer.reduce(
            LokSelectionCallbackParser.CALLBACK_CELL_SELECTION_AREA,
            "1280, 256, 3840, 1024",
            0,
        )!!
        assertEquals(TwipRect(Twip(1280), Twip(256), Twip(3840), Twip(1024)), s2.cellSelectionArea)

        val s3 = reducer.reduce(
            LokSelectionCallbackParser.CALLBACK_CELL_AUTO_FILL_AREA,
            "1280, 256, 3840, 2048",
            0,
        )!!
        assertEquals(Twip(2048), s3.cellAutoFillArea?.height)

        // Updating cell address after cursor exists updates immediately; EMPTY clears range/autofill
        val s4 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS, "C10", 0)!!
        assertEquals("C10", s4.cellCursor?.addressLabel)
        val s5 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_SELECTION_AREA, "EMPTY", 0)!!
        assertNull(s5.cellSelectionArea)
        val s6 = reducer.reduce(LokSelectionCallbackParser.CALLBACK_CELL_AUTO_FILL_AREA, "EMPTY", 0)!!
        assertNull(s6.cellAutoFillArea)
    }

    @Test
    fun parseCellCursor_acceptsJsonWrappedCommandValuesPayload() {
        val parsed = LokSelectionCallbackParser.parseCellCursor(
            payload = """{"commandValues": "1280, 512, 1280, 256, 1, 2"}""",
            formulaText = "=SUM(A1:A2)",
        )
        assertTrue(parsed is LokSelectionCallbackParser.CellCursorParseResult.Cursor)
        val cursor = (parsed as LokSelectionCallbackParser.CellCursorParseResult.Cursor).cursor
        assertEquals("B3", cursor.addressLabel)
        assertEquals(1, cursor.column)
        assertEquals(2, cursor.row)
        assertEquals("=SUM(A1:A2)", cursor.formulaText)
    }

    @Test
    fun parseGraphicSelection_acceptsLok26TrailingJsonAndExtractsExactHandles() {
        val payload = """
            1000, 2000, 3000, 1500, 4500, {"id":"94812","type":1,"OrdNum":0,"isMathObject":true,"handles":{"kinds":{"rectangle":{"1":[{"id":0,"kind":1,"pointer":23,"point":{"x":1200,"y":1800}}],"2":[{"id":1,"kind":2,"pointer":21,"point":{"x":2500,"y":1900}}],"3":[{"id":2,"kind":3,"pointer":24,"point":{"x":3900,"y":2100}}],"4":[{"id":3,"kind":4,"pointer":22,"point":{"x":1100,"y":2750}}],"5":[{"id":4,"kind":5,"pointer":22,"point":{"x":3800,"y":2750}}],"6":[{"id":5,"kind":6,"pointer":24,"point":{"x":1050,"y":3400}}],"7":[{"id":6,"kind":7,"pointer":21,"point":{"x":2500,"y":3500}}],"8":[{"id":7,"kind":8,"pointer":23,"point":{"x":3950,"y":3600}}]}}}}
        """.trimIndent()

        val parsed = LokSelectionCallbackParser.parseGraphicSelection(payload)
        assertTrue(parsed is LokSelectionCallbackParser.GraphicParseResult.Graphic)
        val selection = (parsed as LokSelectionCallbackParser.GraphicParseResult.Graphic).selection
        assertEquals(TwipRect(Twip(1000), Twip(2000), Twip(3000), Twip(1500)), selection.bounds)
        assertEquals(4500, selection.rotationAngleHundredths)
        assertTrue(selection.isChartOrOle)
        assertEquals(8, selection.handles.size)
        assertEquals(TwipPoint(Twip(1200), Twip(1800)), selection.handles[GraphicHandleRole.NW])
        assertEquals(TwipPoint(Twip(3950), Twip(3600)), selection.handles[GraphicHandleRole.SE])

        // Even if the trailing JSON is truncated/malformed, the leading bounds & angle still parse.
        val truncated = LokSelectionCallbackParser.parseGraphicSelection("100, 200, 300, 400, 0, {\"id\":\"broken")
        assertTrue(truncated is LokSelectionCallbackParser.GraphicParseResult.Graphic)
        val fallback = (truncated as LokSelectionCallbackParser.GraphicParseResult.Graphic).selection
        assertEquals(TwipRect(Twip(100), Twip(200), Twip(300), Twip(400)), fallback.bounds)
        assertTrue(fallback.handles.isEmpty())
        assertFalse(fallback.isRotateMode)
        assertNull(fallback.rotationPivot)
    }

    @Test
    fun parseGraphicSelection_detectsRotateModeFromRef1PivotAndLimitedWriterCorners() {
        // 1. Standard SdrDragMode::Rotate emits SdrHdlKind::Ref1 ("12") in handles.kinds.others.
        val rotatePayload = """
            1000, 2000, 3000, 1500, 1500, {"id":"42","handles":{"kinds":{"rectangle":{"1":[{"id":0,"kind":1,"point":{"x":"1000","y":"2000"}}],"3":[{"id":2,"kind":3,"point":{"x":"4000","y":"2000"}}],"6":[{"id":5,"kind":6,"point":{"x":"1000","y":"3500"}}],"8":[{"id":7,"kind":8,"point":{"x":"4000","y":"3500"}}],"2":[{"id":1,"kind":2,"point":{"x":"2500","y":"2000"}}],"4":[{"id":3,"kind":4,"point":{"x":"1000","y":"2750"}}],"5":[{"id":4,"kind":5,"point":{"x":"4000","y":"2750"}}],"7":[{"id":6,"kind":7,"point":{"x":"2500","y":"3500"}}]},"others":{"12":[{"id":0,"kind":12,"point":{"x":"2500","y":"2750"}}]}}}}
        """.trimIndent()
        val rotateSelection = (LokSelectionCallbackParser.parseGraphicSelection(rotatePayload) as LokSelectionCallbackParser.GraphicParseResult.Graphic).selection
        assertTrue(rotateSelection.isRotateMode)
        assertEquals(TwipPoint(Twip(2500), Twip(2750)), rotateSelection.rotationPivot)
        assertEquals(8, rotateSelection.handles.size)

        // 2. Writer image (SwGrfNode, bLimitedRotation=true) omits Ref1 and edges, emitting strictly 4 corners.
        val limitedRotatePayload = """
            1000, 2000, 3000, 1500, 0, {"id":"99","handles":{"kinds":{"rectangle":{"1":[{"id":0,"kind":1,"point":{"x":1000,"y":2000}}],"3":[{"id":1,"kind":3,"point":{"x":4000,"y":2000}}],"6":[{"id":2,"kind":6,"point":{"x":1000,"y":3500}}],"8":[{"id":3,"kind":8,"point":{"x":4000,"y":3500}}]}}}}
        """.trimIndent()
        val limitedSelection = (LokSelectionCallbackParser.parseGraphicSelection(limitedRotatePayload) as LokSelectionCallbackParser.GraphicParseResult.Graphic).selection
        assertTrue(limitedSelection.isRotateMode)
        assertNull(limitedSelection.rotationPivot)
        assertEquals(
            setOf(GraphicHandleRole.NW, GraphicHandleRole.NE, GraphicHandleRole.SW, GraphicHandleRole.SE),
            limitedSelection.handles.keys,
        )

        // 3. Mirror mode emits both Ref1 ("12") and Ref2 ("13") -> must not be misclassified as rotate mode.
        val mirrorPayload = """
            1000, 2000, 3000, 1500, 0, {"id":"77","handles":{"kinds":{"rectangle":{"1":[{"id":0,"kind":1,"point":{"x":1000,"y":2000}}],"2":[{"id":1,"kind":2,"point":{"x":2500,"y":2000}}]},"others":{"12":[{"id":0,"kind":12,"point":{"x":2500,"y":1800}}],"13":[{"id":1,"kind":13,"point":{"x":2500,"y":3700}}]}}}}
        """.trimIndent()
        val mirrorSelection = (LokSelectionCallbackParser.parseGraphicSelection(mirrorPayload) as LokSelectionCallbackParser.GraphicParseResult.Graphic).selection
        assertFalse(mirrorSelection.isRotateMode)
        assertNull(mirrorSelection.rotationPivot)
    }
}
