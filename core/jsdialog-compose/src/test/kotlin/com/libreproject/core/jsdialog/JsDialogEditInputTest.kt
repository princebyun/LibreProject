package com.libreproject.core.jsdialog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JsDialogEditInputTest {

    @Test
    fun lateEngineEchoNeverOverwritesTextTheUserIsTyping() {
        // Typed "ab"; the engine's echo of the earlier "a" arrives afterwards.
        assertFalse(shouldAdoptRemoteEditText(localText = "ab", remoteText = "a", isFocused = true))
    }

    @Test
    fun engineValueIsShownOnceTheFieldIsLeft() {
        assertTrue(shouldAdoptRemoteEditText(localText = "ab", remoteText = "AB", isFocused = false))
    }

    @Test
    fun identicalTextIsNeverReplaced() {
        assertFalse(shouldAdoptRemoteEditText(localText = "same", remoteText = "same", isFocused = false))
    }

    @Test
    fun spinFieldCommit_clampsValidInputAndSkipsUnchangedOrInvalidDrafts() {
        // Typing "24" with min=6, max=72 commits 24 cleanly on blur/Done.
        val valid = commitSpinFieldDraft(rawText = "24", currentValue = 12.0, min = 6.0, max = 72.0)
        assertEquals("24", valid.displayText)
        assertEquals("24", valid.dispatchValue)

        // Out-of-range value clamps to min/max only on commit.
        val clampedLow = commitSpinFieldDraft(rawText = "2", currentValue = 12.0, min = 6.0, max = 72.0)
        assertEquals("6", clampedLow.displayText)
        assertEquals("6", clampedLow.dispatchValue)

        // Unchanged value does not emit a redundant change event.
        val unchanged = commitSpinFieldDraft(rawText = "12.0", currentValue = 12.0, min = 6.0, max = 72.0)
        assertEquals("12", unchanged.displayText)
        assertNull(unchanged.dispatchValue)

        // Blank or non-numeric draft reverts to the current value without dispatching.
        val invalid = commitSpinFieldDraft(rawText = "abc", currentValue = 12.0, min = 6.0, max = 72.0)
        assertEquals("12", invalid.displayText)
        assertNull(invalid.dispatchValue)
    }
}
