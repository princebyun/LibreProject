package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
            fakeBackend.emitNativeCallback("sess-m3", 0, 12, "nonexistent")
            val notFound = awaitItem() as LokCallbackEvent.SearchNotFound
            assertEquals("nonexistent", notFound.query)

            gateway.closeSession(SessionId("sess-m3"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun calcCallbacksAndEmbeddedSheetCrud_emitTypedEventsAndGuardLastSheet() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val csv = tempFolder.newFile("calc.csv").apply { writeText("A,B\n1,2") }

        gateway.events.test {
            gateway.openSession(
                sessionId = SessionId("sess-calc"),
                workingFilePath = csv.absolutePath,
                displayName = "calc.csv",
                mimeType = "text/csv",
                originUriRaw = csv.toURI().toString(),
            ).getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            // Formula & address callbacks emit CalcFormulaOrAddressChanged even before CELL_CURSOR
            fakeBackend.emitNativeCallback("sess-calc", 0, LokSelectionCallbackParser.CALLBACK_CELL_FORMULA, "=SUM(A1:A10)")
            val formulaEvt = awaitItem() as LokCallbackEvent.CalcFormulaOrAddressChanged
            assertEquals("=SUM(A1:A10)", formulaEvt.formulaText)

            fakeBackend.emitNativeCallback("sess-calc", 0, LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS, "B12")
            val addrEvt = awaitItem() as LokCallbackEvent.CalcFormulaOrAddressChanged
            assertEquals("B12", addrEvt.addressLabel)

            // Header invalidation callback (31)
            fakeBackend.emitNativeCallback("sess-calc", 0, 33, "column")
            val hdrEvt = awaitItem() as LokCallbackEvent.CalcHeadersInvalidated
            assertEquals("column", hdrEvt.axis)

            // Embedded Calc sheet CRUD: insert -> rename -> color -> protect -> delete
            gateway.postUnoCommand(
                SessionId("sess-calc"),
                ViewId(0),
                UnoCommand.CALC_INSERT_SHEET,
                mapOf("Name" to UnoArgValue.Str("Forecast"), "Index" to UnoArgValue.Int32(2)),
            )
            val afterInsert = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(2, afterInsert.parts.size)
            assertEquals("Forecast", afterInsert.parts[1].name)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.postUnoCommand(
                SessionId("sess-calc"),
                ViewId(0),
                UnoCommand.CALC_SET_TAB_BG_COLOR,
                mapOf("TabBgColor" to UnoArgValue.Int32(0x1976D2)),
            )
            val afterColor = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals("#1976D2", afterColor.parts[1].tabColorHex)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.postUnoCommand(
                SessionId("sess-calc"),
                ViewId(0),
                UnoCommand.CALC_PROTECT_SHEET,
                mapOf("Protect" to UnoArgValue.Bool(true)),
            )
            val afterProtect = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertTrue(afterProtect.parts[1].isProtected)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.postUnoCommand(
                SessionId("sess-calc"),
                ViewId(0),
                UnoCommand.CALC_DELETE_SHEET,
                mapOf("Index" to UnoArgValue.Int32(2)),
            )
            val afterDelete = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(1, afterDelete.parts.size)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Deleting the last remaining sheet is safely ignored
            gateway.postUnoCommand(
                SessionId("sess-calc"),
                ViewId(0),
                UnoCommand.CALC_DELETE_SHEET,
                mapOf("Index" to UnoArgValue.Int32(1)),
            )
            expectNoEvents()

            gateway.closeSession(SessionId("sess-calc"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun impressSlideCrud_insertsDuplicatesMovesHidesAndGuardsLastSlide() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val odp = tempFolder.newFile("deck.odp")
        ZipOutputStream(FileOutputStream(odp)).use { zip ->
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write(
                """<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:presentation><draw:page draw:name="Intro"><text:p>Welcome</text:p></draw:page></office:presentation></office:body></office:document-content>""".toByteArray(),
            )
            zip.closeEntry()
        }

        gateway.events.test {
            gateway.openSession(
                sessionId = SessionId("sess-imp"),
                workingFilePath = odp.absolutePath,
                displayName = "deck.odp",
                mimeType = "application/vnd.oasis.opendocument.presentation",
                originUriRaw = odp.toURI().toString(),
            ).getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            // Insert slide -> 2 slides
            gateway.postUnoCommand(SessionId("sess-imp"), ViewId(0), UnoCommand.IMPRESS_INSERT_SLIDE)
            val afterInsert = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(2, afterInsert.parts.size)
            assertEquals(1, afterInsert.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Hide active slide
            gateway.postUnoCommand(SessionId("sess-imp"), ViewId(0), UnoCommand.IMPRESS_HIDE_SLIDE)
            val afterHide = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(false, afterHide.parts[1].isVisible)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Move slide 1 -> 0
            gateway.postUnoCommand(
                SessionId("sess-imp"),
                ViewId(0),
                UnoCommand.IMPRESS_MOVE_SLIDE,
                mapOf("TargetIndex" to UnoArgValue.Int32(0)),
            )
            val afterMove = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(0, afterMove.currentPart)
            assertEquals(false, afterMove.parts[0].isVisible)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Delete slide 0 -> 1 remaining; second delete guarded
            gateway.postUnoCommand(
                SessionId("sess-imp"),
                ViewId(0),
                UnoCommand.IMPRESS_DELETE_SLIDE,
                mapOf("Index" to UnoArgValue.Int32(0)),
            )
            val afterDelete = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(1, afterDelete.parts.size)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.postUnoCommand(
                SessionId("sess-imp"),
                ViewId(0),
                UnoCommand.IMPRESS_DELETE_SLIDE,
                mapOf("Index" to UnoArgValue.Int32(0)),
            )
            expectNoEvents()

            gateway.closeSession(SessionId("sess-imp"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun selectionEndpointDrags_forwardLokTypesToTheSessionHandle() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val file = tempFolder.newFile("notes.txt").apply { writeText("Hello world") }
        val session = gateway.openSession(
            sessionId = SessionId("sel"),
            workingFilePath = file.absolutePath,
            displayName = "notes.txt",
            mimeType = "text/plain",
            originUriRaw = file.toURI().toString(),
        ).getOrThrow()

        gateway.setTextSelection(session.sessionId, ViewId(0), LokEngineGateway.TextSelectionType.START, Twip(10), Twip(20))
        gateway.setTextSelection(session.sessionId, ViewId(0), LokEngineGateway.TextSelectionType.END, Twip(30), Twip(40))
        gateway.setGraphicSelection(session.sessionId, ViewId(0), LokEngineGateway.GraphicSelectionType.START, Twip(50), Twip(60))
        gateway.setGraphicSelection(session.sessionId, ViewId(0), LokEngineGateway.GraphicSelectionType.END, Twip(70), Twip(80))
        // Unknown sessions are ignored instead of reaching native code with a stale handle.
        gateway.setTextSelection(SessionId("missing"), ViewId(0), LokEngineGateway.TextSelectionType.END, Twip(1), Twip(1))

        assertEquals(listOf("text:0:10:20", "text:1:30:40", "graphic:0:50:60", "graphic:1:70:80"), fakeBackend.selectionCalls)
        gateway.closeSession(session.sessionId)
    }

    private suspend fun openTextSession(
        gateway: DefaultLokEngineGateway,
        id: String,
        password: String? = null,
    ): Result<com.libreproject.core.model.DocumentSession> {
        val file = tempFolder.newFile("$id.txt").apply { writeText("Hello") }
        return gateway.openSession(
            sessionId = SessionId(id),
            workingFilePath = file.absolutePath,
            displayName = "$id.txt",
            mimeType = "text/plain",
            originUriRaw = file.toURI().toString(),
            password = password,
        )
    }

    @Test
    fun passwordAskedDuringLoad_surfacesAsTypedExceptionAndThePasswordReachesNative() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            openResults += LokOpenResult.PASSWORD_REQUIRED
            openResults += LokOpenResult.WRONG_PASSWORD_TO_MODIFY
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val required = openTextSession(gateway, "locked").exceptionOrNull() as DocumentPasswordRequiredException
        assertTrue(!required.wrongPassword && !required.isToModify)

        val wrong = openTextSession(gateway, "locked2", password = "secret").exceptionOrNull() as DocumentPasswordRequiredException
        assertTrue(wrong.wrongPassword && wrong.isToModify)
        assertEquals(listOf(null, "secret"), fakeBackend.openPasswords)
    }

    @Test
    fun fullEngine_usesTheEngineDocumentSizeAndFollowsSizeChanges() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            reportedSize = longArrayOf(12_000L, 40_000L)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = openTextSession(gateway, "sized").getOrThrow()
        assertEquals(Twip(40_000L), session.documentSizeTwips.height)
        assertTrue(!session.isReadOnly)

        gateway.events.test {
            fakeBackend.emitNativeCallback("sized", 0, 13, "12000, 55000")
            assertEquals(Twip(55_000L), (awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged).sizeTwips.height)
            // A later part switch must report the new size, not the size at open time.
            gateway.selectPart(session.sessionId, 0)
            assertEquals(Twip(55_000L), (awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged).sizeTwips.height)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun embeddedPreview_isReadOnlyCopiesInsteadOfSavingAndRefusesExport() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = openTextSession(gateway, "preview").getOrThrow()
        assertTrue(session.isReadOnly)

        val copy = java.io.File(tempFolder.root, "copy.txt")
        assertTrue(gateway.saveWorkingCopy(session.sessionId, targetPath = copy.absolutePath).isSuccess)
        assertEquals("Hello", copy.readText())
        assertTrue(gateway.saveWorkingCopy(session.sessionId, exportFormatFilter = "pdf").isFailure)
        assertTrue("nothing may reach the native no-op save", fakeBackend.savedTargets.isEmpty())
    }

    @Test
    fun multiInstanceSplitScreenSessions_isolateCallbacksStateAndForwardTrimMemory() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val writerFile = tempFolder.newFile("report.txt").apply { writeText("Quarter summary") }
        val calcFile = tempFolder.newFile("budget.csv").apply { writeText("Item,Cost\nCloud,120") }

        gateway.events.test {
            val writerSession = gateway.openSession(
                sessionId = SessionId("win-writer"),
                workingFilePath = writerFile.absolutePath,
                displayName = "report.txt",
                mimeType = "text/plain",
                originUriRaw = writerFile.toURI().toString(),
            ).getOrThrow()
            assertEquals(SessionId("win-writer"), (awaitItem() as LokCallbackEvent.ContextChanged).sessionId)

            val calcSession = gateway.openSession(
                sessionId = SessionId("win-calc"),
                workingFilePath = calcFile.absolutePath,
                displayName = "budget.csv",
                mimeType = "text/csv",
                originUriRaw = calcFile.toURI().toString(),
            ).getOrThrow()
            assertEquals(SessionId("win-calc"), (awaitItem() as LokCallbackEvent.ContextChanged).sessionId)
            assertEquals(SessionId("win-writer"), writerSession.sessionId)
            assertEquals(SessionId("win-calc"), calcSession.sessionId)

            // Interleave callbacks from both side-by-side split-screen instances
            fakeBackend.emitNativeCallback("win-writer", 0, LokSelectionCallbackParser.CALLBACK_TEXT_SELECTION, "100, 200, 1400, 280")
            val writerSel = awaitItem() as LokCallbackEvent.SelectionChanged
            assertEquals(SessionId("win-writer"), writerSel.sessionId)
            assertEquals(1, writerSel.overlay.textSelectionRects.size)

            fakeBackend.emitNativeCallback("win-calc", 0, LokSelectionCallbackParser.CALLBACK_CELL_FORMULA, "=SUM(B2:B10)")
            val calcFormula = awaitItem() as LokCallbackEvent.CalcFormulaOrAddressChanged
            assertEquals(SessionId("win-calc"), calcFormula.sessionId)
            assertEquals("=SUM(B2:B10)", calcFormula.formulaText)

            // Closing window 1 must not disrupt window 2's active native handle or callbacks
            gateway.closeSession(SessionId("win-writer"))
            assertEquals(1, fakeBackend.closedHandles.size)

            fakeBackend.emitNativeCallback("win-calc", 0, LokSelectionCallbackParser.CALLBACK_CELL_ADDRESS, "B2")
            val calcAddr = awaitItem() as LokCallbackEvent.CalcFormulaOrAddressChanged
            assertEquals(SessionId("win-calc"), calcAddr.sessionId)
            assertEquals("B2", calcAddr.addressLabel)

            // OS onTrimMemory forwards directly to native LOK engine
            gateway.trimNativeMemory(level = 15)
            assertEquals(listOf(15), fakeBackend.trimmedLevels)

            gateway.closeSession(SessionId("win-calc"))
            assertEquals(2, fakeBackend.closedHandles.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class FakeLokNativeBackend : LokNativeBackend {
        private var nextHandle = 101L
        val closedHandles = mutableListOf<Long>()
        val trimmedLevels = mutableListOf<Int>()
        val selectionCalls = mutableListOf<String>()
        val openPasswords = mutableListOf<String?>()
        /** Results the next openDocument calls return instead of a fresh handle. */
        val openResults = ArrayDeque<Long>()
        var reportedSize: LongArray? = null
        var mode: EngineRuntimeMode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        val savedTargets = mutableListOf<String>()
        private var cb: ((String, Int, Int, String) -> Unit)? = null

        fun emitNativeCallback(sessionId: String, viewId: Int, callbackType: Int, payload: String) {
            cb?.invoke(sessionId, viewId, callbackType, payload)
        }

        override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
            cb = listener
        }

        override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode = mode

        override fun openDocument(
            sessionId: String,
            filePath: String,
            title: String,
            familyOrdinal: Int,
            widthTwips: Long,
            heightTwips: Long,
            partNames: Array<String>,
            partLineBlocks: Array<String>,
            password: String?,
        ): Long {
            openPasswords += password
            return openResults.removeFirstOrNull() ?: nextHandle++
        }

        override fun getDocumentSizeTwips(docHandle: Long): LongArray? = reportedSize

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
        override fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
            selectionCalls += "text:$type:$xTwip:$yTwip"
        }
        override fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
            selectionCalls += "graphic:$type:$xTwip:$yTwip"
        }
        override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) = Unit
        override fun postExtTextInput(docHandle: Long, phase: Int, text: String) = Unit
        override fun sendDialogEvent(windowId: Long, argsJson: String) = Unit
        override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String): Boolean {
            savedTargets += "$targetPath|$formatFilter"
            return true
        }
        override fun trimMemory(level: Int) {
            trimmedLevels += level
        }
        override fun closeDocument(docHandle: Long) {
            closedHandles += docHandle
        }
    }
}
