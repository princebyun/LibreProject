package com.libreproject.feature.editorshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CellTextEntryTest {

    @Test
    fun onlyInputThatLosesCharactersAsANumberIsText() {
        for (text in listOf("01012345678", "06236", "007", "1234567890123456", "+821012345678")) {
            assertTrue(text, CellTextEntry.isTextWhenComplete(text))
            assertTrue(text, CellTextEntry.isTextWhileTyping(text))
        }
        for (text in listOf("", "0", "0.05", "1200", "123456789012345", "+5", "-3", "09:30", "01/02", "=010", "010-1234", "'010")) {
            assertFalse(text, CellTextEntry.isTextWhenComplete(text))
            assertFalse(text, CellTextEntry.isTextWhileTyping(text))
        }
        assertTrue(CellTextEntry.isTextWhenComplete("09"))
        assertFalse("may become 09:30", CellTextEntry.isTextWhileTyping("09"))
    }

    @Test
    fun tracker_countsOnlyGrowingInputInTheSameCell() {
        fun run(entry: String, typed: Boolean, caret: Boolean, vararg texts: String): Int {
            val tracker = CellTypingTracker()
            tracker.needsTextFormat("A1", entry, isCaretVisible = false)
            if (typed) tracker.onTyped()
            return texts.count { tracker.needsTextFormat("A1", it, caret) }
        }
        assertEquals(1, run("", true, false, "0", "01", "010", "0101"))
        assertEquals("composition: only the caret tells", 1, run("", false, true, "0101234"))
        assertEquals("overwriting a cell", 1, run("5", true, true, "0", "01", "010"))
        assertEquals("callbacks were merged", 1, run("5", true, true, "010", "0101"))
        assertEquals("cleared and typed again", 2, run("", true, true, "010", "", "0", "010"))
        assertEquals("not typed", 0, run("", false, false, "010"))
        assertEquals("deleting", 0, run("0101a", true, true, "0101", "010"))
        assertEquals("another cell's text", 0, run("홍길동", true, true, "01012345678"))
    }
}
