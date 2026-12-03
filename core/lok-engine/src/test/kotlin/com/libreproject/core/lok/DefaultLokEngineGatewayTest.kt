package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DefaultLokEngineGatewayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = LokCommandDispatcher()

    @After
    fun tearDown() {
        dispatcher.shutdown()
    }

    @Test
    fun openSessionAndSelectPart_emitsEventsAndUpdatesActivePart() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val csv = tempFolder.newFile("data.csv").apply {
            writeText("Name,Score\nAlice,95\nBob,88")
        }

        gateway.events.test {
            val session = gateway.openSession(
                sessionId = SessionId("sess-1"),
                workingFilePath = csv.absolutePath,
                displayName = "data.csv",
                mimeType = "text/csv",
                originUriRaw = csv.toURI().toString(),
            ).getOrThrow()

            assertEquals(EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE, session.runtimeMode)
            assertEquals(1, session.pageOrPartCount)

            val ctxEvent = awaitItem()
            assertTrue(ctxEvent is LokCallbackEvent.ContextChanged)

            val switchRes = gateway.selectPart(SessionId("sess-1"), 0)
            assertTrue(switchRes.isSuccess)
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.closeSession(SessionId("sess-1"))
            assertEquals(1, fakeBackend.closedHandles.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun nativeCursorAndSelectionCallbacks_emitAccumulatedSelectionChangedEvents() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val doc = tempFolder.newFile("note.txt").apply {
            writeText("Hello Hangul")
        }

        gateway.events.test {
            gateway.openSession(
                sessionId = SessionId("sess-sel"),
                workingFilePath = doc.absolutePath,
                displayName = "note.txt",
                mimeType = "text/plain",
                originUriRaw = doc.toURI().toString(),
            ).getOrThrow()

            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            fakeBackend.emitNativeCallback("sess-sel", 0, LokSelectionCallbackParser.CALLBACK_CURSOR_VISIBLE, "true")
            val visEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertTrue(visEvent.overlay.isCaretVisible)

            fakeBackend.emitNativeCallback(
                "sess-sel",
                0,
                LokSelectionCallbackParser.CALLBACK_INVALIDATE_VISIBLE_CURSOR,
                """{"rectangle":"1440, 1440, 0, 280"}""",
            )
            val caretEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertTrue(caretEvent.overlay.isCaretVisible)
            assertEquals(1440L, caretEvent.overlay.caretRect?.x?.value)

            fakeBackend.emitNativeCallback(
                "sess-sel",
                0,
                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION,
                "1440, 1440, 2200, 280",
            )
            val selEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertEquals(1, selEvent.overlay.textSelectionRects.size)

            fakeBackend.emitNativeCallback(
                "sess-sel",
                0,
                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_START,
                "1440, 1440, 0, 280",
            )
            val startEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertEquals(1440L, startEvent.overlay.handleStart?.x?.value)

            fakeBackend.emitNativeCallback(
                "sess-sel",
                0,
                LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION_END,
                "3640, 1440, 0, 280",
            )
            val endEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertEquals(3640L, endEvent.overlay.handleEnd?.x?.value)

            // Switching part clears active selection overlay
            gateway.selectPart(SessionId("sess-sel"), 0)
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)
            val clearedEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            assertTrue(clearedEvent.overlay.textSelectionRects.isEmpty())
            assertEquals(null, clearedEvent.overlay.caretRect)

            gateway.closeSession(SessionId("sess-sel"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun nativeJsDialogCommentAndSearchNotFoundCallbacks_emitTypedEvents() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val doc = tempFolder.newFile("review.txt").apply { writeText("Review paragraph") }

        gateway.events.test {
            gateway.openSession(
                sessionId = SessionId("sess-m3"),
                workingFilePath = doc.absolutePath,
                displayName = "review.txt",
                mimeType = "text/plain",
                originUriRaw = doc.toURI().toString(),
            ).getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            // LOK_CALLBACK_JSDIALOG (50)
            fakeBackend.emitNativeCallback(
                "sess-m3",
                0,
                50,
                """{"id":"77","jsontype":"dialog","title":"Paragraph","type":"container","children":[]}""",
            )
            val dlgEvent = awaitItem() as LokCallbackEvent.JsDialogUpdated
            assertEquals("77", dlgEvent.payload.dialogId)
            assertEquals("Paragraph", dlgEvent.payload.title)

            // LOK_CALLBACK_COMMENT (30) Add -> Modify(resolve) -> Remove
            fakeBackend.emitNativeCallback(
                "sess-m3",
                0,
                SessionCommentStore.CALLBACK_COMMENT,
                """{"comment":{"action":"Add","id":"c1","author":"Alice","dateTime":"2026-12-03","text":"Check margins","anchorPos":"1440, 2880, 0, 280","resolved":"false"}}""",
            )
            val added = awaitItem() as LokCallbackEvent.CommentsUpdated
            assertEquals(1, added.comments.size)
            assertEquals("Alice", added.comments[0].author)
            assertEquals(2880L, added.comments[0].anchorRect?.y?.value)

            fakeBackend.emitNativeCallback(
                "sess-m3",
                0,
                SessionCommentStore.CALLBACK_COMMENT,
                """{"comment":{"action":"Modify","id":"c1","resolved":"true"}}""",
            )
            val resolved = awaitItem() as LokCallbackEvent.CommentsUpdated
            assertTrue(resolved.comments[0].resolved)

            fakeBackend.emitNativeCallback(
                "sess-m3",
                0,
                SessionCommentStore.CALLBACK_COMMENT,
                """{"comment":{"action":"Remove","id":"c1"}}""",
            )
            val removed = awaitItem() as LokCallbackEvent.CommentsUpdated
            assertTrue(removed.comments.isEmpty())

            // LOK_CALLBACK_SEARCH_NOT_FOUND (15)
            fakeBackend.emitNativeCallback("sess-m3", 0, 15, "nonexistent")
            val notFound = awaitItem() as LokCallbackEvent.SearchNotFound
            assertEquals("nonexistent", notFound.query)

            gateway.closeSession(SessionId("sess-m3"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class FakeLokNativeBackend : LokNativeBackend {
        val closedHandles = mutableListOf<Long>()
        private var cb: ((String, Int, Int, String) -> Unit)? = null

        fun emitNativeCallback(sessionId: String, viewId: Int, callbackType: Int, payload: String) {
            cb?.invoke(sessionId, viewId, callbackType, payload)
        }

        override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
            cb = listener
        }

        override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode =
            EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE

        override fun openDocument(
            sessionId: String,
            filePath: String,
            title: String,
            familyOrdinal: Int,
            widthTwips: Long,
            heightTwips: Long,
            partNames: Array<String>,
            partLineBlocks: Array<String>,
        ): Long = 101L

        override fun paintTileToHardwareBuffer(
            docHandle: Long,
            partIndex: Int,
            tilePosXTwips: Long,
            tilePosYTwips: Long,
            tileWidthTwips: Long,
            tileHeightTwips: Long,
            buffer: HardwareBuffer,
        ): Boolean = true

        override fun setPart(docHandle: Long, partIndex: Int) = Unit
        override fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean) = Unit
        override fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int) = Unit
        override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) = Unit
        override fun postExtTextInput(docHandle: Long, phase: Int, text: String) = Unit
        override fun sendDialogEvent(windowId: Long, argsJson: String) = Unit
        override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean = true
        override fun trimMemory(level: Int) = Unit
        override fun closeDocument(docHandle: Long) {
            closedHandles += docHandle
        }
    }
}
