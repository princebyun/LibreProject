package com.libreproject.core.lok

import app.cash.turbine.test
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.StyleFamily
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.TrackedChange
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.time.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DefaultLokEngineGatewayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dispatcher = LokCommandDispatcher()

    @After
    fun tearDown() {
        dispatcher.shutdown()
    }

    @Test
    fun collectorThatFellBehind_getsAFullRepaintInsteadOfSilentlyLosingInvalidations() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val csv = tempFolder.newFile("lag.csv").apply { writeText("A,B\n1,2") }
        gateway.openSession(
            sessionId = SessionId("lag"),
            workingFilePath = csv.absolutePath,
            displayName = "lag.csv",
            mimeType = "text/csv",
            originUriRaw = csv.toURI().toString(),
        ).getOrThrow()

        // A collector on a dispatcher that does not run while the engine floods callbacks.
        val slow = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
        val received = mutableListOf<LokCallbackEvent>()
        val job = launch(slow, start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            gateway.events.collect { received += it }
        }
        // The first invalidation is overwritten by the flood (the buffer keeps the newest 512).
        fakeBackend.emitNativeCallback("lag", 0, LokCallbackType.INVALIDATE_TILES, "0, 0, 100, 100, 0")
        repeat(600) {
            fakeBackend.emitNativeCallback("lag", 0, LokCallbackType.INVALIDATE_TILES, "5000, 5000, 10, 10, 0")
        }
        testScheduler.runCurrent()
        job.cancel()

        val resync = received.filterIsInstance<LokCallbackEvent.InvalidateTiles>()
            .filter { it.partIndex == LokCallbackEvent.InvalidateTiles.ALL_PARTS }
        assertEquals("one full repaint for the gap", 1, resync.size)
        assertTrue(received.any { it is LokCallbackEvent.DocumentSizeOrPartsChanged && it.sessionId == SessionId("lag") })
        assertTrue(received.size <= 512 + 2)
        gateway.closeSession(SessionId("lag"))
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
    fun styleNames_leaveOutWhatIsNoStyle() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val doc = tempFolder.newFile("styles.txt").apply { writeText("Text") }
        val sessionId = SessionId("styles")
        gateway.openSession(sessionId, doc.absolutePath, "styles.txt", "text/plain", doc.toURI().toString()).getOrThrow()
        fakeBackend.commandValuesResponses[".uno:StyleApply"] =
            """{"commandName":".uno:StyleApply","commandValues":{"CharacterStyles":"","ParagraphStyles":["Text body","Heading 1","Text body"],""" +
            """"PageStyles":["Standard"],"HeaderFooter":["Default Page Style"],"Commands":[{"text":"Clear formatting","id":".uno:ResetAttributes"}]}}"""
        assertEquals(
            mapOf(StyleFamily.PARAGRAPH to listOf("Text body", "Heading 1")),
            gateway.styleNames(sessionId).getOrThrow(),
        )
        gateway.closeSession(sessionId)
    }

    @Test
    fun settleTrackedChange_sendsOnlyChangesThatStillExist() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val doc = tempFolder.newFile("changes.txt").apply { writeText("Text") }
        val sessionId = SessionId("changes")
        gateway.openSession(sessionId, doc.absolutePath, "changes.txt", "text/plain", doc.toURI().toString()).getOrThrow()
        fakeBackend.commandValuesResponses[".uno:AcceptTrackedChanges"] =
            """{"redlines":[{"index":7,"author":"Kim","type":"Insert","comment":"","description":"Inserted “새 “문장””","dateTime":"2026-12-03T10:20:30Z"},""" +
            """{"index":9,"author":"Lee","type":"ParagraphFormat","comment":"","description":"Paragraph formatting changed","dateTime":""}]}"""
        val posted = mutableListOf<String>()
        fakeBackend.onPostUno = { posted += it }

        assertEquals(
            listOf(
                TrackedChange(7, TrackedChange.Kind.INSERTED, "Kim", "2026-12-03 10:20", "새 “문장”"),
                TrackedChange(9, TrackedChange.Kind.PARAGRAPH, "Lee", "", ""),
            ),
            gateway.trackedChanges(sessionId).getOrThrow(),
        )
        assertTrue(gateway.settleTrackedChange(sessionId, 7, accept = true).getOrThrow())
        // The engine has not run it yet, so the list still names the change.
        assertFalse(gateway.settleTrackedChange(sessionId, 7, accept = true).getOrThrow())
        assertFalse(gateway.settleTrackedChange(sessionId, 8, accept = false).getOrThrow())
        assertTrue(gateway.settleTrackedChange(sessionId, 9, accept = false).getOrThrow())
        assertEquals(2, posted.size)
        assertTrue(posted[0].contains(".uno:AcceptTrackedChange"))
        assertTrue(posted[1].contains(".uno:RejectTrackedChange"))
        gateway.closeSession(sessionId)
    }

    @Test
    fun fillContentControl_sendsOnlyWhatTheFieldAtTheCursorTakes() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val doc = tempFolder.newFile("form.txt").apply { writeText("Text") }
        val sessionId = SessionId("form")
        gateway.openSession(sessionId, doc.absolutePath, "form.txt", "text/plain", doc.toURI().toString()).getOrThrow()
        val status = ContentControl(title = "상태", choices = listOf("승인", "반려"))
        val date = ContentControl(isDate = true)
        val today = ContentControlInput.Date(LocalDate.of(2026, 3, 5))
        suspend fun fill(control: ContentControl, input: ContentControlInput) =
            gateway.fillContentControl(sessionId, control, input).getOrThrow()

        assertFalse("The cursor is in no field", fill(status, ContentControlInput.Choice(0)))
        fakeBackend.emitNativeCallback(
            "form", 0, LokCallbackType.CONTENT_CONTROL,
            """{"action":"show","rectangles":"0, 0, 9, 9","items":["승인","반려"],"alias":"상태"}""",
        )
        assertTrue(fill(status, ContentControlInput.Choice(1)))
        assertFalse("An unknown item crashes the engine", fill(status, ContentControlInput.Choice(2)))
        assertFalse(fill(status, ContentControlInput.Choice(-1)))
        assertFalse(fill(status, today))
        assertFalse(fill(status.copy(choices = listOf("승인", "반려", "보류")), ContentControlInput.Choice(2)))

        fakeBackend.emitNativeCallback(
            "form", 0, LokCallbackType.CONTENT_CONTROL, """{"action":"show","rectangles":"0, 0, 9, 9","date":"true"}""",
        )
        assertFalse(fill(status, ContentControlInput.Choice(0)))
        assertTrue(fill(date, today))
        fakeBackend.emitNativeCallback("form", 0, LokCallbackType.CONTENT_CONTROL, """{"action":"hide"}""")
        assertFalse(fill(date, today))

        assertEquals(
            listOf(
                """{"type":"drop-down","selected":"1"}""",
                """{"type":"date","selected":"2026-03-05T00:00:00Z"}""",
            ),
            fakeBackend.contentControlEvents,
        )
        gateway.closeSession(sessionId)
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

            // Status indicator callbacks (9, 10, 11) emit throttled StatusIndicatorChanged (G4)
            fakeBackend.emitNativeCallback("sess-calc", 0, LokCallbackType.STATUS_INDICATOR_START, "Loading")
            val startEvt = awaitItem() as LokCallbackEvent.StatusIndicatorChanged
            assertEquals(0, startEvt.percent)
            assertEquals("Loading", startEvt.label)
            fakeBackend.emitNativeCallback("sess-calc", 0, LokCallbackType.STATUS_INDICATOR_SET_VALUE, "50")
            assertEquals(50, (awaitItem() as LokCallbackEvent.StatusIndicatorChanged).percent)
            fakeBackend.emitNativeCallback("sess-calc", 0, LokCallbackType.STATUS_INDICATOR_FINISH, "")
            assertEquals(null, (awaitItem() as LokCallbackEvent.StatusIndicatorChanged).percent)

            gateway.closeSession(SessionId("sess-calc"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class FakeSystemClipboard : SystemClipboard {
        var content: ClipboardContent? = null
        override suspend fun write(copy: ClipboardCopy, token: String) {
            val text = copy as? ClipboardCopy.Text
            content = ClipboardContent(token, text?.text ?: "", text?.html, image = null)
        }
        override suspend fun read(): ClipboardContent? = content
    }

    private suspend fun openForClipboard(
        backend: FakeLokNativeBackend,
        clipboard: SystemClipboard,
        fileName: String,
    ): Pair<DefaultLokEngineGateway, SessionId> {
        backend.mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        val gateway = DefaultLokEngineGateway(dispatcher, backend, EmbeddedDocumentParser(), clipboard)
        val file = tempFolder.newFile(fileName).apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }
        val id = SessionId(fileName)
        gateway.openSession(id, file.absolutePath, fileName, "", file.toURI().toString()).getOrThrow()
        backend.commandOrder.clear()
        return gateway to id
    }

    @Test
    fun copy_reachesOtherAppsAndPastesBackFromTheEngineUntilSomethingElseIsCopied() = runTest {
        val backend = FakeLokNativeBackend().apply { documentType = LokDocumentType.TEXT }
        val clipboard = FakeSystemClipboard()
        val (gateway, id) = openForClipboard(backend, clipboard, "clip.odt")

        // Nothing is selected: what the user copied elsewhere stays.
        clipboard.content = ClipboardContent(token = null, text = "다른 앱", html = null, image = null)
        gateway.postUnoCommand(id, ViewId(0), UnoCommand.COPY)
        assertEquals("다른 앱", clipboard.content!!.text)

        backend.selection += mapOf(ClipboardFormats.PLAIN_TEXT to "제목", ClipboardFormats.HTML to "<b>제목</b>")
        gateway.postUnoCommand(id, ViewId(0), UnoCommand.COPY)
        assertEquals("제목", clipboard.content!!.text)
        assertEquals("<b>제목</b>", clipboard.content!!.html)

        gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE)
        assertTrue("The engine still holds the richer copy", backend.engineClipboard.isEmpty())

        clipboard.content = ClipboardContent(token = null, text = "웹", html = "<i>웹</i>", image = null)
        gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE)
        assertEquals("<i>&#50937;</i>", backend.engineClipboard[ClipboardFormats.HTML])
        assertEquals("웹", backend.engineClipboard[ClipboardFormats.PLAIN_TEXT])

        gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE_UNFORMATTED)
        assertEquals(setOf(ClipboardFormats.PLAIN_TEXT), backend.engineClipboard.keys)
        assertEquals(
            listOf("UNO:.uno:Copy", "UNO:.uno:Copy", "UNO:.uno:Paste", "UNO:.uno:Paste", "UNO:.uno:PasteUnformatted"),
            backend.commandOrder.filter { it.startsWith("UNO:") },
        )
    }

    @Test
    fun openSession_namesTheUserAsTheAuthor() = runTest {
        val backend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, backend, EmbeddedDocumentParser(), userName = { "김 \"하나\"" })
        val csv = tempFolder.newFile("author.csv").apply { writeText("A") }
        gateway.openSession(SessionId("author"), csv.absolutePath, "author.csv", "text/csv", csv.toURI().toString()).getOrThrow()
        assertEquals("""{".uno:Author":{"type":"string","value":"김 \"하나\""}}""", backend.lastRenderOptions)
    }

    @Test
    fun paste_fillsCellsWithoutTheEnginesImportDialogAndInsertsImagesFromAFile() = runTest {
        val backend = FakeLokNativeBackend().apply { documentType = LokDocumentType.SPREADSHEET }
        val clipboard = FakeSystemClipboard()
        val (gateway, id) = openForClipboard(backend, clipboard, "clip.ods")

        clipboard.content = ClipboardContent(token = null, text = "a\tb<\r\n1\t2\n", html = null, image = null)
        gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE_UNFORMATTED)
        assertEquals(
            "<html><body><table><tr><td>a</td><td>b&lt;</td></tr><tr><td>1</td><td>2</td></tr></table></body></html>",
            backend.engineClipboard[ClipboardFormats.HTML],
        )

        val image = ClipboardContent.Image("png") { byteArrayOf(1, 2, 3).inputStream() }
        clipboard.content = ClipboardContent(token = null, text = null, html = null, image = image)
        gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE)
        val pasted = tempFolder.root.listFiles().orEmpty().single { it.name.startsWith(LokEngineGateway.PASTED_IMAGE_PREFIX) }
        assertEquals(3L, pasted.length())

        clipboard.content = ClipboardContent(token = null, text = null, html = null, image = null)
        gateway.events.test {
            gateway.postUnoCommand(id, ViewId(0), UnoCommand.PASTE)
            assertEquals(
                LokCallbackEvent.ClipboardLimited.Limit.NOTHING_TO_PASTE,
                (awaitItem() as LokCallbackEvent.ClipboardLimited).limit,
            )
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(
            listOf("UNO:.uno:Paste", "UNO:.uno:InsertGraphic"),
            backend.commandOrder.filter { it.startsWith("UNO:") },
        )
    }

    @Test
    fun copyOf_unwrapsAPictureAndDropsWhatAndroidCannotCarry() {
        val picture = ClipboardFormats.copyOf(null, "<body><img src=\"data:image/png;base64,AQID\"/></body>")
        assertEquals(listOf<Byte>(1, 2, 3), (picture as ClipboardCopy.PngImage).bytes.toList())

        val long = "a".repeat(ClipboardFormats.MAX_CHARS)
        assertEquals(ClipboardCopy.Text(long, html = null), ClipboardFormats.copyOf(long, "<b>$long</b>"))
        assertEquals(ClipboardCopy.TooLarge, ClipboardFormats.copyOf(long + "b", null))
        assertNull(ClipboardFormats.copyOf("", null))
        assertEquals("&#128512;", ClipboardFormats.toAsciiHtml("😀"))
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
    fun fullEngineUndoAndSizeChange_refreshTheSlideListTheCommandsThemselvesDoNotName() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.PRESENTATION
            partNamesByIndex.addAll(listOf("Intro", "Slide 2"))
            partHashesByIndex.addAll(listOf("h-0", "h-1"))
            currentPart = 0
            reportedSize = longArrayOf(15_874L, 8_929L)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val odp = tempFolder.newFile("undo.odp").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }

        gateway.events.test {
            gateway.openSession(
                sessionId = SessionId("sess-undo"),
                workingFilePath = odp.absolutePath,
                displayName = "undo.odp",
                mimeType = "application/vnd.oasis.opendocument.presentation",
                originUriRaw = odp.toURI().toString(),
            ).getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            // Undo of an inserted slide: the engine has one slide fewer afterwards.
            fakeBackend.partNamesByIndex.removeAt(1)
            fakeBackend.partHashesByIndex.removeAt(1)
            gateway.postUnoCommand(SessionId("sess-undo"), ViewId(0), UnoCommand.UNDO)
            assertEquals(1, (awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged).parts.size)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Slides pasted by the engine itself arrive only as a size-change callback.
            fakeBackend.partNamesByIndex.addAll(listOf("Pasted A", "Pasted B"))
            fakeBackend.partHashesByIndex.addAll(listOf("h-2", "h-3"))
            fakeBackend.emitNativeCallback("sess-undo", 0, LokCallbackType.DOCUMENT_SIZE_CHANGED, "15874, 8929")
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged) // the size itself
            val refreshed = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(listOf("Intro", "Pasted A", "Pasted B"), refreshed.parts.map { it.name })
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // Same count again: no second refresh.
            fakeBackend.emitNativeCallback("sess-undo", 0, LokCallbackType.DOCUMENT_SIZE_CHANGED, "15874, 8929")
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged)
            gateway.closeSession(SessionId("sess-undo"))
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun fullEngineOpen_reportsCommentsAlreadyInTheDocument() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.TEXT
            commandValuesResponses[".uno:ViewAnnotations"] =
                """{"comments":[""" +
                """{"id":"1","parentId":"0","author":"Kim","html":"<p>Check</p>","resolved":"false","dateTime":"2026-01-02T03:04:05","anchorPos":"10, 20, 30, 40"},""" +
                """{"id":"2","parentId":"1","author":"Lee","html":"<p>Done</p>","resolved":"true","dateTime":"2026-01-03T03:04:05","anchorPos":"10, 20, 30, 40"}""" +
                """]}"""
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        gateway.events.test {
            openTextSession(gateway, "commented").getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)
            val comments = (awaitItem() as LokCallbackEvent.CommentsUpdated).comments
            assertEquals(listOf("1", "2"), comments.map { it.id })
            assertEquals(listOf("Check", "Done"), comments.map { it.text })
            assertNull(comments[0].parentId)
            assertEquals("1", comments[1].parentId)
            assertTrue(comments[1].resolved)
            gateway.closeSession(SessionId("commented"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun slideViews_areWhatTheEngineReportsAndAlwaysChangeByWayOfTheSlides() = runTest {
        val slides = listOf("Intro", "End")
        var hidden = false
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.PRESENTATION
            partNamesByIndex.addAll(slides)
            partHashesByIndex.addAll(listOf("h-0", "h-1"))
            currentPart = 0
            reportedSize = longArrayOf(15_874L, 8_929L)
            var engineMode = 0
            onGetPartInfo = { index ->
                val visible = if (hidden && index == 1 && engineMode == 0) 0 else 1
                """{"visible":"$visible","mode":"$engineMode","hash":"id-$index"}"""
            }
            onSetPartMode = { engineMode = if (it == 1) 2 else 0 }
            onPostUno = { command ->
                fun show(mode: Int, names: List<String>) {
                    engineMode = mode
                    partNamesByIndex.clear()
                    partNamesByIndex.addAll(names)
                }
                when (command) {
                    ".uno:SlideMasterPage" -> show(1, listOf("Default"))
                    ".uno:NormalMultiPaneGUI" -> show(0, slides)
                    ".uno:HideSlide" -> hidden = true
                }
            }
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val odp = tempFolder.newFile("views.odp").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }
        val id = SessionId("sess-views")

        gateway.events.test {
            suspend fun nextParts() = (awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged)
                .also { assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles) }
            val session = gateway.openSession(
                sessionId = id,
                workingFilePath = odp.absolutePath,
                displayName = "views.odp",
                mimeType = "application/vnd.oasis.opendocument.presentation",
                originUriRaw = odp.toURI().toString(),
            ).getOrThrow()
            assertEquals(listOf("id-0", "id-1"), session.parts.map { it.pageId })
            assertTrue(awaitItem() is LokCallbackEvent.ContextChanged)

            gateway.postUnoCommand(id, ViewId(0), UnoCommand.IMPRESS_HIDE_SLIDE)
            assertEquals(listOf(true, false), nextParts().parts.map { it.isVisible })

            gateway.setSlideViewMode(id, SlideViewMode.MASTER).getOrThrow()
            val masters = nextParts()
            assertEquals(SlideViewMode.MASTER, masters.slideViewMode)
            assertEquals(listOf("Default"), masters.parts.map { it.name })

            fakeBackend.commandOrder.clear()
            gateway.setSlideViewMode(id, SlideViewMode.NOTES).getOrThrow()
            val notes = nextParts()
            assertEquals(SlideViewMode.NOTES, notes.slideViewMode)
            assertEquals("the hidden slide is still known", listOf(true, false), notes.parts.map { it.isVisible })
            assertEquals(
                listOf("UNO:.uno:NormalMultiPaneGUI", "PARTMODE:1"),
                fakeBackend.commandOrder.filter { it.startsWith("UNO") || it.startsWith("PARTMODE") },
            )

            gateway.setSlideViewMode(id, SlideViewMode.NORMAL).getOrThrow()
            assertEquals(SlideViewMode.NORMAL, nextParts().slideViewMode)
            gateway.closeSession(id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun sheetSizesAndProtection_areReadOnOpeningAndAgainAfterEditsAndSheetSwitches() = runTest {
        fun geometry(width: Int) =
            """{"columns":{"sizes":"$width:16383","hidden":"0:16383"},"rows":{"sizes":"256:1048575","hidden":"0:1048575"}}"""
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex.addAll(listOf("Sheet1", "Sheet2"))
            partHashesByIndex.addAll(listOf("h-0", "h-1"))
            currentPart = 0
            reportedSize = longArrayOf(20_000L, 20_000L)
            onGetPartInfo = { index -> """{"visible":"1","protected":"$index"}""" }
            commandValuesResponses[SheetGeometryParser.COMMAND] = geometry(1280)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val ods = tempFolder.newFile("sizes.ods").apply { writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04)) }
        val id = SessionId("sess-sizes")

        gateway.events.test {
            suspend fun nextWidth(): Long? {
                while (true) {
                    val event = awaitItem()
                    if (event is LokCallbackEvent.DocumentSizeOrPartsChanged) return event.sheetGeometry?.columns?.first()?.sizeTwips
                }
            }
            val session = gateway.openSession(
                sessionId = id,
                workingFilePath = ods.absolutePath,
                displayName = "sizes.ods",
                mimeType = "application/vnd.oasis.opendocument.spreadsheet",
                originUriRaw = ods.toURI().toString(),
            ).getOrThrow()
            assertEquals(listOf(false, true), session.parts.map { it.isProtected })
            assertEquals(1280L, nextWidth())

            fakeBackend.commandValuesResponses[SheetGeometryParser.COMMAND] = geometry(2000)
            gateway.postUnoCommand(id, ViewId(0), UnoCommand.CALC_COLUMN_WIDTH, mapOf("ColumnWidth" to UnoArgValue.UnsignedInt32(3528)))
            assertEquals(2000L, nextWidth())

            // Changed by the engine itself (a row height fitted to its text): only a header callback tells.
            fakeBackend.commandValuesResponses[SheetGeometryParser.COMMAND] = geometry(2400)
            fakeBackend.emitNativeCallback("sess-sizes", 0, LokCallbackType.INVALIDATE_HEADER, "column")
            assertEquals(2400L, nextWidth())

            fakeBackend.commandValuesResponses[SheetGeometryParser.COMMAND] = null
            gateway.selectPart(id, 1).getOrThrow()
            assertNull("never the sizes of the sheet before", nextWidth())
            gateway.closeSession(id)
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
            gateway.postUnoCommand(
                session.sessionId,
                ViewId(0),
                UnoCommand.CALC_INSERT_SHEET,
                mapOf("Name" to UnoArgValue.Str("Forecast"), "Index" to UnoArgValue.Int32(4)),
            )
            val afterInsert = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(4, afterInsert.parts.size)
            assertEquals("Forecast", afterInsert.parts[3].name)
            assertEquals(3, afterInsert.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            // JSDialog action forwards session's docHandle + windowId + widget type.
            gateway.sendJsDialogAction(session.sessionId, ViewId(0), "77", "ok", "click", widgetType = "pushbutton")
            assertEquals(1, fakeBackend.dialogEvents.size)
            assertTrue(fakeBackend.dialogEvents[0].startsWith("101:77:"))
            assertTrue(fakeBackend.dialogEvents[0].contains("\"type\":\"pushbutton\""))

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

    @Test
    fun openSession_closesNativeHandleWhenPostOpenQueryThrows() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            throwOnGetDocumentSize = true
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())

        val result = openTextSession(gateway, "post-open-fail")
        assertTrue(result.isFailure)
        assertEquals(listOf(101L), fakeBackend.closedHandles)
    }

    @Test
    fun openSession_closesNativeHandleWhenCallerCancelsMidLoad() = runTest {
        val openEntered = CountDownLatch(1)
        val openProceed = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            onOpenDocumentBlock = {
                openEntered.countDown()
                assertTrue(openProceed.await(5, TimeUnit.SECONDS))
            }
            onCloseDocument = { closedLatch.countDown() }
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val file = tempFolder.newFile("cancel_open.txt").apply { writeText("Hello") }

        var caughtCancellation = false
        val openJob = launch(Dispatchers.Default) {
            try {
                gateway.openSession(
                    sessionId = SessionId("cancel-mid-open"),
                    workingFilePath = file.absolutePath,
                    displayName = "cancel_open.txt",
                    mimeType = "text/plain",
                    originUriRaw = file.toURI().toString(),
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
        }
        assertTrue("openDocument did not start", withContext(Dispatchers.IO) { openEntered.await(5, TimeUnit.SECONDS) })
        openJob.cancel()
        openProceed.countDown()
        openJob.join()

        assertTrue(caughtCancellation)
        assertTrue("Cancelled openSession must still close its native handle", withContext(Dispatchers.IO) { closedLatch.await(5, TimeUnit.SECONDS) })
        assertEquals(listOf(101L), fakeBackend.closedHandles)
    }

    @Test
    fun documentCommands_runInStrictFifoOrderAcrossUnoKeyTouchPartSaveAndClose() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            partNamesByIndex.addAll(listOf("Sheet1", "Sheet2"))
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = openTextSession(gateway, "fifo-order").getOrThrow()

        // Hold the engine thread while queuing every document-mutating/lifecycle call in sequence.
        val blockerEntered = CountDownLatch(1)
        val blockerRelease = CountDownLatch(1)
        fakeBackend.onTrimMemory = {
            blockerEntered.countDown()
            assertTrue(blockerRelease.await(5, TimeUnit.SECONDS))
        }
        val blockerJob = launch(Dispatchers.Default) { gateway.trimNativeMemory(5) }
        assertTrue(withContext(Dispatchers.IO) { blockerEntered.await(5, TimeUnit.SECONDS) })

        // Enqueue strictly in order: UNO(Bold) -> Key('a') -> Touch(DOWN) -> SelectPart(1) -> Save -> Close.
        val jobs = mutableListOf<kotlinx.coroutines.Job>()
        fun queueStep(expectedPending: Int, block: suspend () -> Unit) {
            jobs += launch(Dispatchers.Default) { block() }
            while (dispatcher.pendingCount() < expectedPending) {
                Thread.yield()
            }
        }
        queueStep(1) { gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.BOLD) }
        queueStep(2) { gateway.postKeyEvent(session.sessionId, ViewId(0), LokEngineGateway.KeyAction.PRESS, 'a'.code, 0) }
        queueStep(3) { gateway.postTouchEvent(session.sessionId, ViewId(0), LokEngineGateway.TouchAction.DOWN, Twip(10), Twip(20)) }
        queueStep(4) { gateway.selectPart(session.sessionId, 1) }
        queueStep(5) { gateway.saveWorkingCopy(session.sessionId) }
        queueStep(6) { gateway.closeSession(session.sessionId) }

        blockerRelease.countDown()
        blockerJob.join()
        jobs.forEach { it.join() }

        assertEquals(
            listOf("UNO:.uno:Bold", "KEY:97", "MOUSE:0", "PART:1", "SAVE", "CLOSE:101"),
            fakeBackend.commandOrder,
        )
    }

    @Test
    fun postUnoCommand_neverForwardsDialogCommandsTheBundledEngineCannotBuild() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply { mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = openTextSession(gateway, "dialog-guard").getOrThrow()

        // Always-dialog commands and bare arg-dependent commands are dropped before the engine.
        gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.FONT_DIALOG)
        gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.HYPERLINK_DIALOG)
        gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.INSERT_TABLE)
        gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.INSERT_SYMBOL)
        // The same arg-dependent commands with their arguments, and plain commands, go through.
        gateway.postUnoCommand(
            session.sessionId,
            ViewId(0),
            UnoCommand.INSERT_TABLE,
            mapOf("Columns" to UnoArgValue.Int32(3), "Rows" to UnoArgValue.Int32(2)),
        )
        gateway.postUnoCommand(
            session.sessionId,
            ViewId(0),
            UnoCommand.INSERT_SYMBOL,
            mapOf("Symbols" to UnoArgValue.Str("©")),
        )
        gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.BOLD)

        assertEquals(
            listOf("UNO:.uno:InsertTable", "UNO:.uno:InsertSymbol", "UNO:.uno:Bold"),
            fakeBackend.commandOrder.filter { it.startsWith("UNO:") },
        )
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun openSession_propagatesReadOnlyOptionAndHonorsNativeReadOnlyFlag() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            nativeReadOnly = false
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val file1 = tempFolder.newFile("ro_flag.txt").apply { writeText("Hello") }
        val explicitRo = gateway.openSession(
            sessionId = SessionId("ro-1"),
            workingFilePath = file1.absolutePath,
            displayName = "ro_flag.txt",
            mimeType = "text/plain",
            originUriRaw = file1.toURI().toString(),
            readOnly = true,
        ).getOrThrow()
        assertTrue(explicitRo.isReadOnly)
        assertEquals(listOf(true), fakeBackend.openReadOnlyFlags)

        // Simulate LibreOffice opening a modify-password-protected doc read-only on nullptr answer.
        fakeBackend.nativeReadOnly = true
        val file2 = tempFolder.newFile("ro_modify_pw.txt").apply { writeText("Hello") }
        val nativeRo = gateway.openSession(
            sessionId = SessionId("ro-2"),
            workingFilePath = file2.absolutePath,
            displayName = "ro_modify_pw.txt",
            mimeType = "text/plain",
            originUriRaw = file2.toURI().toString(),
            readOnly = false,
        ).getOrThrow()
        assertTrue("Native read-only fallback must mark session read-only", nativeRo.isReadOnly)
        assertEquals(listOf(true, false), fakeBackend.openReadOnlyFlags)
    }

    @Test
    fun closeSession_completesEvenWhenCallerIsCancelled_andClosedRecordRejectsStaleHandle() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = openTextSession(gateway, "cancel-close").getOrThrow()

        val blockerEntered = CountDownLatch(1)
        val blockerRelease = CountDownLatch(1)
        val closedLatch = CountDownLatch(1)
        fakeBackend.onTrimMemory = {
            blockerEntered.countDown()
            assertTrue(blockerRelease.await(5, TimeUnit.SECONDS))
        }
        fakeBackend.onCloseDocument = { closedLatch.countDown() }

        val blockerJob = launch(Dispatchers.Default) { gateway.trimNativeMemory(10) }
        assertTrue(withContext(Dispatchers.IO) { blockerEntered.await(5, TimeUnit.SECONDS) })

        val closeJob = launch(Dispatchers.Default) {
            gateway.closeSession(session.sessionId)
        }
        while (dispatcher.pendingCount() < 1) {
            Thread.yield()
        }
        closeJob.cancel()
        blockerRelease.countDown()

        blockerJob.join()
        closeJob.join()

        assertTrue(withContext(Dispatchers.IO) { closedLatch.await(5, TimeUnit.SECONDS) })
        assertEquals(listOf(101L), fakeBackend.closedHandles)

        // Also verify LokSessionRecord rejects any queued background work that captured a record before close.
        val record = LokSessionRecord(
            nativeHandle = 999L,
            workingFilePath = "/tmp/doc.odt",
            family = DocumentFamily.WRITER,
            sizeTwips = com.libreproject.core.model.TwipRect.A4_PAGE,
            parts = emptyList(),
        )
        assertEquals(999L, record.markClosed())
        val closedAccess = runCatching { record.docHandle }
        assertTrue(closedAccess.isFailure)
    }

    @Test
    fun renderedTile_isNumberedBeforeItsPaintSoOnlyLaterInvalidationsMakeItStale() = runTest {
        val fakeBackend = FakeLokNativeBackend()
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val csv = tempFolder.newFile("order.csv").apply { writeText("A,B\n1,2") }
        fun invalidate() = fakeBackend.emitNativeCallback("order", 0, LokCallbackType.INVALIDATE_TILES, "0, 0, 100, 100, 0")
        val key = TileKey(ViewId(0), 0, 1000, TwipRect(Twip.ZERO, Twip.ZERO, Twip(3840L), Twip(3840L)), 256)
        // The fake engine never touches the pixels, and the JVM has no real Bitmap to give it.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val bitmap = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, android.graphics.Bitmap::class.java) as android.graphics.Bitmap

        gateway.openSession(
            sessionId = SessionId("order"),
            workingFilePath = csv.absolutePath,
            displayName = "order.csv",
            mimeType = "text/csv",
            originUriRaw = csv.toURI().toString(),
        ).getOrThrow()
        gateway.events.test {
            invalidate()
            val beforePaint = (awaitItem() as LokCallbackEvent.InvalidateTiles).sequence
            fakeBackend.onPaintTile = ::invalidate
            val paintedAt = gateway.renderTileToBitmap(SessionId("order"), key, bitmap).getOrThrow()
            val duringPaint = (awaitItem() as LokCallbackEvent.InvalidateTiles).sequence

            assertTrue("Already shown by the tile", beforePaint <= paintedAt)
            assertTrue("May be missing from the tile", duringPaint > paintedAt)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun invalidateTilesCallback_parsesPartIndexFromFiveTupleEmptyPartAndLegacyPayloads() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex += listOf("Sheet1", "Sheet2", "Sheet3", "Sheet4")
            partHashesByIndex += listOf("h0", "h1", "h2", "h3")
            currentPart = 1
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val file = tempFolder.newFile("book.ods").apply { writeText("stub") }

        gateway.events.test {
            val session = gateway.openSession(
                sessionId = SessionId("inv-part"),
                workingFilePath = file.absolutePath,
                displayName = "book.ods",
                mimeType = "application/vnd.oasis.opendocument.spreadsheet",
                originUriRaw = file.toURI().toString(),
            ).getOrThrow()
            awaitItem() // initial ContextChanged

            // 5-tuple & 6-tuple payloads carry explicit part index.
            fakeBackend.emitNativeCallback("inv-part", 0, 0, "100, 200, 300, 400, 2")
            val ev5 = awaitItem() as LokCallbackEvent.InvalidateTiles
            assertEquals(2, ev5.partIndex)
            assertEquals(TwipRect(Twip(100), Twip(200), Twip(300), Twip(400)), ev5.dirtyRect)

            fakeBackend.emitNativeCallback("inv-part", 0, 0, "10, 20, 30, 40, 3, 0")
            val ev6 = awaitItem() as LokCallbackEvent.InvalidateTiles
            assertEquals(3, ev6.partIndex)
            assertEquals(TwipRect(Twip(10), Twip(20), Twip(30), Twip(40)), ev6.dirtyRect)

            // EMPTY with explicit part invalidates that whole part.
            fakeBackend.emitNativeCallback("inv-part", 0, 0, "EMPTY, 3")
            val evEmptyPart = awaitItem() as LokCallbackEvent.InvalidateTiles
            assertEquals(3, evEmptyPart.partIndex)
            assertNull(evEmptyPart.dirtyRect)

            // Negative part (-1 in Writer) and legacy 4-tuple fall back to currentPartIndex (1).
            fakeBackend.emitNativeCallback("inv-part", 0, 0, "50, 60, 70, 80, -1")
            val evNegPart = awaitItem() as LokCallbackEvent.InvalidateTiles
            assertEquals(1, evNegPart.partIndex)

            fakeBackend.emitNativeCallback("inv-part", 0, 0, "50, 60, 70, 80")
            val evLegacy = awaitItem() as LokCallbackEvent.InvalidateTiles
            assertEquals(1, evLegacy.partIndex)

            gateway.closeSession(session.sessionId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun defaultSaveWorkingCopy_stagesToSiblingTempFileAndPreservesOriginalOnFailure() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.TEXT
            partNamesByIndex += "Page 1"
            partHashesByIndex += "h0"
            currentPart = 0
            saveAsPayload = "UPDATED-ATOMIC-CONTENT"
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val working = tempFolder.newFile("contract.odt").apply { writeText("ORIGINAL-CONTENT") }

        val session = gateway.openSession(
            sessionId = SessionId("atomic-save"),
            workingFilePath = working.absolutePath,
            displayName = "contract.odt",
            mimeType = "application/vnd.oasis.opendocument.text",
            originUriRaw = working.toURI().toString(),
        ).getOrThrow()

        // 1. Default save writes to a sibling .save_*.odt staging file, NEVER directly over working file, then swaps atomically.
        val ok = gateway.saveWorkingCopy(session.sessionId)
        assertTrue(ok.isSuccess)
        assertEquals("UPDATED-ATOMIC-CONTENT", working.readText())
        val recordedTarget = fakeBackend.savedTargets.single().substringBefore('|')
        assertTrue("staging target must be a sibling .odt file", recordedTarget.endsWith(".odt"))
        assertTrue("staging target must not equal open working path", recordedTarget != working.absolutePath)
        assertFalse("staging file must be moved/cleaned after save", java.io.File(recordedTarget).exists())

        // 2. If native saveAs fails mid-write, working file remains intact and temp staging file is cleaned up.
        fakeBackend.saveAsResult = false
        fakeBackend.saveAsPayload = "CORRUPT-PARTIAL"
        val failed = gateway.saveWorkingCopy(session.sessionId)
        assertTrue(failed.isFailure)
        assertEquals("UPDATED-ATOMIC-CONTENT", working.readText())
        val leftoverTemps = working.parentFile!!.listFiles().orEmpty().filter { it.name.startsWith(".save_") }
        assertTrue("no leftover staging files after failed save", leftoverTemps.isEmpty())

        gateway.closeSession(session.sessionId)
    }

    @Test
    fun tsvDocument_opensWithItsOwnOptionsAndKeepsItsFormatWhenSaved() = runTest {
        val cp949 = java.nio.charset.Charset.forName("windows-949")
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex += "Sheet1"
            partHashesByIndex += "h0"
            currentPart = 0
            // What the engine writes without options: UTF-8 with commas.
            saveAsPayload = "이름,금액\n서울,2\n"
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val working = tempFolder.newFile("list.tsv").apply { writeBytes("이름\t금액\r\n서울\t1\r\n".toByteArray(cp949)) }
        val session = gateway.openSession(
            sessionId = SessionId("tsv"),
            workingFilePath = working.absolutePath,
            displayName = "list.tsv",
            mimeType = "text/tab-separated-values",
            originUriRaw = working.toURI().toString(),
        ).getOrThrow()
        assertEquals(DelimitedTextFormat.detect(working)!!.loadOptions(), fakeBackend.openLoadOptions.single())

        gateway.saveWorkingCopy(session.sessionId).getOrThrow()
        assertTrue("the engine does not know the tsv extension", fakeBackend.savedTargets.last().endsWith("|csv"))
        assertEquals("이름\t금액\r\n서울\t2\r\n", working.readBytes().toString(cp949))

        // Explicit CSV export from an existing CSV/TSV preserves its encoding & separator (issue #15).
        val export = java.io.File(tempFolder.root, "copy.csv")
        gateway.saveWorkingCopy(session.sessionId, exportFormatFilter = "csv", targetPath = export.path).getOrThrow()
        assertEquals("이름\t금액\r\n서울\t2\r\n", export.readBytes().toString(cp949))

        // Explicit CSV export with user options (G6) applies chosen encoding & separator.
        val customExport = java.io.File(tempFolder.root, "custom.csv")
        gateway.exportCsv(
            session.sessionId,
            customExport.path,
            com.libreproject.core.model.CsvExportOptions(
                encoding = com.libreproject.core.model.CsvExportEncoding.UTF8_BOM,
                separator = com.libreproject.core.model.CsvExportSeparator.SEMICOLON,
            ),
        ).getOrThrow()
        val bomBytes = customExport.readBytes()
        assertTrue(bomBytes.size >= 3 && bomBytes[0] == 0xEF.toByte() && bomBytes[1] == 0xBB.toByte() && bomBytes[2] == 0xBF.toByte())
        assertEquals("이름;금액\n서울;2\n", String(bomBytes, 3, bomBytes.size - 3, Charsets.UTF_8))

        // New CSV export from a non-CSV spreadsheet defaults to UTF-8 with BOM so Excel reads Korean cleanly.
        val odsWorking = tempFolder.newFile("book.ods").apply { writeText("ods") }
        val odsSession = gateway.openSession(
            sessionId = SessionId("ods-csv"),
            workingFilePath = odsWorking.absolutePath,
            displayName = "book.ods",
            mimeType = "application/vnd.oasis.opendocument.spreadsheet",
            originUriRaw = odsWorking.toURI().toString(),
        ).getOrThrow()
        val newCsv = java.io.File(tempFolder.root, "from_ods.csv")
        gateway.saveWorkingCopy(odsSession.sessionId, exportFormatFilter = "csv", targetPath = newCsv.path).getOrThrow()
        val newCsvBytes = newCsv.readBytes()
        assertTrue(newCsvBytes.size >= 3 && newCsvBytes[0] == 0xEF.toByte() && newCsvBytes[1] == 0xBB.toByte() && newCsvBytes[2] == 0xBF.toByte())
        assertEquals("이름,금액\n서울,2\n", String(newCsvBytes, 3, newCsvBytes.size - 3, Charsets.UTF_8))
        gateway.closeSession(odsSession.sessionId)
        gateway.closeSession(session.sessionId)
    }

    private val oldFormula = """<math xmlns="http://www.w3.org/1998/Math/MathML"><semantics><mi>x</mi>""" +
        """<annotation encoding="StarMath 5.0">x</annotation></semantics></math>"""

    private suspend fun DefaultLokEngineGateway.openFormula(file: java.io.File, readOnly: Boolean = false) = openSession(
        sessionId = SessionId("odf"),
        workingFilePath = file.absolutePath,
        displayName = "f.odf",
        mimeType = "application/vnd.oasis.opendocument.formula",
        originUriRaw = file.toURI().toString(),
        readOnly = readOnly,
    )

    private fun formulaFile(): java.io.File = tempFolder.newFile("document-1.odf").also { file ->
        OdfPackage.write(file, OdfFormats.MIME_ODF, listOf(OdfPackage.Entry("content.xml", oldFormula.toByteArray())))
    }

    @Test
    fun formulaDocument_isShownThroughAWriterPageAndSavedByTheApp() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.TEXT
            nativeReadOnly = true
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val working = formulaFile()
        val session = gateway.openFormula(working).getOrThrow()

        assertEquals(DocumentFamily.MATH, session.family)
        assertFalse("only the page around the formula is read-only", session.isReadOnly)
        assertEquals("x", gateway.formulaMarkup(session.sessionId))
        assertTrue(fakeBackend.openedFiles.single().first.endsWith(".odt"))
        assertEquals(listOf(true), fakeBackend.openReadOnlyFlags)
        assertEquals("the page is not left on disk", listOf(working.name), working.parentFile!!.list()!!.toList())

        // Typed text is saved even before it is painted.
        gateway.setFormulaMarkup(session.sessionId, "x over y", redraw = false).getOrThrow()
        assertEquals(1, fakeBackend.openedFiles.size)
        gateway.saveWorkingCopy(session.sessionId).getOrThrow()
        assertEquals("x over y", FormulaDocument.read(working)!!.markup)
        assertTrue("the engine refuses to save a formula", fakeBackend.savedTargets.isEmpty())

        gateway.setFormulaMarkup(session.sessionId, "x over z", redraw = true).getOrThrow()
        assertEquals(2, fakeBackend.openedFiles.size)
        assertEquals("the old page is closed", 1, fakeBackend.closedHandles.size)

        // A PDF shows what was typed last.
        gateway.setFormulaMarkup(session.sessionId, "x + z", redraw = false).getOrThrow()
        val pdf = java.io.File(tempFolder.root, "f.pdf")
        gateway.saveWorkingCopy(session.sessionId, exportFormatFilter = "pdf", targetPath = pdf.path).getOrThrow()
        assertEquals(3, fakeBackend.openedFiles.size)
        assertTrue(fakeBackend.savedTargets.single().endsWith("|pdf"))

        gateway.closeSession(session.sessionId)
        assertEquals("every page is closed", 3, fakeBackend.closedHandles.toSet().size)
    }

    @Test
    fun formulaDocument_ignoresInputAndReportsOfThePageAroundIt() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply { mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        gateway.events.test {
            // The page reports while it is still loading, before the session is known.
            fakeBackend.onOpenDocumentBlock = {
                fakeBackend.emitNativeCallback("odf", 0, LokCallbackType.STATE_CHANGED, ".uno:ModifiedStatus=true")
            }
            val session = gateway.openFormula(formulaFile()).getOrThrow()
            assertEquals(EditingContext.EMBEDDED_MATH, (awaitItem() as LokCallbackEvent.ContextChanged).context)

            fakeBackend.emitNativeCallback("odf", 0, LokCallbackType.CONTEXT_CHANGED, "com.sun.star.text.TextDocument Text")
            fakeBackend.emitNativeCallback("odf", 0, LokCallbackType.INVALIDATE_TILES, "0, 0, 100, 100, 0")
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)

            gateway.postUnoCommand(session.sessionId, ViewId(0), UnoCommand.UNDO)
            gateway.postKeyEvent(session.sessionId, ViewId(0), LokEngineGateway.KeyAction.PRESS, 'a'.code, 0)
            gateway.postTouchEvent(session.sessionId, ViewId(0), LokEngineGateway.TouchAction.DOWN, Twip(1), Twip(1))
            assertTrue(fakeBackend.commandOrder.toString(), fakeBackend.commandOrder.isEmpty())
            gateway.closeSession(session.sessionId)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun formulaThatCannotBeRedrawn_isKeptAndTheOldPageStays() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply { mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val working = formulaFile()
        val session = gateway.openFormula(working).getOrThrow()

        fakeBackend.openResults += 0L
        assertTrue(gateway.setFormulaMarkup(session.sessionId, "y", redraw = true).isFailure)
        assertTrue(fakeBackend.closedHandles.isEmpty())
        gateway.saveWorkingCopy(session.sessionId).getOrThrow()
        assertEquals("y", FormulaDocument.read(working)!!.markup)
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun readOnlyFormula_isNotChanged() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply { mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = gateway.openFormula(formulaFile(), readOnly = true).getOrThrow()
        assertTrue(session.isReadOnly)
        assertTrue(gateway.setFormulaMarkup(session.sessionId, "y", redraw = false).isFailure)
        assertEquals("x", gateway.formulaMarkup(session.sessionId))
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun documentTheEngineCanNeitherPaintNorSave_failsToOpenInsteadOfShowingAnEmptyPage() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.OTHER
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        // E.g. a formula encrypted by another program: its content.xml is not readable.
        val encrypted = tempFolder.newFile("encrypted.odf").apply { writeText("not a package") }
        assertTrue(gateway.openFormula(encrypted).isFailure)
        assertEquals("closed again", 1, fakeBackend.closedHandles.size)
    }

    @Test
    fun nonDelimitedDocument_opensWithoutLoadOptions() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply { mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val working = tempFolder.newFile("memo.odt").apply { writeText("a,b") }
        gateway.openSession(
            sessionId = SessionId("odt"),
            workingFilePath = working.absolutePath,
            displayName = "memo.odt",
            mimeType = "application/vnd.oasis.opendocument.text",
            originUriRaw = working.toURI().toString(),
        ).getOrThrow()
        assertEquals(listOf<String?>(null), fakeBackend.openLoadOptions)
    }

    @Test
    fun engineFailure_listsEveryFailedStepOnceAndIsNeverEmpty() {
        assertEquals(
            "Unpacking the engine's files failed\nnss3 not found\nhook returned null",
            describeEngineFailure(assetsUnpacked = false, loadFailure = "nss3 not found", startFailure = "hook returned null"),
        )
        assertEquals("same", describeEngineFailure(assetsUnpacked = true, loadFailure = "same", startFailure = "same"))
        assertEquals("Unknown error", describeEngineFailure(assetsUnpacked = true, loadFailure = null, startFailure = ""))
    }

    @Test
    fun lastInitDiagnostic_surfacesNativeFallbackReason() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
            initDiagnostic = "dlopen(liblo-native-code.so) failed: library not found"
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        assertEquals("dlopen(liblo-native-code.so) failed: library not found", gateway.lastInitDiagnostic)
    }

    @Test
    fun selectPart_preservesCalcCellCursorEmittedSynchronouslyDuringSetPart() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex.addAll(listOf("Sheet1", "Sheet2"))
            partHashesByIndex.addAll(listOf("h1", "h2"))
            currentPart = 0
            reportedSize = longArrayOf(22_000L, 18_000L)
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val sheetFile = tempFolder.newFile("calc_sync_cursor.ods").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val session = gateway.openSession(
            sessionId = SessionId("sess-calc-sync"),
            workingFilePath = sheetFile.absolutePath,
            displayName = "calc_sync_cursor.ods",
            mimeType = "application/vnd.oasis.opendocument.spreadsheet",
            originUriRaw = sheetFile.toURI().toString(),
        ).getOrThrow()

        // Existing cursor on Sheet1 (B2)
        fakeBackend.emitNativeCallback(
            "sess-calc-sync",
            0,
            LokCallbackType.CELL_CURSOR,
            "1280, 256, 1280, 256, 1, 1",
        )

        // When switching to Sheet2, LibreOffice synchronously emits Sheet2's A1 cell cursor.
        fakeBackend.onSetPart = { partIndex ->
            if (partIndex == 1) {
                fakeBackend.emitNativeCallback(
                    "sess-calc-sync",
                    0,
                    LokCallbackType.CELL_CURSOR,
                    "0, 0, 1280, 256, 0, 0",
                )
            }
        }

        gateway.events.test {
            gateway.selectPart(session.sessionId, 1).getOrThrow()
            val received = mutableListOf<LokCallbackEvent>()
            received += awaitItem()
            received += awaitItem()
            received += awaitItem()
            expectNoEvents()

            val selectionEvents = received.filterIsInstance<LokCallbackEvent.SelectionChanged>()
            assertEquals(1, selectionEvents.size)
            val cursor = requireNotNull(selectionEvents.single().overlay.cellCursor)
            assertEquals("A1", cursor.addressLabel)
            assertEquals(0, cursor.column)
            assertEquals(0, cursor.row)
            cancelAndIgnoreRemainingEvents()
        }
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun selectPart_queriesCalcCellCursorFallbackWhenSetPartEmitsNoCursorCallback() = runTest {
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex.addAll(listOf("Sheet1", "Sheet2"))
            partHashesByIndex.addAll(listOf("h1", "h2"))
            currentPart = 0
            reportedSize = longArrayOf(22_000L, 18_000L)
            commandValuesResponses[".uno:CellCursor"] = "2560, 512, 1280, 256, 2, 2"
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val sheetFile = tempFolder.newFile("calc_fallback_cursor.ods").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val session = gateway.openSession(
            sessionId = SessionId("sess-calc-fallback"),
            workingFilePath = sheetFile.absolutePath,
            displayName = "calc_fallback_cursor.ods",
            mimeType = "application/vnd.oasis.opendocument.spreadsheet",
            originUriRaw = sheetFile.toURI().toString(),
        ).getOrThrow()

        // Existing cursor on Sheet1
        fakeBackend.emitNativeCallback(
            "sess-calc-fallback",
            0,
            LokCallbackType.CELL_CURSOR,
            "0, 0, 1280, 256, 0, 0",
        )

        gateway.events.test {
            gateway.selectPart(session.sessionId, 1).getOrThrow()
            assertTrue(awaitItem() is LokCallbackEvent.DocumentSizeOrPartsChanged)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)
            val selectionEvent = awaitItem() as LokCallbackEvent.SelectionChanged
            expectNoEvents()

            val cursor = requireNotNull(selectionEvent.overlay.cellCursor)
            assertEquals("C3", cursor.addressLabel)
            assertEquals(2, cursor.column)
            assertEquals(2, cursor.row)
            assertEquals(2560L, cursor.bounds.x.value)
            cancelAndIgnoreRemainingEvents()
        }
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun movePart_selectsSingleSlideMovesUsingAfterSemanticsAndRefreshesParts() = runTest {
        val sampleFile = tempFolder.newFile("deck.odp").apply { writeText("deck") }
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.PRESENTATION
            partNamesByIndex += listOf("Slide 1", "Slide 2", "Slide 3")
            partHashesByIndex += listOf("h0", "h1", "h2")
            currentPart = 0
            reportedSize = longArrayOf(15_874L, 8_929L)
            onMoveSelectedParts = { position, _ ->
                // Simulate moving Slide 3 (idx 2) before Slide 1 (position = -1) or Slide 1 (idx 0) after Slide 3 (position = 2).
                val selectedIdx = lastSelectedPartIndex
                if (selectedIdx in partNamesByIndex.indices) {
                    val movedName = partNamesByIndex.removeAt(selectedIdx)
                    val movedHash = partHashesByIndex.removeAt(selectedIdx)
                    val insertAt = if (position < 0) 0 else position.coerceIn(0, partNamesByIndex.size)
                    partNamesByIndex.add(insertAt, movedName)
                    partHashesByIndex.add(insertAt, movedHash)
                }
            }
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = gateway.openSession(
            sessionId = SessionId("s-move"),
            workingFilePath = sampleFile.absolutePath,
            displayName = "deck.odp",
            mimeType = "application/vnd.oasis.opendocument.presentation",
            originUriRaw = sampleFile.toURI().toString(),
        ).getOrThrow()

        // Moving later: 0 -> 2 expects moveSelectedParts(position = 2, duplicate = false).
        gateway.events.test {
            gateway.movePart(session.sessionId, fromIndex = 0, toIndex = 2).getOrThrow()
            val partsEvt = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(listOf("Slide 2", "Slide 3", "Slide 1"), partsEvt.parts.map { it.name })
            assertEquals(2, partsEvt.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf("MOVE:2:false"), fakeBackend.partMoveCalls)
        assertEquals(
            listOf("SELECT:0:0", "SELECT:1:0", "SELECT:2:0", "SELECT:0:1"),
            fakeBackend.partSelectCalls,
        )

        // Moving earlier: 2 -> 0 expects moveSelectedParts(position = -1, duplicate = false).
        fakeBackend.partSelectCalls.clear()
        fakeBackend.partMoveCalls.clear()
        gateway.events.test {
            gateway.movePart(session.sessionId, fromIndex = 2, toIndex = 0).getOrThrow()
            val partsEvt = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(listOf("Slide 1", "Slide 2", "Slide 3"), partsEvt.parts.map { it.name })
            assertEquals(0, partsEvt.currentPart)
            assertTrue(awaitItem() is LokCallbackEvent.InvalidateTiles)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf("MOVE:-1:false"), fakeBackend.partMoveCalls)
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun setClientZoom_forwardsScaleAndRequeriesCalcCellCursorAndSize() = runTest {
        val sampleFile = tempFolder.newFile("zoom.ods").apply { writeText("sheet") }
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex += "Sheet1"
            partHashesByIndex += "s0"
            currentPart = 0
            reportedSize = longArrayOf(22_000L, 18_000L)
            commandValuesResponses[".uno:CellCursor"] = """{"commandValues": "2600, 520, 1280, 256, 2, 2"}"""
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = gateway.openSession(
            sessionId = SessionId("s-zoom"),
            workingFilePath = sampleFile.absolutePath,
            displayName = "zoom.ods",
            mimeType = "application/vnd.oasis.opendocument.spreadsheet",
            originUriRaw = sampleFile.toURI().toString(),
        ).getOrThrow()

        // Seed an active cell cursor at 100% zoom, then simulate zoom-dependent rounding change.
        fakeBackend.emitNativeCallback(session.sessionId.value, 0, LokCallbackType.CELL_CURSOR, "2560, 512, 1280, 256, 2, 2")
        fakeBackend.reportedSize = longArrayOf(22_400L, 18_200L)

        gateway.events.test {
            gateway.setClientZoom(session.sessionId, 256, 256, 1920, 1920)
            val sizeEvt = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(Twip(22_400L), sizeEvt.sizeTwips.width)
            val selEvt = awaitItem() as LokCallbackEvent.SelectionChanged
            assertEquals(Twip(2600L), selEvt.overlay.cellCursor?.bounds?.x)
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(listOf("ZOOM:256x256->1920x1920"), fakeBackend.clientViewportCalls)
        gateway.closeSession(session.sessionId)
    }

    @Test
    fun setClientVisibleArea_extendsCalcSheetWhenNearEdgeAndSkipsHeadersWhenMidSheet() = runTest {
        val sampleFile = tempFolder.newFile("scroll.ods").apply { writeText("sheet") }
        val fakeBackend = FakeLokNativeBackend().apply {
            mode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT
            documentType = LokDocumentType.SPREADSHEET
            partNamesByIndex += "Sheet1"
            partHashesByIndex += "s0"
            currentPart = 0
            reportedSize = longArrayOf(20_000L, 15_000L)
            onGetCommandValues = { cmd ->
                if (cmd.startsWith(".uno:ViewRowColumnHeaders?")) {
                    reportedSize = longArrayOf(32_000L, 28_000L)
                    "{}"
                } else {
                    null
                }
            }
        }
        val gateway = DefaultLokEngineGateway(dispatcher, fakeBackend, EmbeddedDocumentParser())
        val session = gateway.openSession(
            sessionId = SessionId("s-vis"),
            workingFilePath = sampleFile.absolutePath,
            displayName = "scroll.ods",
            mimeType = "application/vnd.oasis.opendocument.spreadsheet",
            originUriRaw = sampleFile.toURI().toString(),
        ).getOrThrow()

        // Mid-sheet visible area: forwards setClientVisibleArea without querying headers.
        gateway.setClientVisibleArea(session.sessionId, TwipRect(Twip(0), Twip(0), Twip(4000), Twip(3000)))
        assertEquals(listOf("VIS:0,0,4000,3000"), fakeBackend.clientViewportCalls)
        assertTrue(fakeBackend.queriedCommands.none { it.startsWith(".uno:ViewRowColumnHeaders") })

        // Approaching the bottom-right edge triggers ViewRowColumnHeaders and grows document size.
        gateway.events.test {
            gateway.setClientVisibleArea(session.sessionId, TwipRect(Twip(15_000), Twip(11_500), Twip(4000), Twip(3000)))
            val sizeEvt = awaitItem() as LokCallbackEvent.DocumentSizeOrPartsChanged
            assertEquals(Twip(32_000L), sizeEvt.sizeTwips.width)
            assertEquals(Twip(28_000L), sizeEvt.sizeTwips.height)
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(
            fakeBackend.queriedCommands.any {
                it == ".uno:ViewRowColumnHeaders?x=15000&y=11500&width=4000&height=3000"
            },
        )
        gateway.closeSession(session.sessionId)
    }

    private class FakeLokNativeBackend : LokNativeBackend {
        private var nextHandle = 101L
        val closedHandles = mutableListOf<Long>()
        val trimmedLevels = mutableListOf<Int>()
        val selectionCalls = mutableListOf<String>()
        val partSelectCalls = mutableListOf<String>()
        val partMoveCalls = mutableListOf<String>()
        val clientViewportCalls = mutableListOf<String>()
        val queriedCommands = mutableListOf<String>()
        var lastSelectedPartIndex: Int = -1
        val openedFiles = mutableListOf<Pair<String, ByteArray>>()
        val openPasswords = mutableListOf<String?>()
        val openReadOnlyFlags = mutableListOf<Boolean>()
        val openLoadOptions = mutableListOf<String?>()
        val commandOrder = java.util.Collections.synchronizedList(mutableListOf<String>())
        var nativeReadOnly = false
        var initDiagnostic: String? = null
        var saveAsResult: Boolean = true
        var saveAsPayload: String? = "SAVED-DOC"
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
        val contentControlEvents = mutableListOf<String>()
        var throwOnGetDocumentSize = false
        var onOpenDocumentBlock: (() -> Unit)? = null
        var onCloseDocument: ((Long) -> Unit)? = null
        var onTrimMemory: ((Int) -> Unit)? = null
        var onSetPart: ((Int) -> Unit)? = null
        var onMoveSelectedParts: ((Int, Boolean) -> Unit)? = null
        var onGetCommandValues: ((String) -> String?)? = null
        var onGetPartInfo: ((Int) -> String?)? = null
        var onSetPartMode: ((Int) -> Unit)? = null
        var onPostUno: ((String) -> Unit)? = null
        val commandValuesResponses: MutableMap<String, String?> =
            java.util.Collections.synchronizedMap(mutableMapOf<String, String?>())
        private var cb: ((String, Int, Int, String) -> Unit)? = null

        fun emitNativeCallback(sessionId: String, viewId: Int, callbackType: Int, payload: String) {
            cb?.invoke(sessionId, viewId, callbackType, payload)
        }

        override fun setCallbackListener(listener: (String, Int, Int, String) -> Unit) {
            cb = listener
        }

        override fun initialize(nativeLibDir: String, userProfileDir: String): EngineRuntimeMode = mode

        override fun lastInitDiagnostic(): String? = initDiagnostic

        var onPaintTile: () -> Unit = {}

        override fun paintTileToBitmap(
            docHandle: Long,
            partIndex: Int,
            editMode: Int,
            tilePosXTwips: Long,
            tilePosYTwips: Long,
            tileWidthTwips: Long,
            tileHeightTwips: Long,
            bitmap: android.graphics.Bitmap,
        ): Boolean {
            onPaintTile()
            return true
        }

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
            readOnly: Boolean,
            loadOptions: String?,
            renderOptions: String,
        ): Long {
            lastRenderOptions = renderOptions
            openPasswords += password
            openReadOnlyFlags += readOnly
            openLoadOptions += loadOptions
            openedFiles += java.io.File(filePath).let { it.name to it.readBytes() }
            onOpenDocumentBlock?.invoke()
            return openResults.removeFirstOrNull() ?: nextHandle++
        }

        override fun isDocumentReadOnly(docHandle: Long): Boolean = nativeReadOnly

        override fun getDocumentType(docHandle: Long): Int = documentType
        override fun getPartsCount(docHandle: Long): Int = partNamesByIndex.size.takeIf { it > 0 } ?: -1
        override fun getCurrentPart(docHandle: Long): Int = currentPart
        override fun getPartName(docHandle: Long, partIndex: Int): String? = partNamesByIndex.getOrNull(partIndex)
        override fun getPartHash(docHandle: Long, partIndex: Int): String? = partHashesByIndex.getOrNull(partIndex)
        override fun getDocumentSizeTwips(docHandle: Long): LongArray? {
            if (throwOnGetDocumentSize) throw IllegalStateException("Simulated native metadata failure")
            return reportedSize
        }

        override fun setPart(docHandle: Long, partIndex: Int) {
            commandOrder += "PART:$partIndex"
            currentPart = partIndex
            onSetPart?.invoke(partIndex)
        }
        override fun selectPart(docHandle: Long, partIndex: Int, selectMode: Int) {
            partSelectCalls += "SELECT:$partIndex:$selectMode"
            if (selectMode == 1) lastSelectedPartIndex = partIndex
        }
        override fun moveSelectedParts(docHandle: Long, position: Int, duplicate: Boolean) {
            partMoveCalls += "MOVE:$position:$duplicate"
            onMoveSelectedParts?.invoke(position, duplicate)
        }
        override fun setClientZoom(
            docHandle: Long,
            tilePixelWidth: Int,
            tilePixelHeight: Int,
            tileTwipWidth: Int,
            tileTwipHeight: Int,
        ) {
            clientViewportCalls += "ZOOM:${tilePixelWidth}x${tilePixelHeight}->${tileTwipWidth}x${tileTwipHeight}"
        }
        override fun setClientVisibleArea(docHandle: Long, xTwip: Int, yTwip: Int, widthTwip: Int, heightTwip: Int) {
            clientViewportCalls += "VIS:$xTwip,$yTwip,$widthTwip,$heightTwip"
        }
        var lastRenderOptions = ""
        val selection = mutableMapOf<String, String>()
        val engineClipboard = mutableMapOf<String, String>()
        override fun getTextSelection(docHandle: Long, mimeType: String): String? = selection[mimeType]
        override fun setClipboard(docHandle: Long, mimeTypes: Array<String>, contents: Array<String>): Boolean {
            engineClipboard.clear()
            engineClipboard += mimeTypes.zip(contents)
            return true
        }
        override fun getCommandValues(docHandle: Long, command: String): String? {
            queriedCommands += command
            return onGetCommandValues?.invoke(command) ?: commandValuesResponses[command]
        }
        override fun postUnoCommand(docHandle: Long, command: String, argsJson: String, notifyWhenFinished: Boolean) {
            commandOrder += "UNO:$command"
            onPostUno?.invoke(command)
        }
        override fun getPartInfo(docHandle: Long, partIndex: Int): String? = onGetPartInfo?.invoke(partIndex)
        override fun setPartMode(docHandle: Long, partMode: Int) {
            commandOrder += "PARTMODE:$partMode"
            onSetPartMode?.invoke(partMode)
        }
        override fun postMouseEvent(docHandle: Long, type: Int, xTwip: Int, yTwip: Int, count: Int, buttons: Int, modifier: Int) {
            commandOrder += "MOUSE:$type"
        }
        override fun setTextSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
            selectionCalls += "text:$type:$xTwip:$yTwip"
        }
        override fun setGraphicSelection(docHandle: Long, type: Int, xTwip: Int, yTwip: Int) {
            selectionCalls += "graphic:$type:$xTwip:$yTwip"
        }
        override fun postKeyEvent(docHandle: Long, type: Int, charCode: Int, keyCode: Int) {
            commandOrder += "KEY:$charCode"
        }
        override fun postExtTextInput(docHandle: Long, phase: Int, text: String) = Unit
        override fun sendDialogEvent(docHandle: Long, windowId: Long, argsJson: String) {
            dialogEvents += "$docHandle:$windowId:$argsJson"
        }
        override fun sendContentControlEvent(docHandle: Long, argsJson: String) {
            contentControlEvents += argsJson
        }
        override fun saveAs(docHandle: Long, targetPath: String, formatFilter: String, filterOptions: String): Boolean {
            commandOrder += "SAVE"
            savedTargets += "$targetPath|$formatFilter"
            saveAsPayload?.let { payload ->
                java.io.File(targetPath).apply {
                    parentFile?.mkdirs()
                    writeText(payload)
                }
            }
            return saveAsResult
        }
        override fun trimMemory(level: Int) {
            trimmedLevels += level
            onTrimMemory?.invoke(level)
        }
        override fun closeDocument(docHandle: Long) {
            commandOrder += "CLOSE:$docHandle"
            closedHandles += docHandle
            onCloseDocument?.invoke(docHandle)
        }
    }
}
