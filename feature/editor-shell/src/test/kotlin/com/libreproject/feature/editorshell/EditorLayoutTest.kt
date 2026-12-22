package com.libreproject.feature.editorshell

import androidx.compose.material3.windowsizeclass.WindowHeightSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.unit.dp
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
        assertNull(EditorLayout.readOnlyReason(session(readOnly = false, mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT), isOriginWritable = true))
        assertEquals(
            EditorLayout.ReadOnlyReason.PREVIEW_ENGINE,
            EditorLayout.readOnlyReason(session(readOnly = true, mode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE), isOriginWritable = true),
        )
        assertEquals(
            EditorLayout.ReadOnlyReason.ORIGIN_NOT_WRITABLE,
            EditorLayout.readOnlyReason(session(readOnly = true, mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT), isOriginWritable = false),
        )
        // The place would take a save; the document itself does not allow editing.
        assertEquals(
            EditorLayout.ReadOnlyReason.DOCUMENT_PROTECTED,
            EditorLayout.readOnlyReason(session(readOnly = true, mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT), isOriginWritable = true),
        )
    }

    @Test
    fun topBarActions_phoneKeepsSearchAndFourIcons() {
        val editable = EditorLayout.topBarActions(WindowWidthSizeClass.Compact, isReadOnly = false)
        assertEquals(
            listOf(
                EditorLayout.TopBarAction.MENU_SHEET,
                EditorLayout.TopBarAction.SEARCH,
                EditorLayout.TopBarAction.SAVE,
                EditorLayout.TopBarAction.INSPECTOR,
            ),
            editable,
        )
        // A read-only phone document cannot be saved in place: Save As takes the slot instead.
        val formula = EditorLayout.topBarActions(WindowWidthSizeClass.Compact, isReadOnly = false, canSearch = false)
        assertEquals(editable - EditorLayout.TopBarAction.SEARCH, formula)

        val readOnly = EditorLayout.topBarActions(WindowWidthSizeClass.Compact, isReadOnly = true)
        assertEquals(4, readOnly.size)
        assertTrue(EditorLayout.TopBarAction.SEARCH in readOnly)
        assertTrue(EditorLayout.TopBarAction.SAVE_AS in readOnly)
        assertFalse(EditorLayout.TopBarAction.SAVE in readOnly)
    }

    @Test
    fun topBarActions_mediumLeansOnTheMenuBarAndExpandedShowsEverything() {
        val medium = EditorLayout.topBarActions(WindowWidthSizeClass.Medium, isReadOnly = false)
        assertEquals(
            listOf(
                EditorLayout.TopBarAction.SEARCH,
                EditorLayout.TopBarAction.SAVE,
                EditorLayout.TopBarAction.INSPECTOR,
                EditorLayout.TopBarAction.MORE,
            ),
            medium,
        )
        assertFalse(EditorLayout.TopBarAction.ZOOM in medium)
        assertFalse(EditorLayout.TopBarAction.MENU_SHEET in medium)

        val expanded = EditorLayout.topBarActions(WindowWidthSizeClass.Expanded, isReadOnly = false)
        assertEquals(
            listOf(
                EditorLayout.TopBarAction.SEARCH,
                EditorLayout.TopBarAction.SAVE,
                EditorLayout.TopBarAction.SAVE_AS,
                EditorLayout.TopBarAction.ZOOM,
                EditorLayout.TopBarAction.INSPECTOR,
                EditorLayout.TopBarAction.MORE,
            ),
            expanded,
        )
        assertFalse(EditorLayout.TopBarAction.SAVE in EditorLayout.topBarActions(WindowWidthSizeClass.Expanded, true))
    }

    @Test
    fun chromeCondenses_whenKeyboardOrShortWindowLeavesLittleHeight() {
        // Tablet landscape without keyboard (~750dp usable) keeps the full chrome.
        assertFalse(EditorLayout.isChromeCondensed(750.dp))
        // Same tablet with the keyboard up (~400dp usable), or a landscape phone, condenses.
        assertTrue(EditorLayout.isChromeCondensed(400.dp))
        assertTrue(EditorLayout.isChromeCondensed(EditorLayout.CONDENSED_CHROME_MAX_HEIGHT - 1.dp))
        assertFalse(EditorLayout.isChromeCondensed(EditorLayout.CONDENSED_CHROME_MAX_HEIGHT))
    }

    @Test
    fun ribbonVisibility_followsUserToggleAndCondensedReveal() {
        assertTrue(EditorLayout.isRibbonVisible(condensed = false, collapsedByUser = false, revealedWhileCondensed = false))
        assertFalse(EditorLayout.isRibbonVisible(condensed = false, collapsedByUser = true, revealedWhileCondensed = true))
        // Condensed hides the ribbon even if the user never collapsed it, until revealed.
        assertFalse(EditorLayout.isRibbonVisible(condensed = true, collapsedByUser = false, revealedWhileCondensed = false))
        assertTrue(EditorLayout.isRibbonVisible(condensed = true, collapsedByUser = true, revealedWhileCondensed = true))
    }
}
