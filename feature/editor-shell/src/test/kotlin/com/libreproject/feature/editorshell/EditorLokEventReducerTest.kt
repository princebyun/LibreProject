package com.libreproject.feature.editorshell

import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLokEventReducerTest {

    private val sessionId = SessionId("s")
    private val viewId = ViewId(0)
    private val rect = TwipRect(Twip(0), Twip(0), Twip(100), Twip(100))

    @Test
    fun `cell cursor keeps the formula being typed while editing`() {
        val editing = EditorUiState(
            calcState = CalcSpreadsheetState(formulaInputText = "=SUM(", isFormulaEditing = true),
        )
        val event = LokCallbackEvent.SelectionChanged(
            sessionId,
            viewId,
            SelectionOverlayState(cellCursor = CellCursorState(rect, column = 1, row = 2, addressLabel = "B3", formulaText = "42")),
        )

        val reduced = EditorLokEventReducer.reduce(editing, event)

        assertEquals("B3", reduced.calcState.activeAddressLabel)
        assertEquals("42", reduced.calcState.engineFormulaText)
        assertEquals("=SUM(", reduced.calcState.formulaInputText)

        val idle = EditorLokEventReducer.reduce(EditorUiState(), event)
        assertEquals("42", idle.calcState.formulaInputText)
    }

    @Test
    fun `search highlights update the match count and not-found resets it`() {
        val searching = EditorUiState(searchBarState = SearchBarState(query = "a", notFound = true))
        val found = EditorLokEventReducer.reduce(
            searching,
            LokCallbackEvent.SelectionChanged(sessionId, viewId, SelectionOverlayState(searchHighlightRects = listOf(rect, rect))),
        )
        assertEquals(2, found.searchBarState?.matchCount)
        assertFalse(found.searchBarState!!.notFound)

        val notFound = EditorLokEventReducer.reduce(found, LokCallbackEvent.SearchNotFound(sessionId, viewId, "a"))
        assertEquals(0, notFound.searchBarState?.matchCount)
        assertTrue(notFound.searchBarState!!.notFound)
    }

    @Test
    fun `chart context turns on in-place OLE and chart editing`() {
        val reduced = EditorLokEventReducer.reduce(
            EditorUiState(),
            LokCallbackEvent.ContextChanged(sessionId, viewId, EditingContext.EMBEDDED_CHART),
        )
        assertTrue(reduced.isInPlaceOleActive)
        assertTrue(reduced.calcState.activeChartEditing)
    }

    @Test
    fun `uno state broadcasts update formatting and ignore disabled values`() {
        var state = EditorUiState()
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.BOLD, "true")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CENTER_PARA, "true")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CHAR_FONT_NAME, "Noto Sans KR;")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.FONT_HEIGHT, "14 pt")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.UNDO, "disabled")
        assertTrue(state.formattingState.isBold)
        assertEquals(TextAlignment.CENTER, state.formattingState.alignment)
        assertEquals("Noto Sans KR", state.formattingState.fontName)
        assertEquals(14f, state.formattingState.fontSizePt, 0.001f)
        assertFalse(state.formattingState.canUndo)

        val keptFont = EditorLokEventReducer.applyUnoState(state, UnoCommand.CHAR_FONT_NAME, "disabled")
        assertEquals("Noto Sans KR", keptFont.formattingState.fontName)
    }

    @Test
    fun `unfreezing clears the frozen counts`() {
        val frozen = EditorUiState(
            calcState = CalcSpreadsheetState(isFrozenPanes = true, frozenColumnCount = 1, frozenRowCount = 2),
        )
        val reduced = EditorLokEventReducer.applyUnoState(frozen, UnoCommand.CALC_FREEZE_PANES, "false")
        assertFalse(reduced.calcState.isFrozenPanes)
        assertEquals(0, reduced.calcState.frozenColumnCount)
        assertEquals(0, reduced.calcState.frozenRowCount)
    }

    @Test
    fun `events without a state change leave the state untouched`() {
        val state = EditorUiState()
        val reduced = EditorLokEventReducer.reduce(
            state,
            LokCallbackEvent.CalcHeadersInvalidated(sessionId, viewId, axis = "row"),
        )
        assertSame(state, reduced)
    }
}
