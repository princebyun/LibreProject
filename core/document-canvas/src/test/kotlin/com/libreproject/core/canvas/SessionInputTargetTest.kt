package com.libreproject.core.canvas

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionInputTargetTest {

    @Test
    fun inputStaysWithItsOwnDocumentAfterTheCanvasMovedOn() {
        val original = session("old", viewId = 0, readOnly = false)
        var shown = original
        val target = SessionInputTarget(original) { shown }
        assertTrue(target.isCurrent)
        assertFalse(target.isReadOnly)

        // Same document, updated state (a new view after reload of the engine view, read-only toggled).
        shown = original.copy(primaryViewId = ViewId(3), isReadOnly = true)
        assertEquals(ViewId(3), target.viewId)
        assertTrue(target.isReadOnly)

        // Save As: the canvas now shows another document.
        shown = session("new", viewId = 7, readOnly = false)
        assertEquals(SessionId("old"), target.sessionId)
        assertEquals(ViewId(0), target.viewId)
        assertFalse(target.isCurrent)
        assertTrue("leftover input must not edit the new document", target.isReadOnly)
    }

    private fun session(id: String, viewId: Int, readOnly: Boolean) = DocumentSession(
        sessionId = SessionId(id),
        originUri = DocumentUri("content://test/$id"),
        workingFilePath = "/tmp/$id.odt",
        displayName = "$id.odt",
        mimeType = "application/vnd.oasis.opendocument.text",
        family = DocumentFamily.WRITER,
        pageOrPartCount = 1,
        currentPartIndex = 0,
        parts = emptyList(),
        documentSizeTwips = TwipRect.EMPTY,
        isReadOnly = readOnly,
        isModified = false,
        primaryViewId = ViewId(viewId),
        signatureState = SignatureState.NONE,
    )
}
