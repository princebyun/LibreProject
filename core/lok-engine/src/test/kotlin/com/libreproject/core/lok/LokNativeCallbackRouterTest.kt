package com.libreproject.core.lok

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TwipRect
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
        LokNativeCallbackRouter(events::add).route(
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
}
