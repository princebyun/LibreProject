package com.libreproject.core.canvas

import android.hardware.HardwareBuffer
import android.view.KeyEvent
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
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
        // Only engine-backed commands hit LOK; shell-orchestrated commands (Find/Print/Zoom/F5/F11) do not double-fire
        assertEquals(
            listOf(
                "UNO:.uno:PasteUnformatted",
                "UNO:.uno:HyperlinkDialog",
                "UNO:.uno:LeftPara",
                "UNO:.uno:CenterPara",
                "UNO:.uno:RightPara",
                "UNO:.uno:JustifyPara",
                "UNO:.uno:InsertAnnotation",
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

    @Test
    fun awaitDrained_returnsAtOnceAfterClose() = runTest {
        val controller = newController(RecordingLokGateway(), backgroundScope)
        controller.close()
        controller.awaitDrained()
        assertTrue(controller.isIdle)
    }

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

        override suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId> = Result.success(ViewId(1))
        override suspend fun closeView(sessionId: SessionId, viewId: ViewId) = Unit
        override suspend fun closeSession(sessionId: SessionId) = Unit
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = Result.success(Unit)
        override suspend fun renderTileToHardwareBuffer(
            sessionId: SessionId,
            key: TileKey,
            buffer: HardwareBuffer,
            isSpeculativePrefetch: Boolean,
        ): Result<Unit> = Result.success(Unit)

        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect) = Unit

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
        }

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
        ) = Unit

        override suspend fun saveWorkingCopy(
            sessionId: SessionId,
            exportFormatFilter: String?,
            targetPath: String?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun trimNativeMemory(level: Int) = Unit
    }
}
