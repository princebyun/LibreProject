package com.libreproject.core.jsdialog

import org.junit.Assert.assertFalse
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
}
