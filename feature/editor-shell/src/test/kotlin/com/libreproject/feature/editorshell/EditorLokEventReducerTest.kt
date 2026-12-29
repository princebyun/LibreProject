package com.libreproject.feature.editorshell

import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.CalcSizeSpan
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.core.model.testing.UnoContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLokEventReducerTest {

    private val sessionId = SessionId("s")
    private val viewId = ViewId(0)
    private val rect = TwipRect(Twip(0), Twip(0), Twip(100), Twip(100))

    @Test
    fun `sheet sizes and slide view are taken from the engine as reported`() {
        val geometry = CalcSheetGeometry(columns = listOf(CalcSizeSpan(9, 100L)), rows = listOf(CalcSizeSpan(9, 50L)))
        val event = LokCallbackEvent.DocumentSizeOrPartsChanged(
            sessionId, viewId, rect, currentPart = 0, parts = emptyList(),
            slideViewMode = SlideViewMode.MASTER, sheetGeometry = geometry,
        )
        val reduced = EditorLokEventReducer.reduce(EditorUiState(), event)
        assertEquals(geometry, reduced.calcState.sheetGeometry)
        assertEquals(SlideViewMode.MASTER, reduced.impressDrawState.viewMode)
        assertEquals(EditingContext.MASTER_PAGE, reduced.activeContext)

        // Without a view change the context the user is in stays.
        val inText = reduced.copy(activeContext = EditingContext.DRAW_SHAPE)
        assertEquals(EditingContext.DRAW_SHAPE, EditorLokEventReducer.reduce(inText, event).activeContext)
        // Another sheet without sizes: not those of the sheet before.
        assertNull(EditorLokEventReducer.reduce(reduced, event.copy(sheetGeometry = null)).calcState.sheetGeometry)
    }

    /** The engine module drops every other state, so one read here without being listed would never arrive. */
    @Test
    fun `the states read here are the ones the engine module lets through`() {
        val samples = listOf("true", "false", "14", "IsLandscape", "3 words, 15 characters", "Average: 2; Sum: 6")
        val base = EditorUiState()
        // Left is the default alignment, so reporting it changes nothing there.
        val starts = listOf(base, base.copy(formattingState = base.formattingState.copy(alignment = TextAlignment.RIGHT)))
        val read = UnoContract.commandConstants.values.filterTo(HashSet()) { command ->
            starts.any { start -> samples.any { EditorLokEventReducer.applyUnoState(start, command, it) != start } }
        }

        // The save state is read by the session controller.
        assertEquals(UnoCommand.REPORTED_STATES, read + UnoCommand.MODIFIED_STATUS)
    }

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
    fun `frozen counts come from the engine and ignore a missing value`() {
        var state = EditorLokEventReducer.applyUnoState(EditorUiState(), UnoCommand.CALC_FREEZE_PANES_COLUMN, "2 / 0")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CALC_FREEZE_PANES_ROW, "3 / 0")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CALC_FREEZE_PANES_ROW, "")
        assertTrue(state.calcState.isFrozenPanes)
        assertEquals(2, state.calcState.frozenColumnCount)
        assertEquals(3, state.calcState.frozenRowCount)

        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CALC_FREEZE_PANES_COLUMN, "0 / 0")
        state = EditorLokEventReducer.applyUnoState(state, UnoCommand.CALC_FREEZE_PANES_ROW, "0 / 0")
        assertFalse(state.calcState.isFrozenPanes)
    }

    @Test
    fun `events without a state change leave the state untouched`() {
        val state = EditorUiState()
        val reduced = EditorLokEventReducer.reduce(
            state,
            LokCallbackEvent.UnoCommandResult(sessionId, viewId, commandName = ".uno:Bold", success = true),
        )
        assertSame(state, reduced)
    }

    @Test
    fun `jsdialog routing isolates popups from modals, ignores notebookbar, and routes partial updates by id`() {
        val modalRoot = JsWidgetNode.Container(
            id = "m_root",
            enabled = true,
            visible = true,
            orientation = JsWidgetNode.Orientation.VERTICAL,
            children = listOf(JsWidgetNode.SpinField("spin_w", true, true, 1.0, 0.0, 100.0, 1.0, "pt")),
        )
        val modal = JsDialogPayload("10", JsDialogKind.MODAL_DIALOG, "Format", JsDialogActionType.FULL_UPDATE, modalRoot)
        val popupRoot = JsWidgetNode.Container(
            id = "p_root",
            enabled = true,
            visible = true,
            orientation = JsWidgetNode.Orientation.VERTICAL,
            children = listOf(JsWidgetNode.CheckOrSwitch("chk_all", true, true, "All", true)),
        )
        val popup = JsDialogPayload("20", JsDialogKind.POPUP, "AutoFilter", JsDialogActionType.FULL_UPDATE, popupRoot)
        val notebookbar = JsDialogPayload("30", JsDialogKind.NOTEBOOKBAR, "NB", JsDialogActionType.FULL_UPDATE, modalRoot)

        var state = EditorLokEventReducer.reduce(EditorUiState(), LokCallbackEvent.JsDialogUpdated(sessionId, viewId, modal))
        state = EditorLokEventReducer.reduce(state, LokCallbackEvent.JsDialogUpdated(sessionId, viewId, popup))
        state = EditorLokEventReducer.reduce(state, LokCallbackEvent.JsDialogUpdated(sessionId, viewId, notebookbar))

        assertEquals("10", state.activeModalJsDialog?.dialogId)
        assertEquals("20", state.activePopupJsDialog?.dialogId)
        assertNull(state.activeSidebarJsDialog)

        // Partial update without explicit popup jsontype still updates the popup slot by matching dialogId.
        val popupPartial = JsDialogPayload(
            dialogId = "20",
            kind = JsDialogKind.MODAL_DIALOG,
            title = null,
            actionType = JsDialogActionType.PARTIAL_CONTROL_UPDATE,
            rootWidget = JsWidgetNode.CheckOrSwitch("chk_all", true, true, "All", false),
        )
        state = EditorLokEventReducer.reduce(state, LokCallbackEvent.JsDialogUpdated(sessionId, viewId, popupPartial))
        val updatedChk = ((state.activePopupJsDialog?.rootWidget as JsWidgetNode.Container).children[0]) as JsWidgetNode.CheckOrSwitch
        assertFalse(updatedChk.checked)
        assertNotNull(state.activeModalJsDialog)

        // Closing popup does not close the underlying modal dialog.
        val closePopup = JsDialogPayload("20", JsDialogKind.POPUP, null, JsDialogActionType.CLOSE, null)
        state = EditorLokEventReducer.reduce(state, LokCallbackEvent.JsDialogUpdated(sessionId, viewId, closePopup))
        assertNull(state.activePopupJsDialog)
        assertEquals("10", state.activeModalJsDialog?.dialogId)
    }

    @Test
    fun `search highlights are not shown without a search bar`() {
        val event = LokCallbackEvent.SelectionChanged(sessionId, viewId, SelectionOverlayState(caretRect = rect, searchHighlightRects = listOf(rect)))
        val reduced = EditorLokEventReducer.reduce(EditorUiState(), event)
        assertEquals(SelectionOverlayState(caretRect = rect), reduced.selectionOverlay)
    }
}
