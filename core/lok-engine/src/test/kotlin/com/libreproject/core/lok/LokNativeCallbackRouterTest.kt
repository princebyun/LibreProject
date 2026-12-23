package com.libreproject.core.lok

import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Test

class LokNativeCallbackRouterTest {

    private fun highlightsOf(family: DocumentFamily, currentPartIndex: Int): Int {
        val events = mutableListOf<LokCallbackEvent>()
        val record = LokSessionRecord(
            nativeHandle = 1L,
            workingFilePath = "document",
            family = family,
            sizeTwips = TwipRect.A4_PAGE,
            parts = emptyList(),
            currentPartIndex = currentPartIndex,
        )
        LokNativeCallbackRouter(events::add, nextInvalidation = { 1L }).route(
            sessionId = SessionId("s"),
            viewId = ViewId(0),
            record = record,
            callbackType = LokCallbackType.SEARCH_RESULT_SELECTION,
            payload = """{"searchResultSelection": [{"part": "0", "rectangles": "100, 40000, 500, 240"}]}""",
        )
        return (events.single() as LokCallbackEvent.SelectionChanged).overlay.searchHighlightRects.size
    }

    @Test
    fun searchResults_areMarkedOnEveryPageOfATextButOnlyOnTheirOwnSheet() {
        assertEquals(1, highlightsOf(DocumentFamily.WRITER, currentPartIndex = 2))
        assertEquals(1, highlightsOf(DocumentFamily.CALC, currentPartIndex = 0))
        assertEquals(0, highlightsOf(DocumentFamily.CALC, currentPartIndex = 2))
    }

    @Test
    fun statesNobodyReads_areDroppedOnArrival() {
        val events = mutableListOf<LokCallbackEvent>()
        val router = LokNativeCallbackRouter(events::add, nextInvalidation = { 1L })
        listOf(
            ".uno:Bold=true",
            ".uno:StatePageNumber=Page 1 of 3",
            ".uno:Cut=enabled",
            ".uno:Undo=Typing: 'a=b'",
            ".uno:ModifiedStatus=true",
            ".uno:Orientation=IsLandscape",
            """{"commandName":".uno:X","state":"a=b"}""",
            "=x",
        ).forEach { router.route(SessionId("s"), ViewId(0), record = null, LokCallbackType.STATE_CHANGED, it) }

        assertEquals(
            listOf(
                UnoCommand.BOLD to "true",
                UnoCommand.UNDO to "Typing: 'a=b'",
                UnoCommand.MODIFIED_STATUS to "true",
                UnoCommand.PAGE_ORIENTATION to "IsLandscape",
            ),
            events.map { it as LokCallbackEvent.UnoStateChanged }.map { it.command to it.rawStateValue },
        )
    }

    @Test
    fun contentControls_areReportedOncePerFieldAndOnlyWhenFilledByChoosing() {
        val events = mutableListOf<LokCallbackEvent>()
        val router = LokNativeCallbackRouter(events::add, nextInvalidation = { 1L })
        val record = LokSessionRecord(
            nativeHandle = 1L,
            workingFilePath = "form.docx",
            family = DocumentFamily.WRITER,
            sizeTwips = TwipRect.A4_PAGE,
            parts = emptyList(),
        )
        fun report(payload: String) =
            router.route(SessionId("s"), ViewId(0), record, LokCallbackType.CONTENT_CONTROL, payload)

        val status = """{"action":"show","rectangles":"1418, 1418, 900, 275","items":["승인","\"반려\"",""],"alias":"상태"}"""
        report(status)
        report(status)
        report("""{"action":"show","rectangles":"1418, 1800, 900, 275","date":"true"}""")
        // A text field or a check box.
        report("""{"action":"show","rectangles":"1418, 2200, 900, 275","alias":"이름"}""")
        report("""{"action":"hide"}""")
        report(status)
        report("""{"action":"change-picture"}""")
        report("not json")

        val choices = ContentControl(title = "상태", choices = listOf("승인", "\"반려\"", ""))
        assertEquals(
            listOf(choices, ContentControl(isDate = true), null, choices, null),
            events.map { (it as LokCallbackEvent.ContentControlChanged).control },
        )
        assertEquals(null, record.contentControl)
    }
}
