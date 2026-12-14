package com.libreproject.core.lok

import android.hardware.HardwareBuffer
import app.cash.turbine.test
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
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

            // LOK_CALLBACK_JSDIALOG (46 in LibreOffice 26.2.7.3)
            fakeBackend.emitNativeCallback(
                "sess-m3",
                0,
                46,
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
    fun calcCallbacks_emitFormulaAddressAndHeaderInvalidationEvents() = runTest {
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

            // Header invalidation callback (33)
            fakeBackend.emitNativeCallback("sess-calc", 0, 33, "column")
            val hdrEvt = awaitItem() as LokCallbackEvent.CalcHeadersInvalidated
            assertEquals("column", hdrEvt.axis)

            gateway.closeSession(SessionId("sess-calc"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun fullEngineImpressSlideMutation_refreshesNativePartListAndInvalidatesTiles() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.PRESENTATION
            partNamesByIndex.addAll(listOf("Intro"))
            partHashesByIndex.addAll(listOf("h-0"))
            currentPart = 0
            reportedSize = longArrayOf(15_874L, 8_929L)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val odp = tempFolder.newFile("deck.odp").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }

        gateway.events.test {
            val session = gateway.openSession(
                sessionId = SessionId("sess-imp"),
                workingFilePath = odp.absolutePath,
                displayName = "deck.odp",
                mimeType = "application/vnd.oasis.opendocument.presentation",
                originUriRaw = odp.toURI().toString(),
            ).getOrThrow()
            assertEquals(DocumentFamily.IMPRESS, session.family)
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            // Insert slide in full LOK -> backend reports 2 parts -> gateway refreshes & invalidates tiles
            fakeBackend.partNamesByIndex.add("Slide 2")
            fakeBackend.partHashesByIndex.add("h-1")
            fakeBackend.currentPart = 1
            gateway.postUnoCommand(SessionId("sess-imp"), ViewId(0), UnoCommand.IMPRESS_INSERT_SLIDE)
            val afterInsert = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(2, afterInsert.parts.size)
            assertEquals(1, afterInsert.currentPart)
            assertEquals("Slide 2", afterInsert.parts[1].name)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Delete slide in full LOK -> backend reports 1 part -> gateway refreshes cleanly
            fakeBackend.partNamesByIndex.removeAt(1)
            fakeBackend.partHashesByIndex.removeAt(1)
            fakeBackend.currentPart = 0
            gateway.postUnoCommand(SessionId("sess-imp"), ViewId(0), UnoCommand.IMPRESS_DELETE_SLIDE)
            val afterDelete = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(1, afterDelete.parts.size)
            assertEquals(0, afterDelete.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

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
    fun fullEngine_queriesAuthenticDocumentTypePartsAndOpensEncryptedOrNonOdfFiles() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex.addAll(listOf("Revenue", "Expenses", "Summary"))
            partHashesByIndex.addAll(listOf("h-rev", "h-exp", "h-sum"))
            currentPart = 1
            reportedSize = longArrayOf(30_000L, 45_000L)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        // Invalid ZIP bytes with .odt extension would fail EmbeddedDocumentParser, but Full LOK opens natively.
        val binaryFile = tempFolder.newFile("encrypted_or_legacy.odt").apply {
            writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte()))
        }

        val session = gateway.openSession(
            sessionId = SessionId("sess-full-calc"),
            workingFilePath = binaryFile.absolutePath,
            displayName = "encrypted_or_legacy.odt",
            mimeType = "application/vnd.oasis.opendocument.text",
            originUriRaw = binaryFile.toURI().toString(),
        ).getOrThrow()

        assertEquals(EngineRuntimeMode.FULL_LIBREOFFICE_KIT, session.runtimeMode)
        assertEquals(DocumentFamily.CALC, session.family)
        assertEquals(3, session.pageOrPartCount)
        assertEquals(1, session.currentPartIndex)
        assertEquals(listOf("Revenue", "Expenses", "Summary"), session.parts.map { it.name })
        assertEquals(listOf("h-rev", "h-exp", "h-sum"), session.parts.map { it.hash })
        assertEquals(Twip(30_000L), session.documentSizeTwips.width)
        assertTrue(!session.isReadOnly)

        gateway.events.test {
            // Switching to a different part refreshes size from LOK.
            fakeBackend.reportedSize = longArrayOf(18_000L, 22_000L)
            gateway.selectPart(session.sessionId, 2).getOrThrow()
            val switched = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(2, switched.currentPart)
            assertEquals(Twip(18_000L), switched.sizeTwips.width)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // LOK_CALLBACK_SET_PART (14) updates active part.
            fakeBackend.emitNativeCallback("sess-full-calc", 0, 14, "0")
            val fromCallback = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(0, fromCallback.currentPart)

            // Structural UNO command refreshes native part list from LOK.
            fakeBackend.partNamesByIndex.add("Forecast")
            fakeBackend.partHashesByIndex.add("h-fc")
            fakeBackend.currentPart = 3
            gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.CALC_INSERT_SHEET)
            val afterInsert = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(4, afterInsert.parts.size)
            assertEquals("Forecast", afterInsert.parts[3].name)
            assertEquals(3, afterInsert.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // JSDialog action forwards session's docHandle + windowId.
            gateway.sendJsDialogAction(session.sessionId, ViewId(0), "77", "ok", "click")
            assertEquals(1, fakeBackend.dialogEvents.size)
            assertTrue(fakeBackend.dialogEvents[0].startsWith("101:77:"))

            gateway.closeSession(session.sessionId)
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
        var documentType: Int = LokDocumentType.UNKNOWN
        val partNamesByIndex = mutableListOf<String>()
        val partHashesByIndex = mutableListOf<String>()
        var currentPart: Int = -1
        var mode: EngineRuntimeMode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
        val savedTargets = mutableListOf<String>()
        val dialogEvents = mutableListOf<String>()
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

        override fun getDocumentType(docHandle: Long): Int = documentType
        override fun getPartsCount(docHandle: Long): Int = partNamesByIndex.size.takeIf { it > 0 } ?: -1
        override fun getCurrentPart(docHandle: Long): Int = currentPart
        override fun getPartName(docHandle: Long, partIndex: Int): String? = partNamesByIndex.getOrNull(partIndex)
        override fun getPartHash(docHandle: Long, partIndex: Int): String? = partHashesByIndex.getOrNull(partIndex)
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
        override fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String) {
            dialogEvents += "$docHandle:$windowId:$argsJson"
        }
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
