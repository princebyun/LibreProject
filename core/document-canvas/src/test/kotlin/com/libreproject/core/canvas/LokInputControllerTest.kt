package com.libreproject.core.canvas

import android.view.KeyCharacterMap
import android.view.KeyEvent
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LokInputControllerTest {

    @Test
    fun hangulCompositionSequence_preservesBatchimAndCommitsInStrictOrder() = runTest {
        val fakeLok = RecordingLokGateway()
        var editCount = 0
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
            onDocumentEdited = { editCount++ },
        )

        // Typing "한글 " via 2-beolsik Hangul IME
        assertTrue(controller.onSetComposingText("ㅎ"))
        assertTrue(controller.onSetComposingText("하"))
        assertTrue(controller.onSetComposingText("한"))
        assertTrue(controller.onCommitText("한"))
        assertTrue(controller.onSetComposingText("ㄱ"))
        assertTrue(controller.onSetComposingText("그"))
        assertTrue(controller.onSetComposingText("글"))
        assertTrue(controller.onCommitText("글 "))
        runCurrent()

        assertEquals(
            listOf(
                "EXT:COMPOSING:ㅎ",
                "EXT:COMPOSING:하",
                "EXT:COMPOSING:한",
                "EXT:COMMITTED:한",
                "EXT:COMPOSING:ㄱ",
                "EXT:COMPOSING:그",
                "EXT:COMPOSING:글",
                "EXT:COMPOSING:글 ",
                "EXT:COMMITTED:글 ",
            ),
            fakeLok.recordedEvents,
        )
        assertEquals("", controller.activeComposingText)
        assertEquals(2, editCount)
    }

    @Test
    fun enterDuringHangulComposition_commitsPendingSyllableBeforeReturnKey() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        controller.onSetComposingText("한")
        assertTrue(
            controller.onKeyEvent(
                androidKeyCode = KeyEvent.KEYCODE_ENTER,
                action = KeyEvent.ACTION_DOWN,
                unicodeChar = 10,
                isCtrlPressed = false,
                isShiftPressed = false,
                isAltPressed = false,
            ),
        )
        runCurrent()

        assertEquals(
            listOf(
                "EXT:COMPOSING:한",
                "EXT:COMMITTED:한",
                "KEY:PRESS:13:${LokVclKeyCodes.KEY_RETURN}",
                "KEY:RELEASE:13:${LokVclKeyCodes.KEY_RETURN}",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun commitTextWithEmbeddedNewline_commitsPrefixThenReturnThenSuffix() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        controller.onSetComposingText("가")
        controller.onCommitText("\n나")
        runCurrent()

        assertEquals(
            listOf(
                "EXT:COMPOSING:가",
                "EXT:COMMITTED:가",
                "KEY:PRESS:13:${LokVclKeyCodes.KEY_RETURN}",
                "KEY:RELEASE:13:${LokVclKeyCodes.KEY_RETURN}",
                "EXT:COMPOSING:나",
                "EXT:COMMITTED:나",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun clearingComposingTextToEmpty_cancelsPreeditCleanly() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        controller.onSetComposingText("ㅎ")
        controller.onSetComposingText("")
        runCurrent()

        assertEquals(
            listOf(
                "EXT:COMPOSING:ㅎ",
                "EXT:COMPOSING:",
                "EXT:COMMITTED:",
            ),
            fakeLok.recordedEvents,
        )
        assertEquals("", controller.activeComposingText)
    }

    @Test
    fun deleteSurroundingText_emitsExactBackspaceAndForwardDeletePairs() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        assertTrue(controller.onDeleteSurroundingText(beforeLength = 2, afterLength = 1))
        runCurrent()

        assertEquals(
            listOf(
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_BACKSPACE}",
                "KEY:RELEASE:0:${LokVclKeyCodes.KEY_BACKSPACE}",
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_BACKSPACE}",
                "KEY:RELEASE:0:${LokVclKeyCodes.KEY_BACKSPACE}",
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_DELETE}",
                "KEY:RELEASE:0:${LokVclKeyCodes.KEY_DELETE}",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun hardwareShortcutsAndSpecialKeys_dispatchExpectedUnoAndVclCodes() = runTest {
        val fakeLok = RecordingLokGateway()
        val shortcuts = mutableListOf<UnoCommand>()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.CALC },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
            onHardwareShortcut = { shortcuts += it },
        )

        // Ctrl+B, Ctrl+Z, Ctrl+Shift+Z, F2, Alt+Enter
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_B, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_Z, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_Z, KeyEvent.ACTION_DOWN, 0, true, true, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F2, KeyEvent.ACTION_DOWN, 0, false, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_ENTER, KeyEvent.ACTION_DOWN, 10, false, false, true))
        // Back button must never be intercepted by input controller
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_DOWN, 0, false, false, false))
        runCurrent()

        assertEquals(listOf(UnoCommand.BOLD, UnoCommand.UNDO, UnoCommand.REDO), shortcuts)
        val altEnterCode = LokVclKeyCodes.KEY_RETURN or LokVclKeyCodes.MOD_ALT
        assertEquals(
            listOf(
                "UNO:.uno:Bold",
                "UNO:.uno:Undo",
                "UNO:.uno:Redo",
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_F2}",
                "KEY:RELEASE:0:${LokVclKeyCodes.KEY_F2}",
                "KEY:PRESS:13:$altEnterCode",
                "KEY:RELEASE:13:$altEnterCode",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun readOnlyMode_blocksEditingButAllowsCopyAndNavigation() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { true },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        assertFalse(controller.onSetComposingText("한"))
        assertFalse(controller.onCommitText("글"))
        assertFalse(controller.onDeleteSurroundingText(1, 0))
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_B, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_C, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.ACTION_DOWN, 0, false, false, false))
        runCurrent()

        assertEquals(
            listOf(
                "UNO:.uno:Copy",
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_RIGHT}",
                "KEY:RELEASE:0:${LokVclKeyCodes.KEY_RIGHT}",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun close_flushesActiveHangulCompositionBeforeClosingChannel() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
        )

        controller.onSetComposingText("한")
        controller.close()
        runCurrent()

        assertEquals(
            listOf(
                "EXT:COMPOSING:한",
                "EXT:COMMITTED:한",
            ),
            fakeLok.recordedEvents,
        )
        assertEquals("", controller.activeComposingText)
    }

    @Test
    fun desktopShortcutsMilestone7_dispatchesCompleteBindingsAndHonorsReadOnly() = runTest {
        val fakeLok = RecordingLokGateway()
        val shortcuts = mutableListOf<UnoCommand>()
        var readOnly = false
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { readOnly },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
            onHardwareShortcut = { shortcuts += it },
        )

        // Shell-orchestrated & LOK desktop shortcuts
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_H, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_P, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_S, KeyEvent.ACTION_DOWN, 0, true, true, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_V, KeyEvent.ACTION_DOWN, 0, true, true, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_K, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_L, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_E, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_R, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_J, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_M, KeyEvent.ACTION_DOWN, 0, true, false, true))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_EQUALS, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_MINUS, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_0, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F5, KeyEvent.ACTION_DOWN, 0, false, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F11, KeyEvent.ACTION_DOWN, 0, false, false, false))
        runCurrent()

        assertEquals(
            listOf(
                UnoCommand.SEARCH_DIALOG,
                UnoCommand.EXECUTE_SEARCH,
                UnoCommand.PRINT_DEFAULT,
                UnoCommand.SAVE_AS,
                UnoCommand.PASTE_UNFORMATTED,
                UnoCommand.HYPERLINK_DIALOG,
                UnoCommand.LEFT_PARA,
                UnoCommand.CENTER_PARA,
                UnoCommand.RIGHT_PARA,
                UnoCommand.JUSTIFY_PARA,
                UnoCommand.INSERT_ANNOTATION,
                UnoCommand.ZOOM_IN,
                UnoCommand.ZOOM_OUT,
                UnoCommand.ZOOM_RESET,
                UnoCommand.IMPRESS_PRESENTATION,
                UnoCommand.DESIGNER_DIALOG,
            ),
            shortcuts,
        )
        // Only engine-backed commands hit LOK; shell-orchestrated commands (Find/Print/Zoom/Ctrl+K/F5/F11) do not double-fire
        assertEquals(
            listOf(
                "UNO:.uno:PasteUnformatted",
                "UNO:.uno:LeftPara",
                "UNO:.uno:CenterPara",
                "UNO:.uno:RightPara",
                "UNO:.uno:JustifyPara",
            ),
            fakeLok.recordedEvents,
        )

        // Read-only mode blocks mutating shortcuts while permitting Find, Print, Zoom, and F5
        readOnly = true
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_V, KeyEvent.ACTION_DOWN, 0, true, true, false))
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_M, KeyEvent.ACTION_DOWN, 0, true, false, true))
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_L, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_P, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_0, KeyEvent.ACTION_DOWN, 0, true, false, false))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_F5, KeyEvent.ACTION_DOWN, 0, false, false, false))
    }

    private fun newController(fakeLok: RecordingLokGateway, scope: kotlinx.coroutines.CoroutineScope) =
        LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = scope,
        )

    @Test
    fun canvasActionWhileComposing_commitsTheSyllableBeforeTheActionRuns() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newController(fakeLok, backgroundScope)
        val sequencer = CanvasInputSequencer(backgroundScope, controller)
        var imeRestarts = 0
        sequencer.onCompositionCommitted = { imeRestarts++ }

        controller.onSetComposingText("한")
        sequencer.submit { fakeLok.recordedEvents += "TAP" }
        sequencer.submit { fakeLok.recordedEvents += "DRAG" }

        // The composition is committed at once, but the tap waits until that commit reached the engine.
        assertEquals("", controller.activeComposingText)
        assertFalse("TAP" in fakeLok.recordedEvents)
        runCurrent()

        assertEquals(listOf("EXT:COMPOSING:한", "EXT:COMMITTED:한", "TAP", "DRAG"), fakeLok.recordedEvents)
        assertEquals(1, imeRestarts)
        assertTrue(controller.isIdle)
    }

    @Test
    fun canvasActionWaitsForCommittedTextStillQueued() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newController(fakeLok, backgroundScope)
        val sequencer = CanvasInputSequencer(backgroundScope, controller)
        var imeRestarts = 0
        sequencer.onCompositionCommitted = { imeRestarts++ }

        controller.onCommitText("가")
        sequencer.submit { fakeLok.recordedEvents += "TAP" }
        runCurrent()

        assertEquals(listOf("EXT:COMPOSING:가", "EXT:COMMITTED:가", "TAP"), fakeLok.recordedEvents)
        assertEquals(0, imeRestarts)
    }

    @Test
    fun canvasActionWithNothingPending_runsImmediately() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newController(fakeLok, backgroundScope)
        val sequencer = CanvasInputSequencer(backgroundScope, controller)
        var ran = false

        sequencer.submit { ran = true }

        assertTrue(ran)
        assertTrue(fakeLok.recordedEvents.isEmpty())
    }

    /**
     * `KeyCharacterMap.getDeadChar` for the circumflex as older Android has it: only real compositions
     * (ˆe → ê, ˆE → Ê), 0 for everything else, space included.
     */
    private val circumflexCombiner: (Int, Int) -> Int = { accent, c ->
        when {
            accent == ANDROID_CIRCUMFLEX && c == 'e'.code -> 'ê'.code
            accent == ANDROID_CIRCUMFLEX && c == 'E'.code -> 'Ê'.code
            else -> 0
        }
    }

    private fun newDeadKeyController(fakeLok: RecordingLokGateway, scope: kotlinx.coroutines.CoroutineScope) =
        LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = scope,
            deadCharCombiner = circumflexCombiner,
        )

    private fun LokInputController.down(
        keyCode: Int,
        unicodeChar: Int,
        shift: Boolean = false,
        alt: Boolean = false,
        altSelectsCharacter: Boolean = false,
    ): Boolean = onKeyEvent(keyCode, KeyEvent.ACTION_DOWN, unicodeChar, false, shift, alt, altSelectsCharacter)

    /** What `KeyEvent.getUnicodeChar()` gives for these dead keys: the accent Android maps U+0302/U+0301 to. */
    private val deadCircumflex = KeyCharacterMap.COMBINING_ACCENT or ANDROID_CIRCUMFLEX
    private val deadAcute = KeyCharacterMap.COMBINING_ACCENT or '´'.code

    @Test
    fun deadKey_combinesWithTheNextLetterInsteadOfCrashing() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        // The dead key's unicodeChar is negative (COMBINING_ACCENT is the sign bit): it used to reach
        // Character.toChars and throw.
        assertTrue(deadCircumflex < 0)
        assertTrue(controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex))
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_GRAVE, KeyEvent.ACTION_UP, deadCircumflex, false, false, false))
        runCurrent()
        assertTrue(fakeLok.recordedEvents.isEmpty())

        // Shift is held for the capital: the modifier press leaves the accent waiting.
        assertFalse(controller.down(KeyEvent.KEYCODE_SHIFT_LEFT, 0, shift = true))
        assertTrue(controller.down(KeyEvent.KEYCODE_E, 'E'.code, shift = true))
        assertTrue(controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex))
        assertTrue(controller.down(KeyEvent.KEYCODE_E, 'e'.code))
        runCurrent()

        assertEquals(
            listOf("EXT:COMPOSING:Ê", "EXT:COMMITTED:Ê", "EXT:COMPOSING:ê", "EXT:COMMITTED:ê"),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun deadKey_onItsOwnTypesTheAsciiCaretNotAndroidsModifierLetter() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        // Space after it, twice in a row, and before a digit it does not combine with (=2^3 in Calc):
        // each types ASCII ^ (U+005E), never ˆ (U+02C6), which a formula would not read as a power.
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_SPACE, ' '.code)
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_3, '3'.code)
        runCurrent()

        val caret = '^'.code
        assertEquals(
            listOf(
                "KEY:PRESS:$caret:0", "KEY:RELEASE:$caret:0",
                "KEY:PRESS:$caret:0", "KEY:RELEASE:$caret:0",
                "KEY:PRESS:$caret:0", "KEY:RELEASE:$caret:0",
                "KEY:PRESS:${'3'.code}:0", "KEY:RELEASE:${'3'.code}:0",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun deadKey_followedByAnotherDeadKeyTypesTheFirstAndWaitsWithTheSecond() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_EQUALS, deadAcute)
        runCurrent()
        assertEquals(listOf("KEY:PRESS:${'^'.code}:0", "KEY:RELEASE:${'^'.code}:0"), fakeLok.recordedEvents)

        controller.down(KeyEvent.KEYCODE_SPACE, ' '.code)
        runCurrent()
        assertEquals(listOf("EXT:COMPOSING:´", "EXT:COMMITTED:´"), fakeLok.recordedEvents.drop(2))
    }

    @Test
    fun deadKey_isDroppedByBackspaceAndByNonCharacterKeys() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        assertTrue(controller.down(KeyEvent.KEYCODE_DEL, 0))
        controller.down(KeyEvent.KEYCODE_E, 'e'.code)
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.down(KeyEvent.KEYCODE_DPAD_LEFT, 0)
        controller.down(KeyEvent.KEYCODE_E, 'e'.code)
        runCurrent()

        val e = 'e'.code
        assertEquals(
            listOf(
                "KEY:PRESS:$e:0", "KEY:RELEASE:$e:0",
                "KEY:PRESS:0:${LokVclKeyCodes.KEY_LEFT}", "KEY:RELEASE:0:${LokVclKeyCodes.KEY_LEFT}",
                "KEY:PRESS:$e:0", "KEY:RELEASE:$e:0",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun deadKey_isForgottenWhenSoftKeyboardTextOrAFocusLossComesFirst() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.onCommitText("x") // the soft keyboard typed in between
        controller.down(KeyEvent.KEYCODE_E, 'e'.code)
        controller.down(KeyEvent.KEYCODE_GRAVE, deadCircumflex)
        controller.dropPendingDeadKey() // the canvas lost focus (e.g. to the Find bar)
        controller.down(KeyEvent.KEYCODE_E, 'e'.code)
        runCurrent()

        val e = 'e'.code
        assertEquals(
            listOf(
                "EXT:COMPOSING:x", "EXT:COMMITTED:x",
                "KEY:PRESS:$e:0", "KEY:RELEASE:$e:0",
                "KEY:PRESS:$e:0", "KEY:RELEASE:$e:0",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun altSelectsCharacter_onlyWhenAltGivesTheKeyAnotherCharacter() {
        // German AltGr+Q: @ with Alt, q without.
        assertTrue(altSelectsCharacter(isAltPressed = true, isCtrlPressed = false, unicodeChar = '@'.code, unicodeCharWithoutAlt = 'q'.code))
        // Alt plus a key the layout maps nothing to: Android reports 0, so Alt stays a modifier.
        assertFalse(altSelectsCharacter(isAltPressed = true, isCtrlPressed = false, unicodeChar = 0, unicodeCharWithoutAlt = 'a'.code))
        assertFalse(altSelectsCharacter(isAltPressed = true, isCtrlPressed = false, unicodeChar = 'a'.code, unicodeCharWithoutAlt = 'a'.code))
        // Ctrl+Alt is a shortcut chord (Ctrl+Alt+M), and no Alt means nothing to decide.
        assertFalse(altSelectsCharacter(isAltPressed = true, isCtrlPressed = true, unicodeChar = '@'.code, unicodeCharWithoutAlt = 'q'.code))
        assertFalse(altSelectsCharacter(isAltPressed = false, isCtrlPressed = false, unicodeChar = 'q'.code, unicodeCharWithoutAlt = 'q'.code))
    }

    @Test
    fun altGrCharacters_areTypedWhilePlainAltIsLeftAlone() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = newDeadKeyController(fakeLok, backgroundScope)

        // German AltGr+Q = @, AltGr+E = €.
        assertTrue(controller.down(KeyEvent.KEYCODE_Q, '@'.code, alt = true, altSelectsCharacter = true))
        assertTrue(controller.down(KeyEvent.KEYCODE_E, '€'.code, alt = true, altSelectsCharacter = true))
        assertTrue(
            controller.onKeyEvent(KeyEvent.KEYCODE_E, KeyEvent.ACTION_UP, '€'.code, false, false, true, true),
        )
        // Alt that does not change the key's character stays a modifier for the system.
        assertFalse(controller.down(KeyEvent.KEYCODE_A, 'a'.code, alt = true))
        assertFalse(controller.onKeyEvent(KeyEvent.KEYCODE_A, KeyEvent.ACTION_UP, 'a'.code, false, false, true))
        runCurrent()

        assertEquals(
            listOf(
                "KEY:PRESS:${'@'.code}:0", "KEY:RELEASE:${'@'.code}:0",
                "EXT:COMPOSING:€", "EXT:COMMITTED:€",
            ),
            fakeLok.recordedEvents,
        )
    }

    @Test
    fun awaitDrained_returnsAtOnceAfterClose() = runTest {
        val controller = newController(RecordingLokGateway(), backgroundScope)
        controller.close()
        controller.awaitDrained()
        assertTrue(controller.isIdle)
    }

    private companion object {
        /** `KeyCharacterMap`'s ACCENT_CIRCUMFLEX: ˆ MODIFIER LETTER CIRCUMFLEX ACCENT. */
        const val ANDROID_CIRCUMFLEX = 0x02C6
    }

    @Test
    fun saveShortcutHelpAndComment_areLeftToTheAppAndDoNotMarkAnEdit() = runTest {
        val fakeLok = RecordingLokGateway()
        val shortcuts = mutableListOf<UnoCommand>()
        var editCount = 0
        val controller = shortcutController(fakeLok, shortcuts, onEdited = { editCount++ })

        assertTrue(controller.press(KeyEvent.KEYCODE_S, ctrl = true))
        assertTrue(controller.press(KeyEvent.KEYCODE_SLASH, ctrl = true))
        assertTrue(controller.press(KeyEvent.KEYCODE_M, ctrl = true, alt = true))
        runCurrent()

        assertEquals(listOf(UnoCommand.SAVE, UnoCommand.HELP_INDEX, UnoCommand.INSERT_ANNOTATION), shortcuts)
        assertEquals(emptyList<String>(), fakeLok.recordedEvents)
        assertEquals(0, editCount)
    }

    @Test
    fun everyListedShortcut_isHandledAndTellsTheTruthAboutReadOnlyDocuments() = runTest {
        var readOnly = false
        val controller = shortcutController(RecordingLokGateway(), mutableListOf(), isReadOnly = { readOnly })
        fun CanvasShortcut.isHandled() = controller.press(keyCode, ctrl, shift, alt)

        assertEquals(emptyList<CanvasShortcut>(), CanvasShortcut.entries.filterNot { it.isHandled() })
        readOnly = true
        assertEquals(
            // Ctrl+H is accepted there, but only finds.
            CanvasShortcut.entries.filter { it.worksReadOnly } + CanvasShortcut.REPLACE,
            CanvasShortcut.entries.filter { it.isHandled() }.sortedBy { it == CanvasShortcut.REPLACE },
        )
    }

    @Test
    fun everyMappedCtrlShortcut_isListed() {
        val listed = CanvasShortcut.entries.filter { it.ctrl && !it.alt }
            .mapNotNullTo(HashSet()) { LokKeyMapping.mapCtrlShortcut(it.keyCode, it.shift) }
        val mapped = (0..400).flatMap { keyCode ->
            listOfNotNull(
                LokKeyMapping.mapCtrlShortcut(keyCode, isShiftPressed = false),
                LokKeyMapping.mapCtrlShortcut(keyCode, isShiftPressed = true),
            )
        }.toSet()
        assertEquals(mapped, listed)
    }

    @Test
    fun backspaceInCalc_clearsTheSelectedCellAndDeletesACharacterInAnEditedOne() = runTest {
        val fakeLok = RecordingLokGateway()
        val controller = shortcutController(fakeLok, mutableListOf(), family = DocumentFamily.CALC)
        fun keysOf(input: () -> Unit): List<String> {
            fakeLok.recordedEvents.clear()
            input()
            runCurrent()
            return fakeLok.recordedEvents.filter { it.startsWith("KEY:PRESS:0:") }.map { it.substringAfterLast(':') }
        }
        val clears = listOf("${LokVclKeyCodes.KEY_DELETE}")
        val deletesCharacter = listOf("${LokVclKeyCodes.KEY_BACKSPACE or LokVclKeyCodes.MOD_SHIFT}")

        // Never the plain key: on a cell the engine opens a dialog it has no layout for.
        assertEquals(clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })
        assertEquals("soft keyboard", clears, keysOf { controller.onDeleteSurroundingText(1, 0) })

        // The engine has not reported the edit yet.
        assertEquals(
            deletesCharacter,
            keysOf {
                controller.onKeyEvent(KeyEvent.KEYCODE_A, KeyEvent.ACTION_DOWN, 'a'.code, false, false, false)
                controller.press(KeyEvent.KEYCODE_DEL)
            },
        )
        controller.onTextCursorVisibilityChanged(true)
        assertEquals(deletesCharacter, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })
        assertEquals("soft keyboard", deletesCharacter, keysOf { controller.onDeleteSurroundingText(1, 0) })
        controller.onTextCursorVisibilityChanged(false)
        assertEquals(clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })

        controller.onCommitText("가")
        controller.press(KeyEvent.KEYCODE_ENTER)
        assertEquals("after Enter", clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })
        controller.onTextCursorVisibilityChanged(false)

        // A protected cell takes the letter without an edit, so no report ever comes.
        controller.onCommitText("가")
        controller.onCanvasPress()
        assertEquals("on the cell pressed next", clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })

        // The end of one edit is reported after the next cell was typed into.
        controller.onCommitText("가")
        controller.onTextCursorVisibilityChanged(true)
        controller.press(KeyEvent.KEYCODE_ENTER)
        controller.onCommitText("나")
        controller.onTextCursorVisibilityChanged(false)
        assertEquals("the late report", deletesCharacter, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })
        controller.onTextCursorVisibilityChanged(true)
        controller.onTextCursorVisibilityChanged(false)
        assertEquals("the edit is over", clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })

        // An arrow that only moved within the text, before another sheet was chosen.
        controller.onTextCursorVisibilityChanged(true)
        controller.press(KeyEvent.KEYCODE_DPAD_LEFT)
        controller.onCommitText("다")
        val bridge = CanvasInputBridge().apply { attach(CanvasInputSequencer(backgroundScope, controller)) {} }
        bridge.runAfterComposition { }
        runCurrent()
        assertEquals("still in the text", deletesCharacter, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })
        controller.onTextCursorVisibilityChanged(false)
        assertEquals("on the other sheet", clears, keysOf { controller.press(KeyEvent.KEYCODE_DEL) })

        assertEquals(
            "with Ctrl it goes to the current cell",
            listOf("${LokVclKeyCodes.KEY_BACKSPACE or LokVclKeyCodes.MOD_CTRL}"),
            keysOf { controller.press(KeyEvent.KEYCODE_DEL, ctrl = true) },
        )
    }

    @Test
    fun keysTheEngineAnswersWithADialog_areNotPassedOn() = runTest {
        fun TestScope.sent(family: DocumentFamily, keyCode: Int, ctrl: Boolean = false, shift: Boolean = false, alt: Boolean = false): Boolean {
            val fakeLok = RecordingLokGateway()
            assertTrue(shortcutController(fakeLok, mutableListOf(), family = family).press(keyCode, ctrl, shift, alt))
            runCurrent()
            return fakeLok.recordedEvents.isNotEmpty()
        }

        assertFalse(sent(DocumentFamily.WRITER, KeyEvent.KEYCODE_F2))
        assertFalse(sent(DocumentFamily.WRITER, KeyEvent.KEYCODE_F2, ctrl = true))
        assertFalse(sent(DocumentFamily.CALC, KeyEvent.KEYCODE_F2, ctrl = true))
        assertFalse(sent(DocumentFamily.CALC, KeyEvent.KEYCODE_DPAD_DOWN, alt = true))
        assertFalse(sent(DocumentFamily.IMPRESS, KeyEvent.KEYCODE_ESCAPE, shift = true))

        assertTrue(sent(DocumentFamily.CALC, KeyEvent.KEYCODE_F2))
        assertTrue(sent(DocumentFamily.IMPRESS, KeyEvent.KEYCODE_F2))
        assertTrue(sent(DocumentFamily.CALC, KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(sent(DocumentFamily.CALC, KeyEvent.KEYCODE_DPAD_DOWN, ctrl = true))
        assertTrue(sent(DocumentFamily.WRITER, KeyEvent.KEYCODE_ESCAPE))
    }

    private fun TestScope.shortcutController(
        gateway: LokEngineGateway,
        shortcuts: MutableList<UnoCommand>,
        isReadOnly: () -> Boolean = { false },
        family: DocumentFamily = DocumentFamily.WRITER,
        onEdited: () -> Unit = {},
    ) = LokInputController(
        sessionIdProvider = { SessionId("doc-1") },
        viewIdProvider = { ViewId(0) },
        isReadOnlyProvider = isReadOnly,
        familyProvider = { family },
        lokEngineGateway = gateway,
        scope = backgroundScope,
        onHardwareShortcut = { shortcuts += it },
        onDocumentEdited = onEdited,
    )

    private fun LokInputController.press(
        keyCode: Int,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
    ) = onKeyEvent(keyCode, KeyEvent.ACTION_DOWN, 0, ctrl, shift, alt)

    private class RecordingLokGateway : LokEngineGateway {
        val recordedEvents = mutableListOf<String>()
        override val events: Flow<LokCallbackEvent> = emptyFlow()

        override suspend fun openSession(
            sessionId: SessionId,
            workingFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> = Result.failure(UnsupportedOperationException())

        override suspend fun closeSession(sessionId: SessionId) = Unit
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = Result.success(Unit)
        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>) = Unit

        override suspend fun postUnoCommand(
            sessionId: SessionId,
            viewId: ViewId,
            command: UnoCommand,
            args: Map<String, UnoArgValue>,
            notifyWhenFinished: Boolean,
        ) {
            recordedEvents += "UNO:${command.command}"
        }

        override suspend fun postTouchEvent(
            sessionId: SessionId,
            viewId: ViewId,
            action: LokEngineGateway.TouchAction,
            xTwip: Twip,
            yTwip: Twip,
            clickCount: Int,
            modifiers: Int,
        ) = Unit

        override suspend fun postImeExtTextInput(
            sessionId: SessionId,
            viewId: ViewId,
            phase: LokEngineGateway.ImeCompositionPhase,
            text: String,
        ) {
            recordedEvents += "EXT:${phase.name}:$text"
            onEvent("EXT:${phase.name}:$text")
        }

        var onEvent: (String) -> Unit = {}

        override suspend fun postKeyEvent(
            sessionId: SessionId,
            viewId: ViewId,
            type: LokEngineGateway.KeyAction,
            charCode: Int,
            keyCode: Int,
        ) {
            recordedEvents += "KEY:${type.name}:$charCode:$keyCode"
        }

        override suspend fun sendJsDialogAction(
            sessionId: SessionId,
            viewId: ViewId,
            dialogId: String,
            widgetId: String,
            action: String,
            data: String?,
            widgetType: String,
        ) = Unit

        override suspend fun saveWorkingCopy(
            sessionId: SessionId,
            exportFormatFilter: String?,
            targetPath: String?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun trimNativeMemory(level: Int) = Unit
    }

    @Test
    fun ctrlS_runsAfterPreviouslyTypedTextInQueueOrder() = runTest {
        val timeline = mutableListOf<String>()
        val fakeLok = RecordingLokGateway().apply { onEvent = { timeline += it } }
        val controller = LokInputController(
            sessionIdProvider = { SessionId("doc-1") },
            viewIdProvider = { ViewId(0) },
            isReadOnlyProvider = { false },
            familyProvider = { DocumentFamily.WRITER },
            lokEngineGateway = fakeLok,
            scope = backgroundScope,
            onHardwareShortcut = { timeline += "SHORTCUT:${it.command}" },
        )

        controller.onSetComposingText("끝")
        assertTrue(controller.onKeyEvent(KeyEvent.KEYCODE_S, KeyEvent.ACTION_DOWN, 0, true, false, false))
        runCurrent()

        val commitIdx = timeline.indexOf("EXT:COMMITTED:끝")
        val saveIdx = timeline.indexOf("SHORTCUT:.uno:Save")
        assertTrue("Expected Ctrl+S after committed text, timeline=$timeline", commitIdx in 0 until saveIdx)
    }
}
