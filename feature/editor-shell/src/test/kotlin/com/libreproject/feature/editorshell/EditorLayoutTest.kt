package com.libreproject.feature.editorshell

import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorLayoutTest {

    @Test
    fun landscapePhone_getsTheMediumLayoutAndASideBySidePresenter() {
        val width = WindowWidthSizeClass.Expanded
        val height = WindowHeightSizeClass.Compact
        assertEquals(WindowWidthSizeClass.Medium, EditorLayout.effectiveWidthClass(width, height))
        assertTrue(EditorLayout.presenterSideBySide(WindowWidthSizeClass.Medium, height))
    }

    @Test
    fun portraitPhoneAndTablet_keepTheirLayouts() {
        assertEquals(
            WindowWidthSizeClass.Compact,
            EditorLayout.effectiveWidthClass(WindowWidthSizeClass.Compact, WindowHeightSizeClass.Expanded),
        )
        assertEquals(
            WindowWidthSizeClass.Expanded,
            EditorLayout.effectiveWidthClass(WindowWidthSizeClass.Expanded, WindowHeightSizeClass.Medium),
        )
        assertFalse(EditorLayout.presenterSideBySide(WindowWidthSizeClass.Compact, WindowHeightSizeClass.Expanded))
        assertTrue(EditorLayout.presenterSideBySide(WindowWidthSizeClass.Expanded, WindowHeightSizeClass.Medium))
    }

    private fun session(readOnly: Boolean, mode: EngineRuntimeMode) = DocumentSession(
        sessionId = SessionId("s"),
        primaryViewId = ViewId(0),
        originUri = DocumentUri("file:///doc.odt"),
        workingFilePath = "/tmp/doc.odt",
        displayName = "doc.odt",
        mimeType = "application/vnd.oasis.opendocument.text",
        family = DocumentFamily.WRITER,
        pageOrPartCount = 1,
        currentPartIndex = 0,
        parts = listOf(DocumentPart(0, "Page 1", "h0")),
        documentSizeTwips = TwipRect.A4_PAGE,
        isReadOnly = readOnly,
        isModified = false,
        signatureState = SignatureState.NONE,
        runtimeMode = mode,
    )

    @Test
    fun readOnlyReason_namesWhyTheDocumentCannotBeEdited() {
        assertNull(EditorLayout.readOnlyReason(session(readOnly = false, mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT)))
        assertEquals(
            EditorLayout.ReadOnlyReason.PREVIEW_ENGINE,
            EditorLayout.readOnlyReason(session(readOnly = true, mode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE)),
        )
        assertEquals(
            EditorLayout.ReadOnlyReason.ORIGIN_NOT_WRITABLE,
            EditorLayout.readOnlyReason(session(readOnly = true, mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT)),
        )
    }
}
