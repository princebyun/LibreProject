package com.libreproject.feature.editorshell

import com.libreproject.core.lok.EngineWatchdogStall
import app.cash.turbine.test
import com.libreproject.core.canvas.LokVclKeyCodes
import com.libreproject.core.canvas.LongPressDragPhase
import com.libreproject.core.canvas.SelectionHandleKind
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.TemplateStore
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.MainDispatcherRule
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.data.prefs.AppSettingsSource
import com.libreproject.core.model.AppSettings
import com.libreproject.core.model.CalcCell
import com.libreproject.core.model.CalcFreezeMode
import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.CalcSpreadsheetState
import com.libreproject.core.model.CellCursorState
import com.libreproject.core.model.DocumentComment
import com.libreproject.core.model.ContentControl
import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentOutlineState
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.GraphicSelectionState
import com.libreproject.core.model.ImpressDrawState
import com.libreproject.core.model.InspectorDeckType
import com.libreproject.core.model.JsDialogActionType
import com.libreproject.core.model.JsDialogKind
import com.libreproject.core.model.JsDialogPayload
import com.libreproject.core.model.JsWidgetNode
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.PresentationInkStroke
import com.libreproject.core.model.PresentationStrokePoint
import com.libreproject.core.model.SearchBarState
import com.libreproject.core.model.SelectionOverlayState
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.SyncBadgeState
import com.libreproject.core.model.TextAlignment
import com.libreproject.core.model.TrackedChange
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import com.libreproject.core.model.testing.UnoContract
import com.libreproject.feature.suite.NativeInsertCommands
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

@OptIn(ExperimentalCoroutinesApi::class)
class EditorViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher = mainDispatcherRule.dispatcher

    /** Commands a test sent that the engine would ignore; checked after every test. */
    private val contractViolations = mutableListOf<String>()

    @After
    fun everyCommandSentIsOneTheEngineRuns() {
        assertTrue(contractViolations.joinToString("\n"), contractViolations.isEmpty())
    }

    @Test
    fun openDocument_successTransitionsToReady_andHandlesUnoAndContextEvents() = runTest {
        val sampleFile = tempFolder.newFile("spec.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        advanceUntilIdle()

        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        val session = viewModel.uiState.value.session!!
        assertEquals("spec.odt", session.displayName)

        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.BOLD, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.formattingState.isBold)
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)
    }

    @Test
    fun openDocument_failureTransitionsToFatalErrorState() = runTest {
        val missingFile = File(tempFolder.root, "missing.odt")
        val fakeLok = TestLokGateway(failOpen = true)
        val viewModel = newEditor(missingFile, fakeLok)

        viewModel.open(missingFile)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.loadingPhase is EditorUiState.LoadingPhase.FatalError)
    }

    @Test
    fun backNavigationPriorityChain_dismissesModalThenInspectorThenOleThenClosesActivity() = runTest {
        val sampleFile = tempFolder.newFile("chain.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!

        // Activate inspector + in-place OLE + modal JSDialog simultaneously
        viewModel.onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.NAVIGATOR))
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_CHART))
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.JsDialogUpdated(
                session.sessionId,
                ViewId(0),
                JsDialogPayload("7", JsDialogKind.MODAL_DIALOG, "Chart", JsDialogActionType.FULL_UPDATE, null),
            ),
        )
        advanceUntilIdle()

        viewModel.sideEffects.test {
            // 1st Back -> closes Modal JSDialog
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.activeModalJsDialog)
            assertEquals(InspectorDeckType.NAVIGATOR, viewModel.uiState.value.activeInspectorSheet)

            // 2nd Back -> closes Inspector Sheet
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.activeInspectorSheet)
            assertTrue(viewModel.uiState.value.isInPlaceOleActive)

            // 3rd Back -> exits in-place OLE
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.isInPlaceOleActive)

            // 4th Back -> closes document activity
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun selectionCallback_backPriorityClearsSelectionBeforeClosing_andTouchIntentsForwardProperly() = runTest {
        val sampleFile = tempFolder.newFile("select.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!

        val activeOverlay = SelectionOverlayState(
            caretRect = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(280)),
            isCaretVisible = true,
            textSelectionRects = listOf(TwipRect(Twip(1440), Twip(1440), Twip(2400), Twip(280))),
            handleStart = TwipRect(Twip(1440), Twip(1440), Twip.ZERO, Twip(280)),
            handleEnd = TwipRect(Twip(3840), Twip(1440), Twip.ZERO, Twip(280)),
        )
        fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), activeOverlay))
        advanceUntilIdle()
        assertEquals(activeOverlay, viewModel.uiState.value.selectionOverlay)

        // Long press selects the word, handle drag extends selection, edit marks modified
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(1500), Twip(1500)))
        viewModel.onIntent(
            EditorIntent.DragSelectionHandle(
                handle = SelectionHandleKind.END,
                action = LokEngineGateway.TouchAction.MOVE,
                xTwip = Twip(4200),
                yTwip = Twip(1500),
            ),
        )
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)
        assertEquals(
            listOf(
                "SELECT_TEXT:RESET:1500,1500",
                "SELECT_TEXT:END:4200,1500",
            ),
            fakeLok.touchLog,
        )

        // Back step 5 clears active text selection before finishing activity
        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.selectionOverlay.textSelectionRects.isEmpty())
            assertNull(viewModel.uiState.value.selectionOverlay.handleStart)
            assertNull(viewModel.uiState.value.selectionOverlay.handleEnd)

            // Next Back closes document activity
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            advanceUntilIdle()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun unoStateChanged_updatesFullFormattingToolbarStateAndModifiedFlag() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("format.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.BOLD, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.ITALIC, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.UNDERLINE, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.STRIKEOUT, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.CHAR_FONT_NAME, "Noto Sans KR;Regular"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.FONT_HEIGHT, "14.5 pt"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.CENTER_PARA, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.DEFAULT_BULLET, "true"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.UNDO, "Typing: '한글'"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.REDO, "disabled"))
        runCurrent()

        val fmt = viewModel.uiState.value.formattingState
        assertTrue(fmt.isBold)
        assertTrue(fmt.isItalic)
        assertTrue(fmt.isUnderline)
        assertTrue(fmt.isStrikeout)
        assertEquals("Noto Sans KR", fmt.fontName)
        assertEquals(14.5f, fmt.fontSizePt, 0.01f)
        assertEquals(TextAlignment.CENTER, fmt.alignment)
        assertTrue(fmt.isBulletedList)
        assertFalse(fmt.isNumberedList)
        assertTrue(fmt.canUndo)
        assertFalse(fmt.canRedo)
    }

    @Test
    fun autoCheckpointScheduler_debounces15sIdleAndFlushesImmediatelyOnBackground() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("autosave.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()

        // First edit schedules 15s idle timer
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, fakeLok.saveWorkingCopyCount)

        // Second edit at 10s resets debounce timer; another 10s (total 20s) still shouldn't checkpoint
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, fakeLok.saveWorkingCopyCount)

        // Remaining 5s elapses -> idle checkpoint fires once
        advanceTimeBy(5_000L)
        runCurrent()
        assertEquals(1, fakeLok.saveWorkingCopyCount)

        // New edit followed immediately by ON_STOP checkpoints right away without waiting 15s
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
        runCurrent()
        assertEquals(2, fakeLok.saveWorkingCopyCount)

        // Subsequent ON_STOP with no new edits is a no-op
        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
        runCurrent()
        assertEquals(2, fakeLok.saveWorkingCopyCount)
    }

    @Test
    fun saveToOriginAndExport_updatesSyncStateAndEmitsSideEffects() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("exportable.odt").apply { writeText("content") }
        val exportFile = tempFolder.newFile("exportable.pdf")
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            runCurrent()
            assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)

            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)
            assertFalse(viewModel.uiState.value.session!!.isModified)

            viewModel.onIntent(EditorIntent.ChoosePdfOptions(PdfExportOptions(pageRange = "2")))
            viewModel.onIntent(
                EditorIntent.ExportDocument(
                    format = ExportFormat.PDF,
                    targetUri = DocumentUri(exportFile.toURI().toString()),
                ),
            )
            runCurrent()
            assertEquals(EditorSideEffect.ShowExportedToast(ExportFormat.PDF), awaitItem())
            assertFalse(viewModel.uiState.value.isExporting)
            assertEquals("pdf", fakeLok.lastExportFormat)
            assertEquals(PdfExportOptions(pageRange = "2"), fakeLok.lastPdfOptions)

            // The choice holds for one export: a target that comes back without one is not written to.
            exportFile.delete()
            viewModel.onIntent(EditorIntent.ExportDocument(ExportFormat.PDF, DocumentUri(exportFile.toURI().toString())))
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_pdf_options_lost), awaitItem())
            assertFalse(exportFile.exists())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun shareDocument_handsOverTheEditsMadeSoFarAndSharePdfTheChosenOptions() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("report.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        fakeLok.onSaveWorkingCopy = { File(it).writeText("edited") }
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.MarkDocumentModified)

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.ShareDocument)
            runCurrent()
            val shared = awaitItem() as EditorSideEffect.ShareFile
            assertEquals("report.odt", File(shared.path).name)
            assertEquals("edited", File(shared.path).readText())
            assertFalse(shared.needsPassword)
            assertEquals("The original stays as it was saved", "content", sampleFile.readText())

            viewModel.onIntent(EditorIntent.SharePdf(PdfExportOptions(isArchive = true)))
            runCurrent()
            assertEquals("report.pdf", File((awaitItem() as EditorSideEffect.ShareFile).path).name)
            assertEquals(PdfExportOptions(isArchive = true), fakeLok.lastPdfOptions)
            assertFalse(viewModel.uiState.value.isExporting)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun saveToOrigin_usesProviderTimestampAsNextBaseline_noFalseConflictButExternalEditDetected() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("saf_backed.odt").apply { writeText("content") }
        var originModifiedMillis = 1_000L
        var writeStampMillis = 2_000L
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(
            file = sampleFile,
            lok = fakeLok,
            originLastModifiedProvider = { originModifiedMillis },
            onOriginWritten = { originModifiedMillis = writeStampMillis },
        )
        val viewModel = newEditor(coordinator, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            // Two consecutive saves: the provider stamps each write; neither may be reported as a conflict.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())

            writeStampMillis = 3_000L
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)

            // An external edit stamped after our last save (but far below wall-clock time) must still be caught.
            originModifiedMillis = 3_500L
            sampleFile.writeText("someone else's version")
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.OpenConflictComparison)
            assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun editDuringInFlightSave_staysModifiedAndGetsCheckpointedLater() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("inflight.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            val gate = CompletableDeferred<Unit>()
            fakeLok.saveGate = gate
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(SyncBadgeState.SYNCING, viewModel.uiState.value.syncStatus)

            // The user keeps typing while the native save / SAF write is still running.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            fakeLok.saveGate = null
            gate.complete(Unit)
            runCurrent()

            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertTrue("edit made during the save must not be cleared", viewModel.uiState.value.session!!.isModified)
            assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)

            val savesAfterOriginWrite = fakeLok.saveWorkingCopyCount
            advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
            runCurrent()
            assertEquals(savesAfterOriginWrite + 1, fakeLok.saveWorkingCopyCount)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun appSettings_setTheAutoSaveDelayAndTheOpeningZoom() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("settings.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val appSettings = object : AppSettingsSource {
            override val settings = flowOf(AppSettings(autoSaveSeconds = 60, openZoomMilli = 1250))
        }
        val viewModel = EditorViewModel(
            createCoordinator(sampleFile, fakeLok),
            fakeLok,
            DocumentSecurityInspector(testDispatcher),
            appSettings = appSettings,
        )
        viewModel.open(sampleFile)
        runCurrent()
        assertEquals(1250, viewModel.uiState.value.openZoomMilli)

        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        advanceTimeBy(59_000L)
        runCurrent()
        assertEquals(0, fakeLok.saveWorkingCopyCount)
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(1, fakeLok.saveWorkingCopyCount)
    }

    @Test
    fun contentControl_isFilledAndMarksTheDocumentOnlyWhenTheEngineTookIt() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("form.docx").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        val control = ContentControl(title = "상태", choices = listOf("승인", "반려"))
        suspend fun report(current: ContentControl?) {
            fakeLok.eventsFlow.emit(LokCallbackEvent.ContentControlChanged(session.sessionId, session.primaryViewId, current))
            runCurrent()
        }

        report(control)
        assertEquals(control, viewModel.uiState.value.contentControl)

        fakeLok.contentControlTaken = false
        viewModel.onIntent(EditorIntent.FillContentControl(control, ContentControlInput.Choice(1)))
        runCurrent()
        assertFalse(viewModel.uiState.value.session!!.isModified)

        fakeLok.contentControlTaken = true
        viewModel.onIntent(EditorIntent.FillContentControl(control, ContentControlInput.Choice(1)))
        runCurrent()
        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertEquals(List(2) { control to ContentControlInput.Choice(1) }, fakeLok.contentControlLog)

        report(null)
        assertNull(viewModel.uiState.value.contentControl)
    }

    @Test
    fun trackedChanges_areReadWhileTheListIsOpenAndSettledOneByOne() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("changes.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway().apply {
            trackedChanges = listOf(3L, 5L).map { TrackedChange(it, TrackedChange.Kind.INSERTED, "Kim", "", "글") }
        }
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        fun shownIds() = viewModel.uiState.value.trackChangesState.changes?.map { it.id }
        assertEquals(0, fakeLok.trackedChangesReads)

        viewModel.onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.TRACK_CHANGES))
        runCurrent()
        assertEquals(listOf(3L, 5L), shownIds())

        // One change per key while typing: read once it has settled.
        repeat(5) { fakeLok.eventsFlow.emit(LokCallbackEvent.TrackedChangesChanged(session.sessionId, session.primaryViewId)) }
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(2, fakeLok.trackedChangesReads)

        assertFalse(viewModel.uiState.value.session!!.isModified)
        viewModel.onIntent(EditorIntent.SettleTrackedChange(4, accept = true))
        runCurrent()
        assertFalse(viewModel.uiState.value.session!!.isModified)
        viewModel.onIntent(EditorIntent.SettleTrackedChange(3, accept = true))
        advanceTimeBy(1_000L)
        runCurrent()
        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertEquals(listOf(5L), shownIds())

        viewModel.onIntent(EditorIntent.GoToTrackedChange(5))
        runCurrent()
        assertTrue(fakeLok.unoLog.last().contains("NextTrackedChange"))
    }

    @Test
    fun engineThatFailedToStart_saysWhyOnTheOpenedPreview() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("preview.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway(forceReadOnly = true)
        // The engine starts with the first document, so the reason is known only once that is open.
        fakeLok.onOpenSession = { fakeLok.lastInitDiagnostic = "libreofficekit_hook returned null" }
        val viewModel = newEditor(sampleFile, fakeLok)
        assertNull(viewModel.uiState.value.engineFailure)

        viewModel.open(sampleFile)
        runCurrent()
        assertEquals("libreofficekit_hook returned null", viewModel.uiState.value.engineFailure)
    }

    @Test
    fun outline_isReadWhenTheNavigatorOpensAndLeadsToTheHeading() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("outline.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway(forceReadOnly = true, runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT).apply {
            odtBody = "<text:h text:outline-level=\"1\">개요</text:h><text:h text:outline-level=\"2\">1. 배경</text:h>"
        }
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        assertNull(fakeLok.lastExportFormat)
        val sessionDir = File(viewModel.uiState.value.session!!.workingFilePath).parentFile!!

        viewModel.onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.NAVIGATOR))
        runCurrent()
        val outline = viewModel.uiState.value.outline
        assertEquals(DocumentOutlineState.Status.READY, outline.status)
        assertEquals(listOf("개요", "1. 배경"), outline.headings.map { it.title })
        assertEquals("no copy is left", emptyList<String>(), sessionDir.list()!!.filter { it.startsWith(".outline_") })

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.GoToHeading(outline.headings[0]))
            runCurrent()
            assertEquals(EditorSideEffect.RevealCaret, awaitItem())
            assertEquals(listOf(".uno:JumpToMark"), fakeLok.unoLog.map { it.substringBefore(":{") })
            viewModel.onIntent(EditorIntent.GoToHeading(outline.headings[1]))
            runCurrent()
            assertEquals(EditorSideEffect.RevealCaret, awaitItem())
            assertEquals(".uno:Escape:{}", fakeLok.unoLog.last())
        }
        assertFalse(viewModel.uiState.value.session!!.isModified)

        // A failed read says so, and can be tried again.
        fakeLok.odtBody = null
        viewModel.onIntent(EditorIntent.RefreshOutline)
        runCurrent()
        assertEquals(DocumentOutlineState(status = DocumentOutlineState.Status.FAILED), viewModel.uiState.value.outline)
        fakeLok.odtBody = "<text:p>본문</text:p>"
        viewModel.onIntent(EditorIntent.RefreshOutline)
        runCurrent()
        assertEquals(DocumentOutlineState(status = DocumentOutlineState.Status.READY), viewModel.uiState.value.outline)
    }

    @Test
    fun readingView_showsTheTextUntilItIsClosed() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("reading.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway(forceReadOnly = true, runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT).apply {
            odtBody = "<text:h text:outline-level=\"1\">개요</text:h><text:p>본문</text:p>"
        }
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        assertNull(fakeLok.lastExportFormat)

        viewModel.onIntent(EditorIntent.OpenReadingView)
        assertEquals(ReadingViewState.Loading, viewModel.uiState.value.readingView)
        runCurrent()
        val shown = viewModel.uiState.value.readingView as ReadingViewState.Ready
        assertEquals(listOf("개요", "본문"), shown.text.paragraphs.map { it.text })
        assertFalse(viewModel.uiState.value.session!!.isModified)

        viewModel.onIntent(EditorIntent.CloseReadingView)
        assertNull(viewModel.uiState.value.readingView)

        // Closed before the text is there: it does not open again by itself.
        viewModel.onIntent(EditorIntent.OpenReadingView)
        viewModel.onIntent(EditorIntent.CloseReadingView)
        runCurrent()
        assertNull(viewModel.uiState.value.readingView)

        fakeLok.odtBody = null
        viewModel.onIntent(EditorIntent.OpenReadingView)
        runCurrent()
        assertEquals(ReadingViewState.Failed, viewModel.uiState.value.readingView)
        fakeLok.odtBody = "<text:p>다시</text:p>"
        viewModel.onIntent(EditorIntent.OpenReadingView)
        runCurrent()
        assertEquals("다시", (viewModel.uiState.value.readingView as ReadingViewState.Ready).text.paragraphs.single().text)

        // A document that opens anew starts without it.
        viewModel.onIntent(EditorIntent.RetryOpen)
        runCurrent()
        assertNull(viewModel.uiState.value.readingView)
    }

    @Test
    fun readingView_needsWriterAndTheFullEngine() = runTest(testDispatcher) {
        listOf(
            TestLokGateway() to ReadingViewState.Failed,
            TestLokGateway(family = DocumentFamily.CALC, runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT) to null,
        ).forEachIndexed { index, (fakeLok, expected) ->
            val sampleFile = tempFolder.newFile("no_reading_$index.odt").apply { writeText("content") }
            val viewModel = newEditor(sampleFile, fakeLok)
            viewModel.open(sampleFile)
            runCurrent()
            viewModel.onIntent(EditorIntent.OpenReadingView)
            runCurrent()
            assertEquals(expected, viewModel.uiState.value.readingView)
            assertNull(fakeLok.lastExportFormat)
        }
    }

    private fun searchResult(session: DocumentSession, success: Boolean) = LokCallbackEvent.UnoCommandResult(
        sessionId = session.sessionId,
        viewId = ViewId(0),
        commandName = ".uno:ExecuteSearch",
        success = success,
        resultJson = "",
    )

    @Test
    fun writerSearch_showsTheMatchAndSaysWhenThereIsNone() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("search.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        val overlay = SelectionOverlayState(
            caretRect = TwipRect(Twip(1_500), Twip(40_000), Twip(15), Twip(300)),
            searchHighlightRects = listOf(TwipRect(Twip(1_000), Twip(40_000), Twip(500), Twip(300))),
        )
        viewModel.onIntent(EditorIntent.ToggleSearchBar)
        viewModel.onIntent(EditorIntent.UpdateSearchQuery("word"))

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
            runCurrent()
            assertEquals(listOf(UnoCommand.EXECUTE_SEARCH), fakeLok.notifiedCommands)
            expectNoEvents()
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), overlay))
            fakeLok.eventsFlow.emit(searchResult(session, success = true))
            runCurrent()
            assertEquals(EditorSideEffect.RevealSearchMatch, awaitItem())
            assertEquals(overlay.caretRect, viewModel.uiState.value.searchMatchRect)
            assertEquals(1, viewModel.uiState.value.searchBarState!!.matchCount)

            // A miss leaves the view alone, and stays shown when the old marks are reported again.
            viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
            fakeLok.eventsFlow.emit(searchResult(session, success = false))
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), overlay))
            runCurrent()
            expectNoEvents()
            assertTrue(viewModel.uiState.value.searchBarState!!.notFound)
            assertEquals(0, viewModel.uiState.value.searchBarState!!.matchCount)

            // Replacing everything does not move the cursor.
            viewModel.onIntent(EditorIntent.ExecuteReplace(replaceAll = true))
            fakeLok.eventsFlow.emit(searchResult(session, success = true))
            runCurrent()
            expectNoEvents()
            assertFalse(viewModel.uiState.value.searchBarState!!.notFound)
            viewModel.onIntent(EditorIntent.ExecuteReplace(replaceAll = false))
            fakeLok.eventsFlow.emit(searchResult(session, success = true))
            runCurrent()
            assertEquals(EditorSideEffect.RevealSearchMatch, awaitItem())

            // Closing the bar meanwhile ends the search.
            viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
            viewModel.onIntent(EditorIntent.ToggleSearchBar)
            fakeLok.eventsFlow.emit(searchResult(session, success = true))
            runCurrent()
            expectNoEvents()
            assertNull(viewModel.uiState.value.searchBarState)
        }
    }

    @Test
    fun calcSearch_goesByTheMissReportedBeforeTheResult() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("search.ods").apply { writeText("content") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        viewModel.onIntent(EditorIntent.ToggleSearchBar)
        viewModel.onIntent(EditorIntent.UpdateSearchQuery("word"))

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
            runCurrent()
            fakeLok.eventsFlow.emit(LokCallbackEvent.SearchNotFound(session.sessionId, ViewId(0), "word"))
            fakeLok.eventsFlow.emit(searchResult(session, success = false))
            runCurrent()
            expectNoEvents()
            assertTrue(viewModel.uiState.value.searchBarState!!.notFound)

            // Calc never reports a success.
            viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
            runCurrent()
            fakeLok.eventsFlow.emit(searchResult(session, success = false))
            runCurrent()
            assertEquals(EditorSideEffect.RevealSearchMatch, awaitItem())
            assertFalse(viewModel.uiState.value.searchBarState!!.notFound)
        }
    }

    @Test
    fun outline_isNotReadWithoutTheFullEngineOrOutsideWriter() = runTest(testDispatcher) {
        listOf(
            TestLokGateway(),
            TestLokGateway(family = DocumentFamily.CALC, runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT),
        ).forEachIndexed { index, fakeLok ->
            val sampleFile = tempFolder.newFile("no_outline_$index.odt").apply { writeText("content") }
            val viewModel = newEditor(sampleFile, fakeLok)
            viewModel.open(sampleFile)
            runCurrent()
            viewModel.onIntent(EditorIntent.ToggleInspectorDeck(InspectorDeckType.NAVIGATOR))
            runCurrent()
            assertNull(fakeLok.lastExportFormat)
        }
    }

    @Test
    fun choosingAPageOfATextScrollsToIt_choosingASlideDoesNot() = runTest(testDispatcher) {
        mapOf(DocumentFamily.WRITER to true, DocumentFamily.IMPRESS to false).forEach { (family, reveals) ->
            val sampleFile = tempFolder.newFile("pages_$family.odt").apply { writeText("content") }
            val viewModel = newEditor(sampleFile, TestLokGateway(family = family))
            viewModel.open(sampleFile)
            runCurrent()
            viewModel.sideEffects.test {
                viewModel.onIntent(EditorIntent.SelectPart(1))
                runCurrent()
                if (reveals) assertEquals(EditorSideEffect.RevealCaret, awaitItem()) else expectNoEvents()
            }
        }
    }

    @Test
    fun lokModifiedStatusFalseAfterCheckpoint_doesNotDropOriginChanges_backStillFlushes() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("checkpointed.odt").apply { writeText("content") }
        var originWrites = 0
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(sampleFile, fakeLok, onOriginWritten = { originWrites++ })
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
        runCurrent()
        // Real LOK reports "unmodified" right after saving the working copy.
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.MODIFIED_STATUS, "false"))
        runCurrent()

        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            runCurrent()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            assertEquals(1, originWrites)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun backWithFailingOriginWrite_keepsDocumentOpen_secondBackLeavesWithRecoverableJournal() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("readonly_later.odt").apply { writeText("content") }
        val journal = mutableListOf<Pair<String, Boolean>>()
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(
            file = sampleFile,
            lok = fakeLok,
            journalUpdates = journal,
            onOriginWritten = { throw java.io.IOException("ENOSPC") },
        )
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            runCurrent()
            val firstError = awaitItem() as EditorSideEffect.ShowError
            assertEquals(R.string.editor_error_close_save, firstError.messageRes)
            assertEquals(R.string.editor_error_reason_no_space, firstError.detailRes)
            assertNull(firstError.detail)
            assertNotNull(viewModel.uiState.value.session)
            assertTrue(viewModel.uiState.value.session!!.isModified)
            assertEquals(0, fakeLok.closeSessionCount)

            // A newer edit means the next Back retries the save rather than giving up.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.ShowError)
            assertEquals(0, fakeLok.closeSessionCount)

            // Back again with nothing new: leave, but keep the working copy recoverable.
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            runCurrent()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            assertEquals(1, fakeLok.closeSessionCount)
            assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED to true, journal.last())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun teardownReleasesSessionInBackgroundAndPreservesRecoveryJournal() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("swipe.odt").apply { writeText("content") }
        val journal = mutableListOf<Pair<String, Boolean>>()
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(sampleFile, fakeLok, journalUpdates = journal)
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        val savesBefore = fakeLok.saveWorkingCopyCount

        viewModel.releaseSessionOnTeardown()
        // Returned immediately: no native/Room work ran on the calling (main) thread.
        assertEquals(savesBefore, fakeLok.saveWorkingCopyCount)
        assertEquals(0, fakeLok.closeSessionCount)

        runCurrent()
        assertEquals(savesBefore + 1, fakeLok.saveWorkingCopyCount)
        assertEquals(1, fakeLok.closeSessionCount)
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED to true, journal.last())

        // Idempotent: a second teardown does not close the session twice.
        viewModel.releaseSessionOnTeardown()
        runCurrent()
        assertEquals(1, fakeLok.closeSessionCount)
    }

    @Test
    fun teardownOfUnmodifiedDocumentClosesClean() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("clean_close.odt").apply { writeText("content") }
        val journal = mutableListOf<Pair<String, Boolean>>()
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(sampleFile, fakeLok, journalUpdates = journal)
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        val savesBefore = fakeLok.saveWorkingCopyCount

        viewModel.releaseSessionOnTeardown()
        runCurrent()

        assertEquals(savesBefore, fakeLok.saveWorkingCopyCount)
        assertEquals("DELETED" to false, journal.last())
    }

    @Test
    fun jsDialogPartialUpdate_mergesWidgetIntoModalAndSidebarCleanly() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("dialog.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        val fullModal = JsDialogPayload(
            dialogId = "90",
            kind = JsDialogKind.MODAL_DIALOG,
            title = "Paragraph",
            actionType = JsDialogActionType.FULL_UPDATE,
            rootWidget = JsWidgetNode.Container(
                id = "root",
                enabled = true,
                visible = true,
                orientation = JsWidgetNode.Orientation.VERTICAL,
                children = listOf(
                    JsWidgetNode.SpinField("spin_indent", true, true, 10.0, 0.0, 100.0, 1.0, "pt"),
                    JsWidgetNode.CheckOrSwitch("chk_widow", true, true, "Widow", false),
                ),
            ),
        )
        fakeLok.eventsFlow.emit(LokCallbackEvent.JsDialogUpdated(session.sessionId, ViewId(0), fullModal))
        runCurrent()

        val partialDelta = JsDialogPayload(
            dialogId = "90",
            kind = JsDialogKind.MODAL_DIALOG,
            title = null,
            actionType = JsDialogActionType.PARTIAL_CONTROL_UPDATE,
            rootWidget = JsWidgetNode.SpinField("spin_indent", true, true, 18.0, 0.0, 100.0, 1.0, "pt"),
        )
        fakeLok.eventsFlow.emit(LokCallbackEvent.JsDialogUpdated(session.sessionId, ViewId(0), partialDelta))
        runCurrent()

        val mergedRoot = viewModel.uiState.value.activeModalJsDialog!!.rootWidget as JsWidgetNode.Container
        assertEquals(18.0, (mergedRoot.children[0] as JsWidgetNode.SpinField).value, 0.001)
        assertEquals("Paragraph", viewModel.uiState.value.activeModalJsDialog!!.title)
    }

    @Test
    fun regexFindReplaceCommentsAndTrackChangesCompare_workEndToEnd() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("main_v1.odt").apply { writeText("v1") }
        val compareFile = tempFolder.newFile("main_v2.odt").apply { writeText("v2") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        // 1. Regex Find & Replace + NotFound feedback
        viewModel.onIntent(EditorIntent.ToggleSearchBar)
        viewModel.onIntent(EditorIntent.UpdateSearchQuery("Sec-[0-9]+"))
        viewModel.onIntent(EditorIntent.UpdateReplaceQuery("Section"))
        viewModel.onIntent(EditorIntent.ToggleSearchRegex)
        viewModel.onIntent(EditorIntent.ToggleSearchMatchCase)
        viewModel.onIntent(EditorIntent.ExecuteSearch(backward = false))
        viewModel.onIntent(EditorIntent.ExecuteReplace(replaceAll = true))
        runCurrent()

        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ExecuteSearch:") && "AlgorithmType=Int32(value=1)" in it })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ExecuteSearch:") && "Command=Int32(value=3)" in it })

        fakeLok.eventsFlow.emit(LokCallbackEvent.SearchNotFound(session.sessionId, ViewId(0), "Sec-[0-9]+"))
        runCurrent()
        assertTrue(viewModel.uiState.value.searchBarState!!.notFound)

        // 2. Comments callback + pin selection opens Comments deck + Reply/Resolve
        val comments = listOf(DocumentComment("c1", "Jane", "2026-12-03", "Clarify table"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.CommentsUpdated(session.sessionId, ViewId(0), comments))
        runCurrent()
        assertEquals(1, viewModel.uiState.value.comments.size)

        viewModel.onIntent(EditorIntent.SelectComment("c1"))
        assertEquals(InspectorDeckType.COMMENTS, viewModel.uiState.value.activeInspectorSheet)
        assertEquals("c1", viewModel.uiState.value.selectedCommentId)

        viewModel.onIntent(EditorIntent.ReplyToComment("c1", "Updated!"))
        viewModel.onIntent(EditorIntent.ResolveComment("c1"))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ReplyComment:") })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ResolveComment:") })

        // 3. Track Changes UNO states + Compare Documents SAF staging
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.TRACK_CHANGES, "true"))
        runCurrent()
        assertTrue(viewModel.uiState.value.trackChangesState.isRecording)

        viewModel.onIntent(EditorIntent.CompareWithDocument(DocumentUri(compareFile.toURI().toString())))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:CompareDocuments:") && "file://" in it && "NoAcceptDialog=Bool(value=true)" in it })
        assertEquals(InspectorDeckType.TRACK_CHANGES, viewModel.uiState.value.activeInspectorSheet)
        assertEquals("main_v2.odt", viewModel.uiState.value.trackChangesState.lastComparedDocumentName)
    }

    @Test
    fun calcFormulaBarHeadersFreezeSheetLifecycleAutoFillAndChart2_workEndToEnd() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("budget.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)

        viewModel.open(calcFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        // 1. Engine formula/address callbacks + function wizard insert + commit & cancel
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.SelectionChanged(
                session.sessionId,
                ViewId(0),
                SelectionOverlayState(
                    cellCursor = CellCursorState(
                        bounds = TwipRect(Twip(1280), Twip(512), Twip(1280), Twip(256)),
                        column = 1,
                        row = 2,
                        addressLabel = "B3",
                        formulaText = "100",
                    ),
                ),
            ),
        )
        runCurrent()
        assertEquals("B3", viewModel.uiState.value.calcState.activeAddressLabel)
        assertEquals("100", viewModel.uiState.value.calcState.formulaInputText)

        viewModel.onIntent(EditorIntent.UpdateFormulaInput(""))
        viewModel.onIntent(EditorIntent.InsertCalcFunctionTemplate("SUM"))
        assertEquals("=SUM(", viewModel.uiState.value.calcState.formulaInputText)
        assertTrue(viewModel.uiState.value.calcState.isFormulaEditing)

        viewModel.onIntent(EditorIntent.CommitFormulaBarText("=SUM(B1:B2)"))
        runCurrent()
        assertFalse(viewModel.uiState.value.calcState.isFormulaEditing)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:EnterString:") && "=SUM(B1:B2)" in it })

        // 2. Column/row resize (1440 twips -> 2540 1/100 mm) & Freeze Panes
        viewModel.onIntent(EditorIntent.ResizeCalcHeader(CalcHeaderAxis.COLUMN, index = 1, newSizeTwips = Twip(1440L)))
        viewModel.onIntent(EditorIntent.ToggleCalcFreezePanes(CalcFreezeMode.AT_CURSOR))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ColumnWidth:") && "ColumnWidth=UnsignedInt32(value=2540)" in it })
        assertFalse("nothing is frozen before the engine says so", viewModel.uiState.value.calcState.isFrozenPanes)
        assertEquals(freezeCommands(columns = 1, rows = 2), fakeLok.unoLog.filter { it.startsWith(".uno:FreezePanes") })

        // 3. Sheet lifecycle intents (add, rename, duplicate, color, delete)
        viewModel.onIntent(EditorIntent.AddCalcSheet("Q2_Sales"))
        viewModel.onIntent(EditorIntent.RenameCalcSheet(0, "Overview"))
        viewModel.onIntent(EditorIntent.DuplicateCalcSheet(0))
        viewModel.onIntent(EditorIntent.SetCalcSheetTabColor(0, "#1976D2"))
        viewModel.onIntent(EditorIntent.DeleteCalcSheet(1))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:Insert:") && "Q2_Sales" in it })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:Name:") && "Overview" in it })
        assertTrue(".uno:Move:${sheetPlacement(index = 2, copy = true)}" in fakeLok.unoLog)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:SetTabBgColor:") })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:Remove:") })

        // 4. AutoFill drag sends mod=0 vs Range drag sends MOD_SHIFT
        viewModel.onIntent(
            EditorIntent.DragSelectionHandle(
                handle = SelectionHandleKind.CELL_AUTO_FILL,
                action = LokEngineGateway.TouchAction.UP,
                xTwip = Twip(1280),
                yTwip = Twip(1536),
            ),
        )
        viewModel.onIntent(
            EditorIntent.DragSelectionHandle(
                handle = SelectionHandleKind.CELL_RANGE_TOP_LEFT,
                action = LokEngineGateway.TouchAction.MOVE,
                xTwip = Twip(0),
                yTwip = Twip(0),
            ),
        )
        runCurrent()
        assertTrue(fakeLok.touchLog.any { it == "TOUCH:UP:1280,1536:count=1:mod=0" })
        assertTrue(fakeLok.touchLog.any { it == "SELECT_TEXT:START:0,0" })

        // 5. In-place Chart2 editing activates & exits cleanly
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_CHART))
        runCurrent()
        assertTrue(viewModel.uiState.value.calcState.activeChartEditing)
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)

        viewModel.onIntent(EditorIntent.ExitInPlaceOle)
        runCurrent()
        assertFalse(viewModel.uiState.value.calcState.activeChartEditing)
        assertFalse(viewModel.uiState.value.isInPlaceOleActive)
    }

    @Test
    fun impressDrawSlideshowLayersStarMathAndInPlaceOle_workEndToEnd() = runTest(testDispatcher) {
        val deckFile = tempFolder.newFile("keynote.odp").apply { writeText("slides") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.IMPRESS,
            initialParts = listOf(
                DocumentPart(0, "Slide 1", "h0"),
                DocumentPart(1, "Slide 2", "h1"),
            ),
        )
        val viewModel = newEditor(deckFile, fakeLok)

        viewModel.open(deckFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        // 1. Slide management, Master View, Bezier mode, slide layout (with arguments), Graphic handle drag
        viewModel.onIntent(EditorIntent.AddSlide)
        viewModel.onIntent(EditorIntent.DuplicateSlide(0))
        viewModel.onIntent(EditorIntent.MoveSlide(0, 1))
        viewModel.onIntent(EditorIntent.ToggleHideSlide(0))
        viewModel.onIntent(EditorIntent.ToggleMasterView)
        viewModel.onIntent(EditorIntent.ToggleBezierMode)
        viewModel.onIntent(EditorIntent.ToggleObjectRotateMode)
        viewModel.onIntent(
            EditorIntent.ExecuteUno(UnoCommand.IMPRESS_ASSIGN_LAYOUT, NativeInsertCommands.slideLayoutArgs(19)),
        )
        viewModel.onIntent(
            EditorIntent.DragSelectionHandle(
                handle = SelectionHandleKind.GRAPHIC_NE,
                action = LokEngineGateway.TouchAction.UP,
                xTwip = Twip(2400),
                yTwip = Twip(1200),
            ),
        )
        runCurrent()

        assertEquals(SlideViewMode.MASTER, viewModel.uiState.value.impressDrawState.viewMode)
        assertEquals(EditingContext.MASTER_PAGE, viewModel.uiState.value.activeContext)
        assertTrue(viewModel.uiState.value.impressDrawState.isBezierEditMode)
        assertTrue(viewModel.uiState.value.isGraphicRotateMode)
        assertEquals(listOf("MOVE:0->1"), fakeLok.movePartLog)
        assertFalse(fakeLok.unoLog.any { it.startsWith(".uno:MovePage:") })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:InsertPage:") })
        assertEquals(listOf(SlideViewMode.MASTER), fakeLok.viewModeLog)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ToggleObjectRotateMode:") })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:AssignLayout:") && it.contains("WhatLayout") })
        assertTrue(fakeLok.touchLog.any { it == "SELECT_GRAPHIC:END:2400,1200" })

        // 2. Draw Layers add (4 args), toggle visibility on active LayerTabBar tab (4 args),
        //    switch active layer (WhatLayer), guard non-tab visibility
        viewModel.onIntent(EditorIntent.AddDrawLayer("Annotations"))
        runCurrent()
        val addedLayer = viewModel.uiState.value.impressDrawState.layers.last()
        assertEquals("Annotations", addedLayer.name)
        assertEquals(6, addedLayer.tabId)
        assertEquals(addedLayer.index, viewModel.uiState.value.impressDrawState.engineActiveTabLayerIndex)
        assertTrue(
            fakeLok.unoLog.any {
                it.startsWith(".uno:InsertLayer:") &&
                    it.contains("LayerName") &&
                    it.contains("IsVisible") &&
                    it.contains("IsLocked") &&
                    it.contains("IsPrintable")
            },
        )
        viewModel.onIntent(EditorIntent.ToggleDrawLayerVisibility(addedLayer.index))
        runCurrent()
        assertFalse(viewModel.uiState.value.impressDrawState.layers.last().isVisible)
        assertTrue(
            fakeLok.unoLog.any {
                it.startsWith(".uno:ModifyLayer:") &&
                    it.contains("LayerName") &&
                    it.contains("IsVisible") &&
                    it.contains("IsLocked") &&
                    it.contains("IsPrintable")
            },
        )
        // Switching to "Controls" dispatches .uno:SwitchLayer with tab id 4; toggling Controls
        // visibility does not dispatch ModifyLayer while LayerTabBar is still on Annotations.
        val modifyCountBefore = fakeLok.unoLog.count { it.startsWith(".uno:ModifyLayer:") }
        viewModel.onIntent(EditorIntent.SelectDrawLayer(1))
        viewModel.onIntent(EditorIntent.ToggleDrawLayerVisibility(1))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:SwitchLayer:") && it.contains("WhatLayer=UnsignedInt32(value=4)") })
        assertEquals(modifyCountBefore, fakeLok.unoLog.count { it.startsWith(".uno:ModifyLayer:") })
        assertTrue(viewModel.uiState.value.impressDrawState.layers.first { it.index == 1 }.isVisible)

        // 3. Fullscreen Slideshow & External Display Presenter Console (timer, laser/ink mutual exclusion, notes, Back exits)
        //    The masters are still shown: the show starts once the engine is back at the slides.
        viewModel.onIntent(EditorIntent.StartSlideshow)
        runCurrent()
        assertEquals(SlideViewMode.NORMAL, viewModel.uiState.value.impressDrawState.viewMode)
        val slideHash = viewModel.uiState.value.session!!.parts.first().hash
        viewModel.onIntent(EditorIntent.TickSlideshowTimer(1L))
        viewModel.onIntent(EditorIntent.UpdateExternalDisplayName("HDMI-1"))
        viewModel.onIntent(EditorIntent.UpdateSpeakerNotes(slideHash, "Key talking point"))
        viewModel.onIntent(EditorIntent.ToggleSlideshowLaser)
        assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isLaserActive)
        assertEquals(1L, viewModel.uiState.value.impressDrawState.slideshow.elapsedSeconds)
        assertEquals("HDMI-1", viewModel.uiState.value.impressDrawState.slideshow.externalDisplayName)

        // Activating Ink automatically disables Laser
        viewModel.onIntent(EditorIntent.ToggleSlideshowInk)
        assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isInkModeActive)
        assertFalse(viewModel.uiState.value.impressDrawState.slideshow.isLaserActive)
        val stroke = PresentationInkStroke(
            points = listOf(PresentationStrokePoint(0.1f, 0.1f), PresentationStrokePoint(0.4f, 0.4f)),
            colorHex = "#1976D2",
        )
        viewModel.onIntent(EditorIntent.AppendSlideshowInkStroke(slideHash, stroke))
        assertEquals(1, viewModel.uiState.value.impressDrawState.slideshow.strokesBySlide[slideHash]?.size)

        // Picking a slide uncovers the screen again
        viewModel.onIntent(EditorIntent.ToggleSlideshowCover)
        viewModel.onIntent(EditorIntent.ToggleSlideshowPicker)
        assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isScreenCovered)
        viewModel.onIntent(EditorIntent.SlideshowGoToSlide(1))
        runCurrent()
        val afterPick = viewModel.uiState.value.impressDrawState.slideshow
        assertEquals(1, afterPick.currentSlideIndex)
        assertFalse(afterPick.isScreenCovered || afterPick.isSlidePickerOpen)

        // Back closes the slide picker first
        viewModel.onIntent(EditorIntent.ToggleSlideshowPicker)
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isActive)
        assertFalse(viewModel.uiState.value.impressDrawState.slideshow.isSlidePickerOpen)

        // Back exits slideshow first without closing document
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertFalse(viewModel.uiState.value.impressDrawState.slideshow.isActive)

        // 4. Double-tap OLE -> EMBEDDED_MATH in-place StarMath editing -> Apply -> Exit
        viewModel.onIntent(EditorIntent.SendDocumentDoubleTap(Twip(1800), Twip(2200)))
        fakeLok.embeddedFormulaOpen = true
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        runCurrent()
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)
        assertTrue(fakeLok.touchLog.any { it == "TOUCH:DOWN:1800,2200:count=2:mod=0" })

        viewModel.onIntent(EditorIntent.InsertStarMathSymbol("{a} over {b}"))
        viewModel.onIntent(EditorIntent.CommitStarMathMarkup(viewModel.uiState.value.starMathState.markupText))
        runCurrent()
        assertFalse(viewModel.uiState.value.starMathState.isDirty)
        // The whole formula is replaced by one command; typed text or "select all" never reach Math.
        assertEquals(
            ".uno:ConfigName:${mapOf("ConfigName" to UnoArgValue.Str("{a} over {b}"))}",
            fakeLok.unoLog.last(),
        )
        assertFalse(fakeLok.unoLog.any { it.startsWith(".uno:SelectAll:") })
        assertTrue(fakeLok.imeLog.isEmpty())

        // Repeated context callbacks for the open formula keep what was typed.
        viewModel.onIntent(EditorIntent.UpdateStarMathMarkup("x + y"))
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        runCurrent()
        assertEquals("x + y", viewModel.uiState.value.starMathState.markupText)

        // Leaving a dirty embedded formula prompts first so edits are not silently discarded.
        viewModel.onIntent(EditorIntent.ExitInPlaceOle)
        runCurrent()
        assertTrue(viewModel.uiState.value.showPendingFormulaDiscardDialog)
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)
        viewModel.onIntent(EditorIntent.DiscardAndExitFormula)
        runCurrent()
        assertFalse(viewModel.uiState.value.isInPlaceOleActive)

        // The next formula starts empty instead of with the previous one's markup.
        fakeLok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        runCurrent()
        assertEquals("", viewModel.uiState.value.starMathState.markupText)
    }

    @Test
    fun securityEncryptionX509PrintAndConflictCopy_workEndToEnd() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("contract.odt")
        java.util.zip.ZipOutputStream(docFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write("<office:document-content><text:p>Original</text:p></office:document-content>".toByteArray())
            zip.closeEntry()
        }

        var originModifiedMillis = 1_000L
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(docFile, fakeLok) { originModifiedMillis }
        val viewModel = newEditor(coordinator, fakeLok)

        viewModel.open(docFile)
        runCurrent()

        viewModel.sideEffects.test {
            // 1. System PrintManager PDF spooling
            viewModel.onIntent(EditorIntent.PrintDocument)
            runCurrent()
            val printEffect = awaitItem() as EditorSideEffect.LaunchSystemPrintJob
            val pdfFile = File(printEffect.pdfTempPath)
            assertTrue(pdfFile.exists())
            assertTrue(pdfFile.readBytes().decodeToString().startsWith("%PDF-"))

            // 2. Local X.509 self-signed summary (tamper-evident digest, classified UNTRUSTED_CERT without CA chain)
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignedToast, awaitItem())
            assertEquals(SignatureState.UNTRUSTED_CERT, viewModel.uiState.value.securityState.signatureState)
            assertEquals(1, viewModel.uiState.value.securityState.signatures.size)

            // 3. AES-256 encrypted save
            viewModel.onIntent(EditorIntent.SaveEncryptedCopy("Pass#2026"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowEncryptedToast, awaitItem())
            assertTrue(viewModel.uiState.value.securityState.isPasswordEncrypted)

            // 4. External origin modification triggers Conflict Copy preservation & .uno:CompareDocuments
            originModifiedMillis = 9_999_999_999L
            docFile.writeText("changed elsewhere")
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            // This engine saves the document as it was loaded, signature included.
            assertEquals(EditorSideEffect.ShowSignatureLossNotice, awaitItem())
            val conflictEffect = awaitItem() as EditorSideEffect.OpenConflictComparison
            assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
            assertTrue(conflictEffect.conflictCopyUri.raw.contains("contract_conflict_"))

            viewModel.onIntent(EditorIntent.ResolveConflictByCompare)
            runCurrent()
            // Compared with a fresh copy of the origin (the external version), never with the
            // conflict copy, which is just this document again and would show no differences.
            val compare = fakeLok.unoLog.single { it.startsWith(".uno:CompareDocuments:") }
            assertTrue(compare, "compare_cache" in compare)
            assertFalse(compare, "_conflict_" in compare)

            // The compared origin version is the new baseline: the merged document can be saved.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun passwordProtectedDocument_promptsThenReportsWrongPasswordThenOpens() = runTest(testDispatcher) {
        val plain = tempFolder.newFile("vault_plain.odt")
        java.util.zip.ZipOutputStream(plain.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write("<office:document-content>secret</office:document-content>".toByteArray())
            zip.closeEntry()
        }
        val docFile = tempFolder.newFile("vault.odt")
        DocumentSecurityInspector(testDispatcher).savePasswordProtectedArchive(plain, docFile, "right").getOrThrow()
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        advanceUntilIdle()
        assertEquals(
            EditorUiState.LoadingPhase.PasswordPrompt(isToModify = false, wrongPassword = false),
            viewModel.uiState.value.loadingPhase,
        )

        viewModel.onIntent(EditorIntent.SubmitPassword("wrong"))
        advanceUntilIdle()
        assertEquals(
            EditorUiState.LoadingPhase.PasswordPrompt(isToModify = false, wrongPassword = true),
            viewModel.uiState.value.loadingPhase,
        )

        viewModel.onIntent(EditorIntent.SubmitPassword("right"))
        advanceUntilIdle()
        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        assertTrue(viewModel.uiState.value.securityState.isPasswordEncrypted)
    }

    @Test
    fun milestone7_crossWindowDragDropAndDesktopShortcuts_insertContentAndRouteShellActions() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("split_doc.odt").apply { writeText("Initial doc") }
        val droppedImage = tempFolder.newFile("diagram.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)) }
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            // 1. Cross-window text drop taps drop point, commits text via ExtTextInput, marks modified
            viewModel.onIntent(EditorIntent.HandleDroppedText("Dragged from split window", Twip(1440), Twip(2880)))
            runCurrent()
            assertEquals(EditorSideEffect.ShowDroppedTextToast, awaitItem())
            assertTrue(viewModel.uiState.value.session!!.isModified)
            assertEquals(
                listOf("COMPOSING:Dragged from split window", "COMMITTED:Dragged from split window"),
                fakeLok.imeLog,
            )
            assertEquals(
                listOf("TOUCH:DOWN:1440,2880:count=1:mod=0", "TOUCH:UP:1440,2880:count=1:mod=0"),
                fakeLok.touchLog,
            )
            assertEquals(listOf("TOUCH:DOWN", "TOUCH:UP", "IME:COMPOSING", "IME:COMMITTED"), fakeLok.engineLog)
            fakeLok.touchLog.clear()
            fakeLok.engineLog.clear()

            // 2. Cross-window image drop stages image into sandbox and dispatches .uno:InsertGraphic
            viewModel.onIntent(
                EditorIntent.HandleDroppedImage(
                    imageUri = DocumentUri(droppedImage.toURI().toString()),
                    xTwip = Twip(2000),
                    yTwip = Twip(3200),
                ),
            )
            runCurrent()
            assertEquals(EditorSideEffect.ShowDroppedImageToast("diagram.png"), awaitItem())
            assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:InsertGraphic:") && "file://" in it })
            assertEquals(
                listOf("TOUCH:DOWN:2000,3200:count=1:mod=0", "TOUCH:UP:2000,3200:count=1:mod=0"),
                fakeLok.touchLog,
            )
            assertEquals(listOf("TOUCH:DOWN", "TOUCH:UP", ".uno:InsertGraphic"), fakeLok.engineLog)

            // 3. Desktop shortcut routing: Ctrl+F -> Search, Ctrl+H -> Replace, F11 -> nothing (slides have no styles panel), Ctrl+P -> Print, F5 -> Slideshow
            viewModel.onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.SEARCH_DIALOG))
            runCurrent()
            assertEquals(false, viewModel.uiState.value.searchBarState?.isReplaceExpanded)

            viewModel.onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.EXECUTE_SEARCH))
            runCurrent()
            assertEquals(true, viewModel.uiState.value.searchBarState?.isReplaceExpanded)

            viewModel.onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.DESIGNER_DIALOG))
            runCurrent()
            assertNull(viewModel.uiState.value.activeInspectorSheet)

            viewModel.onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.PRINT_DEFAULT))
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.LaunchSystemPrintJob)

            viewModel.onIntent(EditorIntent.HandleDesktopShortcut(UnoCommand.IMPRESS_PRESENTATION))
            runCurrent()
            assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isActive)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun moveCalcSheet_staysInTheSameDocumentAndCountsTheSheetThatIsStillInPlace() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("sheets.ods").apply { writeText("ods") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.CALC,
            initialParts = List(3) { DocumentPart(it, "Sheet${it + 1}", "h$it") },
        )
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()

        fun moveArgs(from: Int, to: Int): String {
            fakeLok.unoLog.clear()
            viewModel.onIntent(EditorIntent.MoveCalcSheet(from, to))
            runCurrent()
            return fakeLok.unoLog.single { it.startsWith(".uno:Move:") }.removePrefix(".uno:Move:")
        }

        // The engine's Index is 1-based and names the sheet to insert before.
        assertEquals(sheetPlacement(index = 3, copy = false), moveArgs(from = 0, to = 1))
        // Past the last sheet: the engine appends.
        assertEquals(sheetPlacement(index = 4, copy = false), moveArgs(from = 0, to = 2))
        assertEquals(sheetPlacement(index = 1, copy = false), moveArgs(from = 1, to = 0))
        assertEquals(sheetPlacement(index = 2, copy = false), moveArgs(from = 2, to = 1))
    }

    /** Logged `.uno:Move` arguments of a move or copy within the open document. */
    private fun sheetPlacement(index: Int, copy: Boolean): String = mapOf(
        "UseCurrentDocument" to UnoArgValue.Bool(true),
        "Index" to UnoArgValue.Int32(index),
        "Copy" to UnoArgValue.Bool(copy),
    ).toString()

    private fun newEditor(file: File, lok: LokEngineGateway): EditorViewModel =
        newEditor(createCoordinator(file, lok), lok)

    private fun newEditor(coordinator: WorkingCopyCoordinator, lok: LokEngineGateway): EditorViewModel =
        EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))

    private fun EditorViewModel.open(file: File) =
        onIntent(EditorIntent.OpenDocument(DocumentUri(file.toURI().toString())))

    private fun createCoordinator(
        file: File,
        lok: LokEngineGateway,
        journalUpdates: MutableList<Pair<String, Boolean>> = mutableListOf(),
        onOriginWritten: () -> Unit = {},
        onWorkingCopy: (DocumentUri) -> Unit = {},
        writableOverride: (DocumentUri) -> Boolean = { true },
        // Kept last so existing call sites can pass it as a trailing lambda.
        originLastModifiedProvider: () -> Long = { 100L },
    ): WorkingCopyCoordinator {
        val root = tempFolder.newFolder("work_${System.nanoTime()}")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = root
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
                val target = runCatching { File(java.net.URI(uri.raw)) }.getOrDefault(file)
                OriginFileMetadata(
                    displayName = target.name,
                    mimeType = "application/vnd.oasis.opendocument.text",
                    sizeBytes = target.length(),
                    lastModifiedMillis = originLastModifiedProvider(),
                    isWritable = writableOverride(uri),
                )
            }
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                val source = runCatching { File(java.net.URI(uri.raw)) }.getOrDefault(file)
                destinationFile.parentFile?.mkdirs()
                source.copyTo(destinationFile, overwrite = true)
                onWorkingCopy(uri)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> =
                runCatching {
                    runCatching { File(java.net.URI(targetUri.raw)) }.getOrNull()?.let { dest ->
                        if (dest.canonicalPath != sourceFile.canonicalPath) {
                            sourceFile.copyTo(dest, overwrite = true)
                        }
                    }
                    onOriginWritten()
                }
        }
        val recentDao = object : RecentDocumentDao {
            override fun observeAll(): Flow<List<RecentDocumentEntity>> = MutableStateFlow(emptyList())
            override suspend fun upsert(entity: RecentDocumentEntity) = Unit
            override suspend fun findPinned(uriRaw: String): Boolean? = null
            override suspend fun setPinned(uriRaw: String, pinned: Boolean) = Unit
            override suspend fun updateFileSize(uriRaw: String, fileSizeBytes: Long) = Unit
            override suspend fun deleteByUri(uriRaw: String) = Unit
        }
        val journalDao = object : SessionJournalDao {
            override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? = null
            override fun observePendingRecoveryUris(): Flow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun findRecoverableSessionIds(): List<String> = emptyList()
            override suspend fun listPendingRecoveries(): List<SessionJournalEntity> = emptyList()
            override suspend fun findBySessionId(sessionId: String): SessionJournalEntity? = null
            override suspend fun upsert(entity: SessionJournalEntity) = Unit
            override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) {
                journalUpdates += state to unflushed
            }
            override suspend fun updateOriginBaseline(sessionId: String, originModifiedMillis: Long) = Unit
            override suspend fun updateOrigin(sessionId: String, originUriRaw: String, displayName: String) = Unit
            override suspend fun delete(sessionId: String) {
                journalUpdates += "DELETED" to false
            }
            override suspend fun deleteFinished(startedBefore: Long, liveSessionIds: Set<String>) = Unit
        }
        return WorkingCopyCoordinator(connector, recentDao, journalDao, lok, testDispatcher)
    }

    @Test
    fun longPressDragInText_selectsWordThenMovesOnlyTheSelectionEnd() = runTest {
        val sampleFile = tempFolder.newFile("drag.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()

        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(100), Twip(200)))
        runCurrent()
        val word = SelectionOverlayState(textSelectionRects = listOf(TwipRect(Twip(50), Twip(100), Twip(300), Twip(280))))
        val sessionId = viewModel.uiState.value.session!!.sessionId
        fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(sessionId, ViewId(0), word))
        runCurrent()
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.MOVE, Twip(900), Twip(200)))
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.MOVE, Twip(1500), Twip(600)))
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.END, Twip(1500), Twip(600)))
        // A stray MOVE after the gesture ended must not touch the selection.
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.MOVE, Twip(1), Twip(1)))
        advanceUntilIdle()

        assertEquals(
            listOf(
                // Never a double click: on a field it makes the engine open a dialog it does not have.
                "SELECT_TEXT:RESET:100,200",
                // Of the moves that wait only the newest is sent.
                "SELECT_TEXT:END:1500,600",
            ),
            fakeLok.touchLog,
        )
        assertEquals(listOf(".uno:SelectWord:{}"), fakeLok.unoLog.filter { "Select" in it })
    }

    @Test
    fun longPressInAText_waitsForTheClickToLeaveThePictureBeforeSelectingTheWord() = runTest {
        val sampleFile = tempFolder.newFile("beside.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!
        suspend fun report(overlay: SelectionOverlayState) {
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), overlay))
            runCurrent()
        }
        val picture = GraphicSelectionState(bounds = TwipRect(Twip(0), Twip(0), Twip(900), Twip(900)))
        report(SelectionOverlayState(graphicSelection = picture))
        fakeLok.unoLog.clear()

        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(3000), Twip(2000)))
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.MOVE, Twip(4000), Twip(2000)))
        runCurrent()
        assertEquals("the picture is still selected", emptyList<String>(), fakeLok.unoLog)

        report(SelectionOverlayState(caretRect = TwipRect(Twip(3000), Twip(1900), Twip(1), Twip(280)), isCaretVisible = true))
        assertEquals(listOf(".uno:SelectWord:{}"), fakeLok.unoLog)
        assertFalse("the drag waits for the word", fakeLok.touchLog.any { it.startsWith("SELECT_TEXT") })

        report(SelectionOverlayState(textSelectionRects = listOf(TwipRect(Twip(2800), Twip(1900), Twip(500), Twip(280)))))
        assertEquals(
            listOf(
                "TOUCH:DOWN:3000,2000:count=1:mod=0",
                "TOUCH:UP:3000,2000:count=1:mod=0",
                "SELECT_TEXT:END:4000,2000",
            ),
            fakeLok.touchLog,
        )
    }

    @Test
    fun longPressInAReadOnlyText_clicksOnlyWhereTheFingerIsOnNoWord() = runTest {
        val sampleFile = tempFolder.newFile("links.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway(forceReadOnly = true)
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!
        val word = SelectionOverlayState(
            textSelectionRects = listOf(TwipRect(Twip(2800), Twip(1900), Twip(500), Twip(280))),
        )
        suspend fun longPress(xTwip: Long, yTwip: Long) {
            fakeLok.eventsFlow.emit(
                LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), SelectionOverlayState()),
            )
            runCurrent()
            fakeLok.touchLog.clear()
            viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(xTwip), Twip(yTwip)))
            runCurrent()
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), word))
            runCurrent()
        }

        // A picture at the top of the document: there is no word the engine could go back to.
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(10), Twip(20)))
        advanceUntilIdle()
        assertEquals(
            listOf("SELECT_TEXT:RESET:10,20", "TOUCH:DOWN:10,20:count=1:mod=0", "TOUCH:UP:10,20:count=1:mod=0"),
            fakeLok.touchLog,
        )

        longPress(3000, 2000)
        assertEquals("a click would follow a link", listOf("SELECT_TEXT:RESET:3000,2000"), fakeLok.touchLog)
        longPress(3000, 1800)
        assertEquals("a little above the word", listOf("SELECT_TEXT:RESET:3000,1800"), fakeLok.touchLog)
        longPress(3000, 5000)
        assertEquals(
            listOf(
                "SELECT_TEXT:RESET:3000,5000",
                "TOUCH:DOWN:3000,5000:count=1:mod=0",
                "TOUCH:UP:3000,5000:count=1:mod=0",
            ),
            fakeLok.touchLog,
        )
    }

    @Test
    fun longPressOnASelectedPictureOrASlide_isStillADoubleClick() = runTest {
        val touches = listOf("TOUCH:DOWN:50,60:count=2:mod=0", "TOUCH:UP:50,60:count=2:mod=0")
        for (family in listOf(DocumentFamily.WRITER, DocumentFamily.IMPRESS)) {
            val sampleFile = tempFolder.newFile("press.$family").apply { writeText("content") }
            val fakeLok = TestLokGateway(family = family)
            val viewModel = newEditor(sampleFile, fakeLok)
            viewModel.open(sampleFile)
            advanceUntilIdle()
            if (family == DocumentFamily.WRITER) {
                val picture = GraphicSelectionState(bounds = TwipRect(Twip(0), Twip(0), Twip(900), Twip(900)))
                val overlay = SelectionOverlayState(graphicSelection = picture)
                val sessionId = viewModel.uiState.value.session!!.sessionId
                fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(sessionId, ViewId(0), overlay))
                advanceUntilIdle()
            }

            viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(50), Twip(60)))
            advanceUntilIdle()

            assertEquals("$family", touches, fakeLok.touchLog)
        }
    }

    @Test
    fun longPressDragInCalc_isAMouseDragAndCancelStillReleasesTheButton() = runTest {
        val calcFile = tempFolder.newFile("range.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        advanceUntilIdle()

        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.START, Twip(10), Twip(20)))
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.MOVE, Twip(3000), Twip(900)))
        viewModel.onIntent(EditorIntent.SendDocumentLongPressDrag(LongPressDragPhase.CANCEL, Twip(0), Twip(0)))
        advanceUntilIdle()

        assertEquals(
            listOf(
                "TOUCH:DOWN:10,20:count=1:mod=0",
                "TOUCH:MOVE:3000,900:count=1:mod=0",
                "TOUCH:UP:3000,900:count=1:mod=0",
            ),
            fakeLok.touchLog,
        )
    }

    private fun mouse(
        action: LokEngineGateway.TouchAction,
        x: Long,
        y: Long,
        clickCount: Int = 1,
        modifiers: Int = 0,
    ) = EditorIntent.SendDocumentMouse(action, Twip(x), Twip(y), clickCount, modifiers)

    @Test
    fun mouseDrag_isPressMovesAndReleaseWithOnlyTheNewestMoveWaiting() = runTest {
        val sampleFile = tempFolder.newFile("mouse.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()

        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 100, 200, modifiers = 0x1000))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 300, 200))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 500, 200))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 700, 200))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 700, 200))
        // The next press must not change the point the first one still had waiting.
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 10, 20))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 30, 20))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 30, 20))
        advanceUntilIdle()

        assertEquals(
            listOf(
                "TOUCH:DOWN:100,200:count=1:mod=4096",
                "TOUCH:MOVE:100,200:count=1:mod=4096",
                "TOUCH:MOVE:700,200:count=1:mod=4096",
                "TOUCH:UP:700,200:count=1:mod=4096",
                "TOUCH:DOWN:10,20:count=1:mod=0",
                "TOUCH:MOVE:10,20:count=1:mod=0",
                "TOUCH:MOVE:30,20:count=1:mod=0",
                "TOUCH:UP:30,20:count=1:mod=0",
            ),
            fakeLok.touchLog,
        )
        assertFalse("selecting is not an edit", viewModel.uiState.value.session!!.isModified)
    }

    @Test
    fun mouseDoubleClickInAText_selectsTheWordWithoutADoubleClickInTheEngine() = runTest {
        val sampleFile = tempFolder.newFile("word.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()
        fakeLok.unoLog.clear()

        for (clickCount in 1..3) {
            viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 50, 60, clickCount))
            viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 50, 60, clickCount))
        }
        advanceUntilIdle()

        assertEquals(
            listOf(
                "TOUCH:DOWN:50,60:count=1:mod=0",
                "TOUCH:UP:50,60:count=1:mod=0",
                "TOUCH:DOWN:50,60:count=3:mod=0",
                "TOUCH:UP:50,60:count=3:mod=0",
            ),
            fakeLok.touchLog,
        )
        assertEquals(listOf(".uno:SelectWord:{}"), fakeLok.unoLog)
        assertFalse(viewModel.uiState.value.session!!.isModified)
    }

    /** Double-clicks at (3000, 2000), with the cursor at the end of a line there, and reports [word] as selected. */
    private suspend fun TestScope.touchesAfterSelectingWord(fileName: String, word: TwipRect): List<String> {
        val sampleFile = tempFolder.newFile(fileName).apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!
        suspend fun report(overlay: SelectionOverlayState) {
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), overlay))
            runCurrent()
        }
        val caret = TwipRect(Twip(1000), Twip(1900), Twip(1), Twip(280))
        report(SelectionOverlayState(caretRect = caret, isCaretVisible = true))

        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 3000, 2000, clickCount = 2))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 3000, 2000, clickCount = 2))
        runCurrent()
        assertTrue(fakeLok.unoLog.contains(".uno:SelectWord:{}"))
        report(SelectionOverlayState(textSelectionRects = listOf(word)))
        advanceUntilIdle()
        return fakeLok.touchLog
    }

    @Test
    fun mouseDoubleClick_keepsTheWordAtTheCursorButNotOneOfAnEarlierLine() = runTest {
        val atCursor = TwipRect(Twip(400), Twip(1900), Twip(590), Twip(280))
        assertEquals(emptyList<String>(), touchesAfterSelectingWord("line.odt", atCursor))

        assertEquals(
            "clicked again to put the cursor back",
            listOf("TOUCH:DOWN:3000,2000:count=1:mod=0", "TOUCH:UP:3000,2000:count=1:mod=0"),
            touchesAfterSelectingWord("empty-line.odt", atCursor.copy(y = Twip(1600))),
        )
    }

    @Test
    fun mouseDoubleClickOnASelectedPicture_neverCarriesAModifier() = runTest {
        val sampleFile = tempFolder.newFile("picture.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()
        val session = viewModel.uiState.value.session!!
        val picture = GraphicSelectionState(bounds = TwipRect(Twip(0), Twip(0), Twip(900), Twip(900)))
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.SelectionChanged(session.sessionId, ViewId(0), SelectionOverlayState(graphicSelection = picture)),
        )
        advanceUntilIdle()

        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 50, 60, clickCount = 2, modifiers = 0x1000))
        assertTrue(viewModel.uiState.value.isMousePressed)
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 50, 60, clickCount = 2, modifiers = 0x1000))
        assertFalse(viewModel.uiState.value.isMousePressed)
        advanceUntilIdle()

        assertEquals(
            listOf("TOUCH:DOWN:50,60:count=2:mod=0", "TOUCH:UP:50,60:count=2:mod=0"),
            fakeLok.touchLog,
        )
    }

    @Test
    fun mouseMoveAndReleaseWithoutAPress_areIgnoredAndADoubleClickInASheetKeepsItsCount() = runTest {
        val sampleFile = tempFolder.newFile("click.ods").apply { writeText("content") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()

        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 1, 1))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 1, 1))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.DOWN, 50, 60, clickCount = 2))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.UP, 50, 60, clickCount = 2))
        viewModel.onIntent(mouse(LokEngineGateway.TouchAction.MOVE, 1, 1))
        advanceUntilIdle()

        assertEquals(
            listOf("TOUCH:DOWN:50,60:count=2:mod=0", "TOUCH:UP:50,60:count=2:mod=0"),
            fakeLok.touchLog,
        )
    }

    @Test
    fun graphicHandleDrag_grabsOnDownDropsOnUpAndMarksModified() = runTest {
        val deckFile = tempFolder.newFile("shape.odp").apply { writeText("slides") }
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        val viewModel = newEditor(deckFile, fakeLok)
        viewModel.open(deckFile)
        advanceUntilIdle()

        for ((action, x) in listOf(
            LokEngineGateway.TouchAction.DOWN to 100L,
            LokEngineGateway.TouchAction.MOVE to 400L,
            LokEngineGateway.TouchAction.UP to 800L,
        )) {
            viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.GRAPHIC_SE, action, Twip(x), Twip(50)))
        }
        advanceUntilIdle()

        assertEquals(listOf("SELECT_GRAPHIC:START:100,50", "SELECT_GRAPHIC:END:800,50"), fakeLok.touchLog)
        assertTrue(viewModel.uiState.value.session!!.isModified)
    }

    @Test
    fun textHandleDrag_movesTheMatchingEndAndIgnoresTheDown() = runTest {
        val sampleFile = tempFolder.newFile("handles.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        advanceUntilIdle()

        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.START, LokEngineGateway.TouchAction.DOWN, Twip(5), Twip(5)))
        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.START, LokEngineGateway.TouchAction.MOVE, Twip(40), Twip(5)))
        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.START, LokEngineGateway.TouchAction.UP, Twip(60), Twip(5)))
        advanceUntilIdle()

        assertEquals(listOf("SELECT_TEXT:START:40,5", "SELECT_TEXT:START:60,5"), fakeLok.touchLog)
        assertFalse(viewModel.uiState.value.session!!.isModified)
    }

    @Test
    fun readOnlyCalcSession_ignoresAutoFillHandleDragWhileAllowingRangeHandle() = runTest(testDispatcher) {
        val sheetFile = tempFolder.newFile("readonly_sheet.ods").apply { writeText("cells") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC, forceReadOnly = true)
        val viewModel = newEditor(sheetFile, fakeLok)
        viewModel.open(sheetFile)
        advanceUntilIdle()

        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.CELL_AUTO_FILL, LokEngineGateway.TouchAction.DOWN, Twip(1280), Twip(256)))
        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.CELL_AUTO_FILL, LokEngineGateway.TouchAction.MOVE, Twip(1280), Twip(768)))
        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.CELL_AUTO_FILL, LokEngineGateway.TouchAction.UP, Twip(1280), Twip(768)))
        viewModel.onIntent(EditorIntent.DragSelectionHandle(SelectionHandleKind.CELL_RANGE_TOP_LEFT, LokEngineGateway.TouchAction.MOVE, Twip(0), Twip(0)))
        advanceUntilIdle()

        assertEquals(listOf("SELECT_TEXT:START:0,0"), fakeLok.touchLog)
        assertFalse(viewModel.uiState.value.session!!.isModified)
    }

    @Test
    fun droppedImage_releasesTheDropGrantOnlyAfterTheImageWasCopied() = runTest {
        val docFile = tempFolder.newFile("host.odt").apply { writeText("content") }
        val image = tempFolder.newFile("photo.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val events = mutableListOf<String>()
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(
            docFile,
            fakeLok,
            onWorkingCopy = { uri -> if (uri.raw.endsWith("photo.png")) events += "COPY" },
        )
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(docFile)
        advanceUntilIdle()

        viewModel.onIntent(
            EditorIntent.HandleDroppedImage(DocumentUri(image.toURI().toString()), Twip(10), Twip(20)) {
                events += "RELEASE"
            },
        )
        // The drop callback has returned, but the copy has not run yet: the grant must still be held.
        assertTrue(events.isEmpty())
        advanceUntilIdle()

        assertEquals(listOf("COPY", "RELEASE"), events)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:InsertGraphic:") })
    }

    @Test
    fun closeDocumentFromBack_setsIsClosingBlocksInputWhileSavingAndResetsOnFailure() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("close_progress.odt").apply { writeText("content") }
        val gate = CompletableDeferred<Unit>()
        val fakeLok = TestLokGateway().apply { saveGate = gate }
        var failOriginWrite = false
        val coordinator = createCoordinator(
            sampleFile,
            fakeLok,
            onOriginWritten = { if (failOriginWrite) throw java.io.IOException("disk full") },
        )
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.MarkDocumentModified)

        // Start Back close while native save is suspended on gate
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertTrue("isClosing must be true while close-save is in progress", viewModel.uiState.value.isClosing)

        // Edits and duplicate Back presses during close-save must be ignored
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertTrue(fakeLok.unoLog.isEmpty())

        // Simulate write failure -> isClosing resets so user can retry or leave
        failOriginWrite = true
        gate.complete(Unit)
        runCurrent()
        assertFalse("isClosing must reset when close-save fails", viewModel.uiState.value.isClosing)
        assertEquals(0, fakeLok.closeSessionCount)

        // Second Back without new edits leaves cleanly
        viewModel.sideEffects.test {
            // Drain ShowError from first failed close
            assertTrue(awaitItem() is EditorSideEffect.ShowError)
            viewModel.onIntent(EditorIntent.RequestNavigateBack)
            runCurrent()
            assertEquals(EditorSideEffect.FinishDocumentActivity, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(1, fakeLok.closeSessionCount)
    }

    @Test
    fun droppedImageWithoutAnOpenDocument_releasesTheGrantAtOnce() = runTest {
        val docFile = tempFolder.newFile("none.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(docFile, fakeLok)
        var releases = 0

        viewModel.onIntent(EditorIntent.HandleDroppedImage(DocumentUri("file:///x.png"), Twip(1), Twip(1)) { releases++ })
        advanceUntilIdle()

        assertEquals(1, releases)
    }

    @Test
    fun formulaDocument_showsItsStoredMarkupWhenOpened() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("stored.odf").apply { writeText("math") }
        val fakeLok = TestLokGateway(family = DocumentFamily.MATH).apply { formula = "a < b" }
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()
        assertEquals("a < b", viewModel.uiState.value.starMathState.markupText)
        assertFalse(viewModel.uiState.value.starMathState.isDirty)

        fakeLok.eventsFlow.emit(
            LokCallbackEvent.ContextChanged(viewModel.uiState.value.session!!.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH),
        )
        runCurrent()
        assertEquals("a < b", viewModel.uiState.value.starMathState.markupText)
    }

    @Test
    fun formulaDocument_storesTypedTextAtOnceAndPaintsItWhenApplied() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("typed.odf").apply { writeText("math") }
        val fakeLok = TestLokGateway(family = DocumentFamily.MATH)
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.UpdateStarMathMarkup("a"))
        viewModel.onIntent(EditorIntent.InsertStarMathSymbol("over"))
        viewModel.onIntent(EditorIntent.CommitStarMathMarkup("a over b"))
        runCurrent()

        assertEquals(listOf("a:false", "a over:false", "a over b:true"), fakeLok.formulaLog)
        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertFalse(viewModel.uiState.value.starMathState.isDirty)
        // The command is for a formula inside another document.
        assertTrue(fakeLok.unoLog.none { it.startsWith(UnoCommand.MATH_SET_FORMULA.command) })
        advanceUntilIdle()
    }

    @Test
    fun starMathCursorTracking_insertsSymbolAtCaretPositionInsteadOfAlwaysAppending() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("formula.odf").apply { writeText("math") }
        val fakeLok = TestLokGateway(family = DocumentFamily.MATH)
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.UpdateStarMathMarkup("a b"))
        viewModel.onIntent(EditorIntent.UpdateStarMathCursor(1))
        assertEquals(1, viewModel.uiState.value.starMathState.cursorPosition)

        viewModel.onIntent(EditorIntent.InsertStarMathSymbol("+-"))
        assertEquals("a +- b", viewModel.uiState.value.starMathState.markupText)
        assertEquals(4, viewModel.uiState.value.starMathState.cursorPosition)
    }

    @Test
    fun saveAsTemplate_addsTheDocumentToTheTemplatesUnlessItHasAPassword() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("letter.odt")
        ZipOutputStream(sampleFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write("<office:document-content/>".toByteArray())
            zip.closeEntry()
        }
        val fakeLok = TestLokGateway()
        val templates = mutableMapOf<String, String>()
        val templateStore = object : TemplateStore {
            override suspend fun addTemplate(
                name: String,
                family: DocumentFamily,
                write: suspend (File) -> Unit,
            ): Result<DocumentTemplateItem> = runCatching {
                val target = tempFolder.newFile()
                write(target)
                templates[name] = target.readText()
                DocumentTemplateItem(name, name, family, family.templateExtension!!, target.absolutePath)
            }
        }
        val viewModel = EditorViewModel(
            createCoordinator(sampleFile, fakeLok),
            fakeLok,
            DocumentSecurityInspector(testDispatcher),
            templateStore = templateStore,
        )
        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.SaveAsTemplate("  "))
            runCurrent()
            expectNoEvents()
            viewModel.onIntent(EditorIntent.SaveAsTemplate("편지"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowTemplateSavedToast("편지"), awaitItem())
            assertEquals(mapOf("편지" to "EXPORTED-ott"), templates)
            assertFalse(viewModel.uiState.value.isExporting)
            assertFalse(viewModel.uiState.value.session!!.isModified)

            viewModel.onIntent(EditorIntent.SaveEncryptedCopy("Pass#2026"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowEncryptedToast, awaitItem())
            val savesBefore = fakeLok.saveWorkingCopyCount
            viewModel.onIntent(EditorIntent.SaveAsTemplate("비밀"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_template_encrypted), awaitItem())
            assertEquals(savesBefore, fakeLok.saveWorkingCopyCount)
            assertEquals(setOf("편지"), templates.keys)
        }
    }

    @Test
    fun nonOdfEncryptAndSaveFailure_keepsSubsequentPlainSaveWorking() = runTest(testDispatcher) {
        val docxFile = tempFolder.newFile("notes.docx").apply { writeText("docx-v1") }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(docxFile, fakeLok)

        viewModel.open(docxFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.SaveEncryptedCopy("secret-pass"))
            runCurrent()
            val err = awaitItem()
            assertTrue(err is EditorSideEffect.ShowError)
            assertEquals(R.string.editor_error_encrypt_save, (err as EditorSideEffect.ShowError).messageRes)

            // Subsequent regular save succeeds without being poisoned by the rejected password!
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun openDocument_ignoresDuplicateInFlightOpen_andReleasesSessionIfSwitchedDuringSecurityScan() = runTest(testDispatcher) {
        val docA = tempFolder.newFile("first.odt").apply { writeText("doc-a") }
        val docB = tempFolder.newFile("second.odt").apply { writeText("doc-b") }
        val openGate = CompletableDeferred<Unit>()
        val securityDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        val fakeLok = TestLokGateway().apply { this.openGate = openGate }
        val coordinator = createCoordinator(docA, fakeLok)
        val viewModel = EditorViewModel(coordinator, fakeLok, DocumentSecurityInspector(securityDispatcher))

        val uriA = DocumentUri(docA.toURI().toString())
        val uriB = DocumentUri(docB.toURI().toString())

        // Repeated OpenDocument/RetryOpen for the same URI while loading must not open a second session.
        viewModel.onIntent(EditorIntent.OpenDocument(uriA))
        viewModel.onIntent(EditorIntent.OpenDocument(uriA))
        viewModel.onIntent(EditorIntent.RetryOpen)
        runCurrent()
        assertEquals(1, fakeLok.openSessionCount)

        // Let docA finish engine open and pause inside the security scan before the UI owns it.
        openGate.complete(Unit)
        runCurrent()
        assertNull(viewModel.uiState.value.session)

        // Switching to docB cancels docA's openJob mid-publish: docA's already-opened session must be released.
        viewModel.onIntent(EditorIntent.OpenDocument(uriB))
        runCurrent()
        securityDispatcher.scheduler.advanceUntilIdle()
        runCurrent()
        securityDispatcher.scheduler.advanceUntilIdle()
        advanceUntilIdle()

        assertEquals(2, fakeLok.openSessionCount)
        assertEquals(1, fakeLok.closeSessionCount)
        assertEquals("second.odt", viewModel.uiState.value.session?.displayName)
    }

    @Test
    fun encryptAndSave_and_signWithX509_surfaceConflictWhenOriginChangedExternally() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("conflict_sec.odt")
        java.util.zip.ZipOutputStream(docFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write("<office:document-content><text:p>Original</text:p></office:document-content>".toByteArray())
            zip.closeEntry()
        }
        var originModifiedMillis = 1_000L
        val fakeLok = TestLokGateway()
        val coordinator = createCoordinator(docFile, fakeLok) { originModifiedMillis }
        val viewModel = newEditor(coordinator, fakeLok)

        viewModel.open(docFile)
        runCurrent()

        originModifiedMillis = 9_000L
        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Auditor Lee"))
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.OpenConflictComparison)
            assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
            assertNotNull(viewModel.uiState.value.activeConflict)

            viewModel.onIntent(EditorIntent.SaveEncryptedCopy("Pass#2026"))
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.OpenConflictComparison)
            assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun readOnlySession_blocksMutatingUnoJsDialogBezierAndLayers_whileAllowingReadAndClose() = runTest(testDispatcher) {
        val drawFile = tempFolder.newFile("locked.odg").apply { writeText("drawing") }
        val fakeLok = TestLokGateway(family = DocumentFamily.DRAW, forceReadOnly = true)
        val viewModel = newEditor(drawFile, fakeLok)

        viewModel.open(drawFile)
        runCurrent()
        assertTrue(viewModel.uiState.value.session!!.isReadOnly)

        // Mutating UNO and editing dialogs are blocked; pure read/copy commands still pass.
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.PASTE))
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.PARAGRAPH_DIALOG))
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.COPY))
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.SELECT_ALL))

        // Bezier mode, layer visibility/selection, formula bar edits, StarMath edits are all blocked.
        viewModel.onIntent(EditorIntent.ToggleBezierMode)
        viewModel.onIntent(EditorIntent.ToggleDrawLayerVisibility(0))
        viewModel.onIntent(EditorIntent.SelectDrawLayer(1))
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("=1+1"))
        viewModel.onIntent(EditorIntent.UpdateStarMathMarkup("a + b"))

        // JSDialog edits are blocked, while closing/cancelling a dialog is still allowed.
        viewModel.onIntent(EditorIntent.DispatchJsDialogEvent("7", "ok", "click"))
        viewModel.onIntent(EditorIntent.DispatchJsDialogEvent("7", "cancel", "close"))
        runCurrent()

        assertEquals(listOf(".uno:Copy:{}", ".uno:SelectAll:{}"), fakeLok.unoLog)
        assertEquals(listOf("7:cancel:close"), fakeLok.jsDialogLog)
        assertFalse(viewModel.uiState.value.impressDrawState.isBezierEditMode)
        assertTrue(viewModel.uiState.value.impressDrawState.layers.first().isVisible)
        assertFalse(viewModel.uiState.value.calcState.isFormulaEditing)
        assertFalse(viewModel.uiState.value.starMathState.isDirty)
    }

    @Test
    fun engineExceptionsInFireAndForgetAndPointerQueue_surfaceErrorAndKeepPointerQueueAlive() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("resilient.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway().apply {
            throwOnNextUno = true
            throwOnNextTouch = true
        }
        val viewModel = newEditor(sampleFile, fakeLok)
        viewModel.open(sampleFile)
        runCurrent()

        viewModel.sideEffects.test {
            // Fire-and-forget UNO exception surfaces ShowError instead of crashing viewModelScope.
            viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
            runCurrent()
            val unoErr = awaitItem() as EditorSideEffect.ShowError
            assertEquals(R.string.editor_error_engine, unoErr.messageRes)

            // First tap throws inside pointerQueue; second tap MUST still be processed (queue stays alive).
            viewModel.onIntent(EditorIntent.SendDocumentTap(Twip(100), Twip(200)))
            viewModel.onIntent(EditorIntent.SendDocumentTap(Twip(300), Twip(400)))
            runCurrent()
            val tapErr = awaitItem() as EditorSideEffect.ShowError
            assertEquals(R.string.editor_error_engine, tapErr.messageRes)
            assertTrue(fakeLok.touchLog.any { it.contains("300,400") })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun earlyLokEventsDuringOpenAndSecurityScan_areBufferedAndAppliedOnceReady() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("early_events.odt").apply { writeText("content") }
        val securityDispatcher = StandardTestDispatcher(TestCoroutineScheduler())
        var openedSessionId: SessionId? = null
        val fakeLok = TestLokGateway().apply {
            onOpenSession = { sessionId ->
                openedSessionId = sessionId
                // Emitted synchronously during openSession, BEFORE acquireAndOpenSession returns.
                eventsFlow.tryEmit(LokCallbackEvent.ContextChanged(sessionId, ViewId(0), EditingContext.WRITER_TEXT))
                // Noise from another split-screen window must be ignored when draining.
                eventsFlow.tryEmit(LokCallbackEvent.UnoStateChanged(SessionId("other-window"), ViewId(0), UnoCommand.ITALIC, "true"))
            }
        }
        val viewModel = EditorViewModel(
            createCoordinator(sampleFile, fakeLok),
            fakeLok,
            DocumentSecurityInspector(securityDispatcher),
        )

        viewModel.open(sampleFile)
        runCurrent()
        // Engine open completed, now paused inside securityInspector before Ready.
        assertNotNull(openedSessionId)
        assertNull(viewModel.uiState.value.session)

        // Emit another callback while the security scan is still running.
        fakeLok.eventsFlow.tryEmit(LokCallbackEvent.UnoStateChanged(openedSessionId!!, ViewId(0), UnoCommand.BOLD, "true"))
        runCurrent()

        // Complete security scan -> session becomes Ready and buffered events apply cleanly.
        securityDispatcher.scheduler.advanceUntilIdle()
        runCurrent()
        securityDispatcher.scheduler.advanceUntilIdle()
        advanceUntilIdle()

        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        assertEquals(EditingContext.WRITER_TEXT, viewModel.uiState.value.activeContext)
        assertTrue(viewModel.uiState.value.formattingState.isBold)
        assertFalse("Events from other sessions must not leak into this window", viewModel.uiState.value.formattingState.isItalic)
    }

    @Test
    fun closeDocumentFromBack_transitionsToClosedPhaseAndBlocksSubsequentIntents() = runTest(testDispatcher) {
        val sampleFile = tempFolder.newFile("close_state.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(sampleFile, fakeLok)

        viewModel.open(sampleFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()

        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertFalse(viewModel.uiState.value.isClosing)

        // Any subsequent editing intent while Closed must be ignored.
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        runCurrent()
        assertTrue(fakeLok.unoLog.isEmpty())
    }

    @Test
    fun calcFreezePanes_alwaysSendsBothCountsSoTheResultDoesNotDependOnThePreviousFreeze() = runTest(testDispatcher) {
        val sheetFile = tempFolder.newFile("budget.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(sheetFile, fakeLok)

        viewModel.open(sheetFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!

        // The cursor is still on A1: nothing to freeze, and nothing must be claimed frozen.
        viewModel.onIntent(EditorIntent.ToggleCalcFreezePanes(CalcFreezeMode.AT_CURSOR))
        runCurrent()
        assertTrue(fakeLok.unoLog.isEmpty())
        assertFalse(viewModel.uiState.value.calcState.isFrozenPanes)

        viewModel.onIntent(EditorIntent.ToggleCalcFreezePanes(CalcFreezeMode.FIRST_ROW))
        runCurrent()
        assertEquals(freezeCommands(columns = 0, rows = 1), fakeLok.unoLog)
        assertEquals("only the engine's answer counts", 0, viewModel.uiState.value.calcState.frozenRowCount)
        for ((command, state) in listOf(UnoCommand.CALC_FREEZE_PANES_COLUMN to "0 / 0", UnoCommand.CALC_FREEZE_PANES_ROW to "1 / 0")) {
            fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), command, state))
        }
        runCurrent()
        assertEquals(1, viewModel.uiState.value.calcState.frozenRowCount)

        // First column replaces first row instead of adding to it.
        fakeLok.unoLog.clear()
        viewModel.onIntent(EditorIntent.ToggleCalcFreezePanes(CalcFreezeMode.FIRST_COLUMN))
        runCurrent()
        assertEquals(freezeCommands(columns = 1, rows = 0), fakeLok.unoLog)

        // Unfreezing works even when the app did not know the file was opened frozen.
        fakeLok.unoLog.clear()
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.UnoStateChanged(session.sessionId, ViewId(0), UnoCommand.CALC_FREEZE_PANES, "false"),
        )
        runCurrent()
        viewModel.onIntent(EditorIntent.ToggleCalcFreezePanes(CalcFreezeMode.UNFREEZE))
        runCurrent()
        assertEquals(freezeCommands(columns = 0, rows = 0), fakeLok.unoLog)
        assertFalse(viewModel.uiState.value.calcState.isFrozenPanes)
    }

    @Test
    fun unprotectSheet_runsOnlyWhenTheEngineWouldNotAskForAPassword() = runTest(testDispatcher) {
        val sheets = listOf(
            DocumentPart(0, "Open", "p0"),
            DocumentPart(1, "Plain", "p1", isProtected = true),
            DocumentPart(2, "Secret", "p2", isProtected = true),
            DocumentPart(3, "Renamed", "p3", isProtected = true),
        )
        val book = tempFolder.newFile("protected.ods").apply {
            writeOds("""<table:table table:name="Plain" table:protected="true"/><table:table table:name="Secret" table:protection-key="YQ=="/>""")
        }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC, initialParts = sheets)
        val viewModel = newEditor(book, fakeLok)
        viewModel.open(book)
        runCurrent()

        viewModel.sideEffects.test {
            for ((sheet, message) in listOf(
                0 to R.string.editor_error_sheet_not_protected,
                2 to R.string.editor_error_sheet_password,
                3 to R.string.editor_error_sheet_password,
            )) {
                viewModel.onIntent(EditorIntent.UnprotectCalcSheet(sheet))
                runCurrent()
                assertEquals(EditorSideEffect.ShowError(message), awaitItem())
            }
            assertTrue(fakeLok.unoLog.isEmpty())

            viewModel.onIntent(EditorIntent.UnprotectCalcSheet(1))
            runCurrent()
            assertEquals(listOf(".uno:Protect:{Protect=Bool(value=false)}"), fakeLok.unoLog)
            assertEquals(listOf(1), fakeLok.selectPartLog)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun writeOdt(file: File, text: String) = ZipOutputStream(file.outputStream()).use { zip ->
        for ((name, content) in listOf(
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "content.xml" to "<office:document-content><text:p>$text</text:p></office:document-content>",
        )) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }

    private suspend fun signatureIn(file: File) =
        DocumentSecurityInspector(testDispatcher).inspectSecurity(file.absolutePath).signatureState

    @Test
    fun editTheEngineDoesNotReport_isFoundInItsUndoList() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("moved.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "undo list $undoActions") } }
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        fun badge() = viewModel.uiState.value.syncStatus
        fun content() = ZipFile(docFile).use { zip -> zip.getInputStream(zip.getEntry("content.xml")).reader().readText() }
        fakeLok.undoActions = 1
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        assertEquals(SyncBadgeState.SAVED, badge())

        // A click that changes nothing leaves the document saved.
        viewModel.onIntent(EditorIntent.SendDocumentTap(Twip(10), Twip(10)))
        advanceTimeBy(501)
        runCurrent()
        assertEquals(SyncBadgeState.SAVED, badge())

        // A picture dragged with the mouse: shown as modified, and saved with the next checkpoint.
        val saves = fakeLok.saveWorkingCopyCount
        for (action in listOf(LokEngineGateway.TouchAction.DOWN, LokEngineGateway.TouchAction.UP)) {
            viewModel.onIntent(EditorIntent.SendDocumentMouse(action, Twip(10), Twip(10), 1, 0))
        }
        fakeLok.undoActions = 2
        advanceTimeBy(501)
        runCurrent()
        assertEquals(SyncBadgeState.MODIFIED_LOCAL, badge())
        advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
        runCurrent()
        assertEquals(saves + 1, fakeLok.saveWorkingCopyCount)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()

        // Back right after one more, before anything had time to notice it.
        fakeLok.undoActions = 3
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        advanceUntilIdle()
        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertTrue(content(), "undo list 3" in content())
    }

    @Test
    fun signedDocument_neverLeavesOutAnEditToKeepItsSignature() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed_moved.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "undo list $undoActions") } }
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        fun content() = ZipFile(docFile).use { zip -> zip.getInputStream(zip.getEntry("content.xml")).reader().readText() }

        viewModel.sideEffects.test {
            // Typed while the file is being signed: not in the signed file, so not saved either.
            fakeLok.saveGate = CompletableDeferred()
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            fakeLok.saveGate!!.complete(Unit)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignedToast, awaitItem())
            assertEquals(EditorSideEffect.ShowSignatureLossNotice, awaitItem())
            assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)
            val saves = fakeLok.saveWorkingCopyCount
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(saves + 1, fakeLok.saveWorkingCopyCount)
            assertEquals(SignatureState.NONE, signatureIn(docFile))

            // An edit the engine did not report, right before saving.
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignedToast, awaitItem())
            fakeLok.undoActions = 5
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignatureLossNotice, awaitItem())
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertTrue(content(), "undo list 5" in content())
            assertEquals(SignatureState.NONE, viewModel.uiState.value.securityState.signatureState)

            // The checkpoint of an edit ends the signature as well.
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignedToast, awaitItem())
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            assertEquals(EditorSideEffect.ShowSignatureLossNotice, awaitItem())
            viewModel.onIntent(EditorIntent.OnAppBackgrounded)
            runCurrent()
            assertEquals(SignatureState.NONE, viewModel.uiState.value.securityState.signatureState)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun signedDocument_keepsItsSignatureWhenBackWritesIt() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed_back.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "saved by the engine") } }
        var isOriginBroken = true
        val coordinator = createCoordinator(docFile, fakeLok, onOriginWritten = { if (isOriginBroken) throw java.io.IOException("offline") })
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
        runCurrent()
        assertEquals("the origin lacks the signature", SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)

        isOriginBroken = false
        writeOdt(docFile, "v1")
        val saves = fakeLok.saveWorkingCopyCount
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        advanceUntilIdle()
        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertEquals(saves, fakeLok.saveWorkingCopyCount)
        assertEquals(SignatureState.UNTRUSTED_CERT, signatureIn(docFile))
    }

    @Test
    fun failedPasswordOnASignedDocument_doesNotReachTheOriginWithTheNextSave() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed_password.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "saved by the engine") } }
        fakeLok.onSaveCopy = { writeOdt(it, "saved by the engine") }
        var isOriginBroken = false
        val coordinator = createCoordinator(docFile, fakeLok, onOriginWritten = { if (isOriginBroken) throw java.io.IOException("offline") })
        val viewModel = newEditor(coordinator, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
        runCurrent()
        isOriginBroken = true
        viewModel.onIntent(EditorIntent.SaveEncryptedCopy("secret-123"))
        advanceUntilIdle()
        isOriginBroken = false

        viewModel.onIntent(EditorIntent.SaveToOrigin)
        advanceUntilIdle()
        val inFile = DocumentSecurityInspector(testDispatcher).inspectSecurity(docFile.absolutePath)
        assertFalse(inFile.isPasswordEncrypted)
        assertFalse(viewModel.uiState.value.securityState.isPasswordEncrypted)
        assertEquals(SignatureState.UNTRUSTED_CERT, inFile.signatureState)
        assertEquals(SignatureState.UNTRUSTED_CERT, viewModel.uiState.value.securityState.signatureState)
    }

    @Test
    fun failedSigning_leavesTheSignedOriginAlone() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed_twice.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "saved by the engine") } }
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
        runCurrent()
        assertEquals(SignatureState.UNTRUSTED_CERT, signatureIn(docFile))

        // The engine writes something that cannot be signed.
        fakeLok.onSaveWorkingCopy = { File(it).writeText("no archive") }
        viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
        runCurrent()
        assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        advanceUntilIdle()
        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertEquals(SignatureState.UNTRUSTED_CERT, signatureIn(docFile))
    }

    @Test
    fun signingWhileTypingInAShape_leavesTheShapeFirst() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed_slide.odp").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        fakeLok.onSaveWorkingCopy = { writeOdt(File(it), "undo list ${fakeLok.undoActions}") }
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        val sessionId = viewModel.uiState.value.session!!.sessionId
        suspend fun report(overlay: SelectionOverlayState) =
            fakeLok.eventsFlow.emit(LokCallbackEvent.SelectionChanged(sessionId, ViewId(0), overlay))
        report(SelectionOverlayState(caretRect = TwipRect(Twip(1000), Twip(1900), Twip(1), Twip(280)), isCaretVisible = true))
        runCurrent()
        // The engine lists what was typed once the shape is left.
        fakeLok.onKeyEvent = { keyCode ->
            assertEquals(LokVclKeyCodes.KEY_ESCAPE, keyCode)
            fakeLok.undoActions = 1
            report(SelectionOverlayState())
        }

        viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
        runCurrent()
        viewModel.onIntent(EditorIntent.SendDocumentTap(Twip(10), Twip(10)))
        advanceTimeBy(501)
        runCurrent()
        assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)
        assertEquals(SignatureState.UNTRUSTED_CERT, viewModel.uiState.value.securityState.signatureState)
        assertEquals(SignatureState.UNTRUSTED_CERT, signatureIn(docFile))
    }

    @Test
    fun secondBackAfterAConflict_leavesThoughTheEngineWroteNewEdits() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("conflict_back.odt").also { writeOdt(it, "v1") }
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "undo list $undoActions") } }
        var originMillis = 100L
        val viewModel = newEditor(createCoordinator(docFile, fakeLok) { originMillis }, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        fakeLok.undoActions = 1
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
        runCurrent()
        fakeLok.undoActions = 2
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        writeOdt(docFile, "by someone else")
        originMillis = 9_000L

        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
        val saves = fakeLok.saveWorkingCopyCount
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertTrue("$saves saves before", fakeLok.saveWorkingCopyCount <= saves + 1)
    }

    @Test
    fun signedDocument_keepsItsSignatureUntilAnEditIsSaved() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("signed.odt").also { writeOdt(it, "v1") }
        var originModifiedMillis = 1_000L
        val fakeLok = TestLokGateway().apply { onSaveWorkingCopy = { writeOdt(File(it), "saved by the engine") } }
        val viewModel = newEditor(createCoordinator(docFile, fakeLok) { originModifiedMillis }, fakeLok)
        viewModel.open(docFile)
        runCurrent()
        fun shownStates() = viewModel.uiState.value.let { listOf(it.securityState.signatureState, it.session?.signatureState) }
        suspend fun stateInFile() = signatureIn(docFile)
        val signed = SignatureState.UNTRUSTED_CERT

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignedToast, awaitItem())

            // Nothing was edited: the engine, which would drop the signature, stays out of it.
            val engineSaves = fakeLok.saveWorkingCopyCount
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(engineSaves, fakeLok.saveWorkingCopyCount)
            assertEquals(signed, stateInFile())
            assertEquals(listOf(signed, signed), shownStates())

            // The first edit says what saving it costs; afterwards the state shown is the one in the file.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSignatureLossNotice, awaitItem())
            expectNoEvents()
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(SignatureState.NONE, stateInFile())
            assertEquals(listOf(SignatureState.NONE, SignatureState.NONE), shownStates())

            // Overwriting someone else's version with the signed one keeps the signature too.
            originModifiedMillis = 9_000L
            writeOdt(docFile, "changed elsewhere")
            viewModel.onIntent(EditorIntent.SignDocumentWithX509("Director Park"))
            runCurrent()
            assertTrue(awaitItem() is EditorSideEffect.OpenConflictComparison)
            viewModel.onIntent(EditorIntent.ResolveConflictKeepMine)
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedToast, awaitItem())
            assertEquals(signed, stateInFile())
            assertEquals(listOf(signed, signed), shownStates())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun sheetTabColors_comeFromTheWorkingCopyAndOutliveTheEnginesPartList() = runTest(testDispatcher) {
        fun colored(color: String) = "<style name=\"ta1\"><table-properties tab-color=\"$color\"/></style>" +
            "<table:table table:name=\"Sales\" table:style-name=\"ta1\"/>"
        val sheets = listOf(DocumentPart(0, "Sales", "p0"), DocumentPart(1, "Costs", "p1"))
        val book = tempFolder.newFile("colored.ods").apply { writeOds(colored("#1976d2")) }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC, initialParts = sheets)
        val viewModel = newEditor(book, fakeLok)
        viewModel.open(book)
        runCurrent()
        fun shown() = viewModel.uiState.value.calcState.sheetTabColors
        assertEquals(mapOf("Sales" to "#1976D2"), shown())

        fakeLok.onSaveWorkingCopy = { File(it).writeOds(colored("#388e3c")) }
        viewModel.onIntent(EditorIntent.SetCalcSheetTabColor(0, "#388E3C"))
        runCurrent()
        // The engine reports the change itself, which must not put the checkpoint off.
        val sessionId = viewModel.uiState.value.session!!.sessionId
        fakeLok.eventsFlow.emit(LokCallbackEvent.UnoStateChanged(sessionId, ViewId(0), UnoCommand.MODIFIED_STATUS, "true"))
        runCurrent()
        assertEquals("not before the engine did it", mapOf("Sales" to "#1976D2"), shown())
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals("well before the idle checkpoint", mapOf("Sales" to "#388E3C"), shown())

        val session = viewModel.uiState.value.session!!
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.DocumentSizeOrPartsChanged(
                sessionId = session.sessionId,
                viewId = session.primaryViewId,
                sizeTwips = TwipRect.A4_PAGE,
                currentPart = 0,
                parts = sheets.map { it.copy(hash = it.hash + "x") },
            ),
        )
        runCurrent()
        assertEquals(mapOf("Sales" to "#388E3C"), shown())

        // Between the rename and the next checkpoint the tab is found by its new name.
        viewModel.onIntent(EditorIntent.RenameCalcSheet(0, "Sales 2"))
        runCurrent()
        assertEquals("#388E3C", shown()["Sales 2"])
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals("the file still has the old name here", mapOf("Sales" to "#388E3C"), shown())

        // A file that cannot tell changes nothing.
        fakeLok.onSaveWorkingCopy = { File(it).writeText("unreadable") }
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        assertEquals(mapOf("Sales" to "#388E3C"), shown())
    }

    private fun File.writeOds(tables: String) {
        val content = """<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" """ +
            """xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0">$tables</office:document-content>"""
        java.util.zip.ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun slideCommandsAndSlideshow_waitForTheSlidesWhileMastersOrNotesAreShown() = runTest(testDispatcher) {
        val deck = tempFolder.newFile("views.odp").apply { writeText("slides") }
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        val viewModel = newEditor(deck, fakeLok)
        viewModel.open(deck)
        runCurrent()

        viewModel.onIntent(EditorIntent.SetSlideViewMode(SlideViewMode.NOTES))
        runCurrent()
        assertEquals(SlideViewMode.NOTES, viewModel.uiState.value.impressDrawState.viewMode)

        viewModel.sideEffects.test {
            for (intent in listOf(
                EditorIntent.AddSlide,
                EditorIntent.DuplicateSlide(0),
                EditorIntent.DeleteSlide(0),
                EditorIntent.MoveSlide(0, 1),
                EditorIntent.ToggleHideSlide(0),
            )) {
                viewModel.onIntent(intent)
                runCurrent()
                assertEquals("$intent", EditorSideEffect.ShowError(R.string.editor_error_not_showing_slides), awaitItem())
            }
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(fakeLok.unoLog.isEmpty() && fakeLok.movePartLog.isEmpty())

        viewModel.onIntent(EditorIntent.StartSlideshow)
        assertFalse(viewModel.uiState.value.impressDrawState.slideshow.isActive)
        runCurrent()
        assertTrue(viewModel.uiState.value.impressDrawState.slideshow.isActive)
        assertEquals(listOf(SlideViewMode.NOTES, SlideViewMode.NORMAL), fakeLok.viewModeLog)

        // From the notes the master toggle leads back to the slides, not on to the masters.
        viewModel.onIntent(EditorIntent.StopSlideshow)
        viewModel.onIntent(EditorIntent.SetSlideViewMode(SlideViewMode.NOTES))
        runCurrent()
        viewModel.onIntent(EditorIntent.ToggleMasterView)
        runCurrent()
        assertEquals(SlideViewMode.NORMAL, viewModel.uiState.value.impressDrawState.viewMode)
        assertEquals(EditingContext.SLIDE_PAGE, viewModel.uiState.value.activeContext)
    }

    private fun freezeCommands(columns: Int, rows: Int): List<String> = listOf(
        ".uno:FreezePanesColumn:{Index=Int32(value=$columns)}",
        ".uno:FreezePanesRow:{Index=Int32(value=$rows)}",
    )

    @Test
    fun commandForTheOldSheet_goesBackToItWhileTheTappedSheetIsStillOpening() = runTest(testDispatcher) {
        val sheetFile = tempFolder.newFile("quick_taps.ods").apply { writeText("a") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.CALC,
            initialParts = listOf(DocumentPart(0, "Sheet1", "h0"), DocumentPart(1, "Sheet2", "h1")),
        )
        val viewModel = newEditor(sheetFile, fakeLok)
        viewModel.open(sheetFile)
        runCurrent()

        fakeLok.selectPartGate = CompletableDeferred()
        viewModel.onIntent(EditorIntent.SelectPart(1))
        viewModel.onIntent(EditorIntent.SetCalcSheetTabColor(1, "#1976D2"))
        runCurrent()
        assertEquals("already on its way there", listOf(1), fakeLok.selectPartLog)

        viewModel.onIntent(EditorIntent.SetCalcSheetTabColor(0, "#388E3C"))
        runCurrent()
        assertEquals(listOf(1, 0), fakeLok.selectPartLog)
    }

    @Test
    fun nameBoxHistory_keepsTypedAddressesOnly() = runTest(testDispatcher) {
        val sheetFile = tempFolder.newFile("name_box.ods").apply { writeText("a") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(sheetFile, fakeLok)
        viewModel.open(sheetFile)
        runCurrent()
        val before = viewModel.uiState.value.calcState.namedRanges

        viewModel.onIntent(EditorIntent.SelectCalcHeader(CalcHeaderAxis.COLUMN, 2))
        runCurrent()
        assertEquals("C:C", viewModel.uiState.value.calcState.activeAddressLabel)
        assertEquals(before, viewModel.uiState.value.calcState.namedRanges)

        viewModel.onIntent(EditorIntent.NavigateToCellAddress(" D7 "))
        runCurrent()
        assertEquals(listOf("D7") + before, viewModel.uiState.value.calcState.namedRanges)

        // A name is only kept once the engine went there.
        viewModel.onIntent(EditorIntent.NavigateToCellAddress(" Budget "))
        runCurrent()
        val session = viewModel.uiState.value.session!!
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.CalcFormulaOrAddressChanged(session.sessionId, session.primaryViewId, addressLabel = "B2:B9"),
        )
        runCurrent()
        assertEquals(listOf("Budget", "D7") + before, viewModel.uiState.value.calcState.namedRanges)
        assertEquals("B2:B9", viewModel.uiState.value.calcState.activeAddressLabel)

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.NavigateToCellAddress("Budgte"))
            advanceTimeBy(2_000L)
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_go_to_name), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertFalse("Budgte" in viewModel.uiState.value.calcState.namedRanges)
        assertEquals("B2:B9", viewModel.uiState.value.calcState.activeAddressLabel)
    }

    @Test
    fun refusedCommands_sayWhyInsteadOfDoingNothing() = runTest(testDispatcher) {
        val drawing = tempFolder.newFile("layers.odg").apply { writeText("a") }
        val viewModel = newEditor(drawing, TestLokGateway(family = DocumentFamily.DRAW))
        viewModel.open(drawing)
        runCurrent()
        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.AddDrawLayer("Notes"))
            viewModel.onIntent(EditorIntent.AddDrawLayer("notes"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_layer_exists, null), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun stylesPanel_opensInWriterButNotForSlides() = runTest(testDispatcher) {
        val expected = mapOf(
            DocumentFamily.WRITER to InspectorDeckType.STYLES,
            DocumentFamily.IMPRESS to InspectorDeckType.PROPERTIES,
        )
        expected.forEach { (family, deck) ->
            val file = tempFolder.newFile("styles_$family.bin").apply { writeText("a") }
            val viewModel = newEditor(file, TestLokGateway(family = family))
            viewModel.open(file)
            runCurrent()
            viewModel.onIntent(EditorIntent.SelectInspectorDeck(InspectorDeckType.STYLES))
            assertEquals(deck, viewModel.uiState.value.activeInspectorSheet)
        }
    }

    @Test
    fun calcNeverComparesDocumentsBecauseItsDialogCannotBeTurnedOff() = runTest(testDispatcher) {
        val sheetFile = tempFolder.newFile("a.ods").apply { writeText("a") }
        val otherFile = tempFolder.newFile("b.ods").apply { writeText("b") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(sheetFile, fakeLok)

        viewModel.open(sheetFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.CompareWithDocument(DocumentUri(otherFile.toURI().toString())))
        viewModel.onIntent(EditorIntent.SelectInspectorDeck(InspectorDeckType.TRACK_CHANGES))
        runCurrent()

        assertTrue(fakeLok.unoLog.isEmpty())
        assertEquals(InspectorDeckType.PROPERTIES, viewModel.uiState.value.activeInspectorSheet)
    }

    @Test
    fun impressMultiSelectBatch_speakerNotesFromOdp_andTrackChangesGuard_workCleanly() = runTest(testDispatcher) {
        val odpFile = tempFolder.newFile("notes_deck.odp")
        val contentXml = """
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:presentation>
                  <draw:page draw:name="Slide 1">
                    <presentation:notes>
                      <draw:frame presentation:class="notes">
                        <draw:text-box><text:p>Opening keynote note</text:p></draw:text-box>
                      </draw:frame>
                    </presentation:notes>
                  </draw:page>
                  <draw:page draw:name="Slide 2"/>
                  <draw:page draw:name="Slide 3"/>
                </office:presentation>
              </office:body>
            </office:document-content>
        """.trimIndent()
        java.util.zip.ZipOutputStream(odpFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.presentation".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write(contentXml.toByteArray())
            zip.closeEntry()
        }

        val threeSlides = listOf(
            DocumentPart(0, "Slide 1", "s0"),
            DocumentPart(1, "Slide 2", "s1"),
            DocumentPart(2, "Slide 3", "s2"),
        )
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS, initialParts = threeSlides)
        val viewModel = newEditor(odpFile, fakeLok)

        viewModel.open(odpFile)
        runCurrent()

        // Selecting unsupported TRACK_CHANGES deck on Impress clamps to PROPERTIES.
        viewModel.onIntent(EditorIntent.SelectInspectorDeck(InspectorDeckType.TRACK_CHANGES))
        assertEquals(InspectorDeckType.PROPERTIES, viewModel.uiState.value.activeInspectorSheet)

        // Multi-select slides 0, 1, 2 -> batch delete selects highest-first (2, 1) and preserves at least 1 slide.
        viewModel.onIntent(EditorIntent.ToggleSlideSelection(0))
        viewModel.onIntent(EditorIntent.ToggleSlideSelection(1))
        viewModel.onIntent(EditorIntent.ToggleSlideSelection(2))
        viewModel.onIntent(EditorIntent.DeleteSelectedSlides)
        runCurrent()
        val deleteUno = fakeLok.unoLog.filter { it.startsWith(".uno:DeletePage:") }
        assertEquals(2, deleteUno.size)
        assertEquals(listOf(2, 1), fakeLok.selectPartLog)
        assertEquals(listOf(".uno:DeletePage:{}", ".uno:DeletePage:{}"), deleteUno)
        assertTrue(viewModel.uiState.value.impressDrawState.selectedSlideHashes.isEmpty())

        // Opening slideshow reads authentic speaker notes from the ODP working copy.
        viewModel.onIntent(EditorIntent.StartSlideshow)
        runCurrent()
        assertEquals("Opening keynote note", viewModel.uiState.value.impressDrawState.slideshow.notesOf("s0"))

        // EditSlideNotesInDocument exits slideshow and shows the notes page of that slide.
        fakeLok.unoLog.clear()
        viewModel.onIntent(EditorIntent.EditSlideNotesInDocument(0))
        runCurrent()
        assertFalse(viewModel.uiState.value.impressDrawState.slideshow.isActive)
        assertEquals(listOf(SlideViewMode.NOTES), fakeLok.viewModeLog)
    }

    @Test
    fun selectedSlides_getTheCommandOneByOneAndAFailureStopsTheRest() = runTest(testDispatcher) {
        val deck = tempFolder.newFile("batch.odp").apply { writeText("slides") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.IMPRESS,
            initialParts = listOf(
                DocumentPart(0, "A", "s0"),
                DocumentPart(1, "B", "s1", isVisible = false),
                DocumentPart(2, "C", "s2"),
            ),
        )
        val viewModel = newEditor(deck, fakeLok)
        viewModel.open(deck)
        runCurrent()
        fun TestScope.sentFor(intent: EditorIntent, vararg slides: Int): List<String> {
            fakeLok.engineLog.clear()
            slides.forEach { viewModel.onIntent(EditorIntent.ToggleSlideSelection(it)) }
            viewModel.onIntent(intent)
            runCurrent()
            assertTrue(viewModel.uiState.value.impressDrawState.selectedSlideHashes.isEmpty())
            assertTrue(viewModel.uiState.value.session!!.isModified)
            return fakeLok.engineLog.toList()
        }

        viewModel.sideEffects.test {
            fakeLok.throwOnNextUno = true
            assertEquals(listOf("PART:2"), sentFor(EditorIntent.DuplicateSelectedSlides, 0, 2))
            assertEquals(R.string.editor_error_engine, (awaitItem() as EditorSideEffect.ShowError).messageRes)

            // The current slide is selected again too: the command before may have moved the engine elsewhere.
            assertEquals(
                listOf("PART:2", ".uno:DuplicatePage", "PART:0", ".uno:DuplicatePage"),
                sentFor(EditorIntent.DuplicateSelectedSlides, 0, 2),
            )
            assertEquals(
                listOf("PART:0", ".uno:HideSlide", "PART:2", ".uno:HideSlide"),
                sentFor(EditorIntent.ToggleHideSelectedSlides, 0, 1, 2),
            )
            assertEquals(
                listOf("PART:2", ".uno:DeletePage", "PART:1", ".uno:DeletePage"),
                sentFor(EditorIntent.DeleteSelectedSlides, 0, 1, 2),
            )
            expectNoEvents()
        }
    }

    @Test
    fun slideshowInkAndNotes_followTheirSlideWhenItIsMoved() = runTest(testDispatcher) {
        val odpFile = tempFolder.newFile("moved_deck.odp")
        writeOdpWithNotes(odpFile, listOf("Opening", null, "Closing"))
        val slides = listOf(DocumentPart(0, "A", "s0"), DocumentPart(1, "B", "s1"), DocumentPart(2, "C", "s2"))
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS, initialParts = slides)
        val viewModel = newEditor(odpFile, fakeLok)
        viewModel.open(odpFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.StartSlideshow)
        runCurrent()
        val stroke = PresentationInkStroke(
            points = listOf(PresentationStrokePoint(0.1f, 0.1f), PresentationStrokePoint(0.4f, 0.4f)),
            colorHex = "#1976D2",
        )
        viewModel.onIntent(EditorIntent.AppendSlideshowInkStroke("s0", stroke))
        viewModel.onIntent(EditorIntent.UpdateSpeakerNotes("s1", "Typed in the console"))
        viewModel.onIntent(EditorIntent.UpdateSpeakerNotes("s2", ""))
        viewModel.onIntent(EditorIntent.StopSlideshow)

        // The first slide goes last; the file only learns of it with the next checkpoint.
        viewModel.onIntent(EditorIntent.MoveSlide(0, 2))
        val moved = listOf(DocumentPart(0, "B", "s1"), DocumentPart(1, "C", "s2"), DocumentPart(2, "A", "s0"))
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.DocumentSizeOrPartsChanged(
                sessionId = viewModel.uiState.value.session!!.sessionId,
                viewId = ViewId(0),
                sizeTwips = TwipRect.A4_PAGE,
                currentPart = 0,
                parts = moved,
            ),
        )
        fakeLok.onSaveWorkingCopy = { writeOdpWithNotes(File(it), listOf(null, "Closing, revised", "Opening")) }
        viewModel.onIntent(EditorIntent.StartSlideshow)
        runCurrent()

        val slideshow = viewModel.uiState.value.impressDrawState.slideshow
        assertEquals("Opening", slideshow.notesOf("s0"))
        assertEquals("Typed in the console", slideshow.notesOf("s1"))
        // Emptied in the last show and edited in the document since: the document's note is back.
        assertEquals("Closing, revised", slideshow.notesOf("s2"))
        assertEquals(setOf("s0"), slideshow.strokesBySlide.keys)
    }

    private fun writeOdpWithNotes(file: File, notes: List<String?>) {
        val pages = notes.joinToString("") { note ->
            val notesXml = note?.let {
                """<presentation:notes><draw:frame presentation:class="notes"><draw:text-box>""" +
                    """<text:p>$it</text:p></draw:text-box></draw:frame></presentation:notes>"""
            }
            "<draw:page>${notesXml.orEmpty()}</draw:page>"
        }
        java.util.zip.ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
            zip.write(
                """
                <office:document-content
                    xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                    xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                    xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
                    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                  <office:body><office:presentation>$pages</office:presentation></office:body>
                </office:document-content>
                """.trimIndent().toByteArray(),
            )
            zip.closeEntry()
        }
    }

    @Test
    fun jsDialogBackPriority_dismissesPopupBeforeModalAndForwardsWidgetType() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("dialog.odt").apply { writeText("doc") }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()
        val sessionId = viewModel.uiState.value.session!!.sessionId
        val dummyRoot = JsWidgetNode.Container("r", true, true, JsWidgetNode.Orientation.VERTICAL, emptyList())

        fakeLok.eventsFlow.emit(
            LokCallbackEvent.JsDialogUpdated(
                sessionId,
                ViewId(0),
                JsDialogPayload("10", JsDialogKind.MODAL_DIALOG, "Format", JsDialogActionType.FULL_UPDATE, dummyRoot),
            ),
        )
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.JsDialogUpdated(
                sessionId,
                ViewId(0),
                JsDialogPayload("20", JsDialogKind.POPUP, "Filter", JsDialogActionType.FULL_UPDATE, dummyRoot),
            ),
        )
        runCurrent()
        assertEquals("10", viewModel.uiState.value.activeModalJsDialog?.dialogId)
        assertEquals("20", viewModel.uiState.value.activePopupJsDialog?.dialogId)

        // Dispatching a widget action forwards the widgetType to the engine gateway.
        viewModel.onIntent(EditorIntent.DispatchJsDialogEvent("20", "spin_pt", "change", "14", widgetType = "spinfield"))
        runCurrent()
        assertTrue(fakeLok.jsDialogLog.any { it == "20:spin_pt:spinfield:change" })

        // First Back dismisses popup (20) while keeping modal (10) intact.
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertNull(viewModel.uiState.value.activePopupJsDialog)
        assertEquals("10", viewModel.uiState.value.activeModalJsDialog?.dialogId)
        assertTrue(fakeLok.jsDialogLog.any { it == "20:cancel:dialog:close" })

        // Second Back dismisses modal (10) without closing the document.
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertNull(viewModel.uiState.value.activeModalJsDialog)
        assertTrue(fakeLok.jsDialogLog.any { it == "10:cancel:dialog:close" })
        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
    }

    @Test
    fun syncConflictDialog_supportsReopenKeepMineAndReloadOrigin() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("sync_pick.odt").apply { writeText("v1") }
        var originModifiedMillis = 1_000L
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val coordinator = createCoordinator(docFile, fakeLok) { originModifiedMillis }
        val viewModel = newEditor(coordinator, fakeLok)

        viewModel.open(docFile)
        runCurrent()

        // Simulate external modification before local save -> CONFLICT
        originModifiedMillis = 2_000L
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
        assertNotNull(viewModel.uiState.value.activeConflict)
        assertNotNull(viewModel.uiState.value.latestConflict)

        // Dismiss keeps latestConflict so tapping SyncStatusPill reopens the dialog
        viewModel.onIntent(EditorIntent.DismissConflictDialog)
        assertNull(viewModel.uiState.value.activeConflict)
        assertNotNull(viewModel.uiState.value.latestConflict)
        viewModel.onIntent(EditorIntent.ReopenConflictDialog)
        assertNotNull(viewModel.uiState.value.activeConflict)

        // Keep Mine overwrites origin cleanly and clears conflict
        viewModel.onIntent(EditorIntent.ResolveConflictKeepMine)
        runCurrent()
        assertNull(viewModel.uiState.value.activeConflict)
        assertNull(viewModel.uiState.value.latestConflict)
        assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)

        // Trigger another conflict and choose Reload Origin
        originModifiedMillis = 3_000L
        docFile.writeText("changed elsewhere")
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        assertEquals(SyncBadgeState.CONFLICT, viewModel.uiState.value.syncStatus)
        val opensBefore = fakeLok.openSessionCount
        val closesBefore = fakeLok.closeSessionCount

        viewModel.onIntent(EditorIntent.ResolveConflictReloadOrigin)
        runCurrent()
        assertEquals(closesBefore + 1, fakeLok.closeSessionCount)
        assertEquals(opensBefore + 1, fakeLok.openSessionCount)
        assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)
        assertNull(viewModel.uiState.value.activeConflict)
    }

    @Test
    fun passwordPrompt_openReadOnlyWithoutModifyPassword_reopensInReadOnlyMode() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("modify_locked.odt").apply { writeText("locked") }
        val fakeLok = TestLokGateway(requireModifyPassword = true)
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()
        val prompt = viewModel.uiState.value.loadingPhase as EditorUiState.LoadingPhase.PasswordPrompt
        assertTrue(prompt.isToModify)

        viewModel.onIntent(EditorIntent.OpenReadOnlyWithoutModifyPassword)
        runCurrent()
        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        assertTrue(viewModel.uiState.value.session!!.isReadOnly)
    }

    @Test
    fun readOnlyOrigin_saveEditableCopyAndOpen_switchesToWritableCopy() = runTest(testDispatcher) {
        val readOnlyFile = tempFolder.newFile("readonly.odt").apply { writeText("ro") }
        val writableCopy = tempFolder.newFile("editable_copy.odt")
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val coordinator = createCoordinator(readOnlyFile, fakeLok, writableOverride = { uri ->
            uri.raw != readOnlyFile.toURI().toString()
        })
        val viewModel = newEditor(coordinator, fakeLok)

        viewModel.open(readOnlyFile)
        runCurrent()
        assertTrue(viewModel.uiState.value.session!!.isReadOnly)

        val copyUri = DocumentUri(writableCopy.toURI().toString())
        viewModel.onIntent(EditorIntent.SaveEditableCopyAndOpen(ExportFormat.ODT, copyUri))
        runCurrent()
        assertEquals(EditorUiState.LoadingPhase.Ready, viewModel.uiState.value.loadingPhase)
        assertEquals(copyUri, viewModel.uiState.value.session!!.originUri)
        assertFalse(viewModel.uiState.value.session!!.isReadOnly)
    }

    @Test
    fun saveAsDocument_switchesToNewEditableFormatAndKeepsSessionForPdfExport() = runTest(testDispatcher) {
        val sourceFile = tempFolder.newFile("draft.odt").apply { writeText("v1") }
        val savedDocx = tempFolder.newFile("draft_converted.docx")
        val exportedPdf = tempFolder.newFile("draft_export.pdf")
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(sourceFile, fakeLok)

        viewModel.open(sourceFile)
        runCurrent()
        assertEquals(DocumentUri(sourceFile.toURI().toString()), viewModel.uiState.value.session!!.originUri)

        viewModel.sideEffects.test {
            // Non-editable format (PDF) exports without closing or switching the active session.
            val pdfUri = DocumentUri(exportedPdf.toURI().toString())
            viewModel.onIntent(EditorIntent.ChoosePdfOptions(PdfExportOptions()))
            viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.PDF, pdfUri))
            runCurrent()
            assertEquals(EditorSideEffect.ShowExportedToast(ExportFormat.PDF), awaitItem())
            assertEquals("pdf", fakeLok.lastExportFormat)
            assertEquals(DocumentUri(sourceFile.toURI().toString()), viewModel.uiState.value.session!!.originUri)

            // Editable format (DOCX) saves via docx filter, closes old session, and reopens the new .docx.
            val docxUri = DocumentUri(savedDocx.toURI().toString())
            viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.DOCX, docxUri))
            runCurrent()
            assertEquals(EditorSideEffect.ShowSavedAsToast(ExportFormat.DOCX), awaitItem())
            assertEquals("docx", fakeLok.lastExportFormat)
            assertEquals(docxUri, viewModel.uiState.value.session!!.originUri)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun pickerResultsDeliveredBeforeTheDocumentIsOpen_runOnceItIs() = runTest(testDispatcher) {
        // The process died while the system picker was up: the result arrives before the document.
        val sourceFile = tempFolder.newFile("restored.odt").apply { writeText("v1") }
        val savedDocx = tempFolder.newFile("restored.docx")
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(sourceFile, fakeLok)
        val docxUri = DocumentUri(savedDocx.toURI().toString())

        viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.DOCX, docxUri))
        runCurrent()
        assertEquals(0, fakeLok.saveWorkingCopyCount)

        viewModel.open(sourceFile)
        runCurrent()
        assertEquals("docx", fakeLok.lastExportFormat)
        assertEquals(docxUri, viewModel.uiState.value.session!!.originUri)
        assertEquals("Only once", 1, fakeLok.saveWorkingCopyCount)
    }

    @Test
    fun pickedImageWaitsForThePasswordPrompt() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("locked_picker.odt").apply { writeText("v1") }
        val imageFile = tempFolder.newFile("picked.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER, requireModifyPassword = true)
        val viewModel = newEditor(docFile, fakeLok)
        viewModel.open(docFile)
        viewModel.onIntent(EditorIntent.InsertImageFromUri(DocumentUri(imageFile.toURI().toString())))
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:InsertGraphic") })

        viewModel.onIntent(EditorIntent.SubmitPassword("open-sesame"))
        runCurrent()
        assertEquals(1, fakeLok.unoLog.count { it.startsWith(".uno:InsertGraphic") })
    }

    @Test
    fun saveAs_blocksInputAndExportsAgainWhenAnEditLandsDuringTheExport() = runTest(testDispatcher) {
        val sourceFile = tempFolder.newFile("racing.odt").apply { writeText("v1") }
        val savedDocx = tempFolder.newFile("racing.docx")
        val gate = CompletableDeferred<Unit>()
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(sourceFile, fakeLok)
        viewModel.open(sourceFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        fakeLok.saveGate = gate

        val docxUri = DocumentUri(savedDocx.toURI().toString())
        viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.DOCX, docxUri))
        runCurrent()
        // The old session is about to be closed as clean: nothing typed now could be kept.
        assertTrue(viewModel.uiState.value.isClosing)
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:Bold") })

        // An edit sent before the export reports back only now.
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.UnoStateChanged(session.sessionId, session.primaryViewId, UnoCommand.MODIFIED_STATUS, "true"),
        )
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(2, fakeLok.saveWorkingCopyCount)
        assertEquals(1, fakeLok.closeSessionCount)
        assertEquals(docxUri, viewModel.uiState.value.session!!.originUri)
        assertFalse(viewModel.uiState.value.isClosing)
    }

    @Test
    fun saveAs_failedExportKeepsTheDocumentOpenAndItsEditsCheckpointed() = runTest(testDispatcher) {
        val sourceFile = tempFolder.newFile("kept_open.odt").apply { writeText("v1") }
        // Writing to a non-empty directory fails.
        val brokenTarget = tempFolder.newFolder("not_a_file").apply { File(this, "x").writeText("x") }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(sourceFile, fakeLok)
        viewModel.open(sourceFile)
        runCurrent()
        viewModel.onIntent(EditorIntent.MarkDocumentModified)

        viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.DOCX, DocumentUri(brokenTarget.toURI().toString())))
        runCurrent()
        val state = viewModel.uiState.value
        assertFalse(state.isClosing)
        assertEquals(DocumentUri(sourceFile.toURI().toString()), state.session!!.originUri)
        assertTrue(state.session!!.isModified)
        assertEquals(0, fakeLok.closeSessionCount)

        // The auto-checkpoint cancelled by the export is scheduled again.
        val savesBefore = fakeLok.saveWorkingCopyCount
        advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
        runCurrent()
        assertEquals(savesBefore + 1, fakeLok.saveWorkingCopyCount)
    }

    @Test
    fun insertImageFromUri_andDesktopMenuDialogUnoCommands_behaveCorrectly() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("report.docx").apply { writeText("body") }
        val imageFile = tempFolder.newFile("chart image.png").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()
        assertFalse(viewModel.uiState.value.session!!.isModified)

        // Desktop dialogs the bundled engine cannot build never reach LOK: the user is told instead,
        // and neither they nor a view toggle mark the document modified.
        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.FONT_DIALOG))
            viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.SPELL_DIALOG))
            viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.INSERT_SYMBOL))
            viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.CONTROL_CODES))
            runCurrent()
            repeat(3) {
                assertEquals(EditorSideEffect.ShowError(R.string.editor_error_dialog_unavailable), awaitItem())
            }
            expectNoEvents()
        }
        assertFalse(fakeLok.unoLog.any { it.contains(".uno:FontDialog") || it.contains(".uno:SpellDialog") })
        assertFalse(fakeLok.unoLog.any { it.startsWith(".uno:InsertSymbol:") })
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:ControlCodes:") })
        assertFalse(viewModel.uiState.value.session!!.isModified)

        // The same command with the arguments the native dialog supplies is forwarded and edits the document.
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.INSERT_SYMBOL, NativeInsertCommands.symbolArgs("€")!!))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:InsertSymbol:") && it.contains("Symbols") })
        assertTrue(viewModel.uiState.value.session!!.isModified)

        // Picking an image from device storage stages it and dispatches .uno:InsertGraphic.
        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.InsertImageFromUri(DocumentUri(imageFile.toURI().toString())))
            runCurrent()
            val toast = awaitItem()
            assertTrue(toast is EditorSideEffect.ShowDroppedImageToast)
            assertTrue(fakeLok.unoLog.any { it.contains(".uno:InsertGraphic") })
            assertTrue(viewModel.uiState.value.session!!.isModified)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun calcFormulaCommit_writesIntoTheCellTheEditStartedOnEvenAfterTheCursorMoved() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("pinned.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        suspend fun moveCursorTo(label: String) {
            fakeLok.eventsFlow.emit(
                LokCallbackEvent.SelectionChanged(
                    session.sessionId,
                    ViewId(0),
                    SelectionOverlayState(
                        cellCursor = CellCursorState(
                            bounds = TwipRect(Twip(0), Twip(0), Twip(1280), Twip(256)),
                            column = 0,
                            row = 0,
                            addressLabel = label,
                            formulaText = "",
                        ),
                    ),
                ),
            )
            runCurrent()
        }

        moveCursorTo("B3")
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("=1+1"))
        // A tap on the grid moves the cursor while the formula bar still holds the edit.
        moveCursorTo("D5")
        assertEquals("=1+1", viewModel.uiState.value.calcState.formulaInputText)
        viewModel.onIntent(EditorIntent.CommitFormulaBarText("=1+1"))
        runCurrent()

        val goTo = fakeLok.unoLog.indexOfLast { it.startsWith(".uno:GoToCell:") && "B3" in it }
        val enter = fakeLok.unoLog.indexOfLast { it.startsWith(".uno:EnterString:") && "=1+1" in it }
        assertTrue("must return to B3 before writing", goTo in 0 until enter)
        assertNull(viewModel.uiState.value.calcState.formulaEditTarget)
    }

    @Test
    fun viewMode_keepsEarlierEditsAndStillSavesThemOnLeaving() = runTest(testDispatcher) {
        val file = tempFolder.newFile("look.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(file, fakeLok)
        viewModel.open(file)
        runCurrent()
        viewModel.onIntent(EditorIntent.MarkDocumentModified)

        viewModel.onIntent(EditorIntent.SetViewMode(enabled = true))
        runCurrent()
        assertTrue(viewModel.uiState.value.isViewMode)
        assertTrue(viewModel.uiState.value.session!!.isReadOnly)
        assertEquals("edits reached the working copy first", 1, fakeLok.saveWorkingCopyCount)
        viewModel.onIntent(EditorIntent.ExecuteUno(UnoCommand.BOLD))
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:Bold") })

        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertEquals(listOf(true, false), fakeLok.readOnlyCalls)
        assertEquals(EditorUiState.LoadingPhase.Closed, viewModel.uiState.value.loadingPhase)
        assertEquals("the origin got them", 2, fakeLok.saveWorkingCopyCount)
    }

    @Test
    fun viewModeSetting_locksOpenedDocumentsButNotNewOnes() = runTest(testDispatcher) {
        val file = tempFolder.newFile("setting.odt").apply { writeText("content") }
        val settings = object : AppSettingsSource {
            override val settings = flowOf(AppSettings(openInReadOnlyMode = true))
        }
        fun editor(lok: LokEngineGateway) = EditorViewModel(
            createCoordinator(file, lok), lok, DocumentSecurityInspector(testDispatcher), appSettings = settings,
        )
        val opened = editor(TestLokGateway())
        opened.open(file)
        runCurrent()
        assertTrue(opened.uiState.value.isViewMode)
        opened.onIntent(EditorIntent.SetViewMode(enabled = false))
        runCurrent()
        assertFalse(opened.uiState.value.isViewMode)
        assertFalse(opened.uiState.value.session!!.isReadOnly)

        val created = editor(TestLokGateway())
        created.onIntent(EditorIntent.OpenDocument(DocumentUri(file.toURI().toString()), startsEditing = true))
        runCurrent()
        assertFalse(created.uiState.value.session!!.isReadOnly)
    }

    @Test
    fun stalledEngine_asksUntilItComesBackOrTheUserWaits() = runTest(testDispatcher) {
        val file = tempFolder.newFile("stall.odt").apply { writeText("content") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(file, fakeLok)
        runCurrent()
        fakeLok.watchdogStalls.emit(EngineWatchdogStall("save", 45_000L))
        runCurrent()
        assertTrue(viewModel.uiState.value.isEngineStalled)
        viewModel.onIntent(EditorIntent.KeepWaitingForEngine)
        assertFalse(viewModel.uiState.value.isEngineStalled)
        fakeLok.watchdogStalls.emit(EngineWatchdogStall("save", 45_000L))
        runCurrent()
        fakeLok.watchdogStalls.emit(EngineWatchdogStall("save", 50_000L, recovered = true))
        runCurrent()
        assertFalse(viewModel.uiState.value.isEngineStalled)
    }

    @Test
    fun hiddenSheets_canBeShownAgain_andTheLastOneStays() = runTest(testDispatcher) {
        val file = tempFolder.newFile("hidden.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.CALC,
            initialParts = listOf(DocumentPart(0, "Shown", "a"), DocumentPart(1, "Hidden", "b", isVisible = false)),
        )
        val viewModel = newEditor(file, fakeLok)
        viewModel.open(file)
        runCurrent()
        viewModel.onIntent(EditorIntent.HideCalcSheet(0))
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:Hide") })
        viewModel.onIntent(EditorIntent.ShowCalcSheet(1))
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:Show:") && "Hidden" in it })
    }

    @Test
    fun tapOnACell_putsItsAddressIntoTheFormulaBeingTyped() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("pick.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()

        // Nothing waits for an address: not a formula, or one that is complete.
        viewModel.onIntent(EditorIntent.PickFormulaReference(CalcCell(1, 1)))
        assertEquals("", viewModel.uiState.value.calcState.formulaInputText)
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("=SUM()", cursor = 5))
        assertTrue(viewModel.uiState.value.calcState.canPickReference)

        val sent = fakeLok.unoLog.size
        viewModel.onIntent(EditorIntent.PickFormulaReference(CalcCell(column = 1, row = 1)))
        assertEquals("=SUM(B2)", viewModel.uiState.value.calcState.formulaInputText)
        // The next tap corrects the choice.
        viewModel.onIntent(EditorIntent.PickFormulaReference(CalcCell(column = 27, row = 9)))
        assertEquals("=SUM(AB10)", viewModel.uiState.value.calcState.formulaInputText)
        assertEquals(9, viewModel.uiState.value.calcState.formulaCursor)
        runCurrent()
        assertEquals("the engine sees nothing of it", sent, fakeLok.unoLog.size)

        // With the caret moved, the address stays.
        viewModel.onIntent(EditorIntent.MoveFormulaCursor(10))
        assertFalse(viewModel.uiState.value.calcState.canPickReference)
    }

    @Test
    fun calcFormulaBar_keepsLeadingZerosByFormattingTheCellAsTextFirst() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("phones.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.CommitFormulaBarText("01012345678"))
        runCurrent()
        val sent = fakeLok.unoLog.map { it.removePrefix(".uno:").substringBefore(':') }
        assertEquals(listOf("NumberFormatValue", "EnterString"), sent.takeLast(2))
        assertTrue("StringName" in fakeLok.unoLog.last() && "01012345678" in fakeLok.unoLog.last())

        fakeLok.unoLog.clear()
        for (text in listOf("1200", "0", "0.5", "09:30", "=A1", "+5", "")) {
            viewModel.onIntent(EditorIntent.CommitFormulaBarText(text))
        }
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:NumberFormatValue") })
    }

    @Test
    fun calcCanvasTyping_formatsTheCellAsTextOnceItIsAPhoneNumber() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("typing.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        fun formatCount() = fakeLok.unoLog.count { it.startsWith(".uno:NumberFormatValue") }
        suspend fun report(formula: String? = null, address: String? = null) {
            fakeLok.eventsFlow.emit(
                LokCallbackEvent.CalcFormulaOrAddressChanged(
                    session.sessionId,
                    ViewId(0),
                    addressLabel = address,
                    formulaText = formula,
                ),
            )
            runCurrent()
        }
        suspend fun type(vararg texts: String) = texts.forEach {
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            report(formula = it)
        }

        report(formula = "", address = "B2")
        type("0", "01")
        assertEquals("01 may still become a date or a time", 0, formatCount())
        type("010", "0101", "01012345678")
        assertEquals(1, formatCount())

        // Moving on: the engine reports the next cell's text before its address.
        report(formula = "")
        report(address = "B3")
        type("0", "09", "09:", "09:30")
        assertEquals(1, formatCount())

        // Only looking at a cell that holds such a text changes nothing.
        report(formula = "01099998888")
        report(address = "B4")
        assertEquals(1, formatCount())

        // The format would hit the whole selection.
        report(formula = "")
        report(address = "C1:C9")
        type("0", "01", "010")
        assertEquals(1, formatCount())
    }

    @Test
    fun comments_sendTheOpenApplicationsOwnCommands() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("notes.ods").apply { writeText("sheet") }
        val calcLok = TestLokGateway(family = DocumentFamily.CALC)
        val calcVm = newEditor(calcFile, calcLok)
        calcVm.open(calcFile)
        runCurrent()
        calcVm.onIntent(EditorIntent.ReplyToComment("n1", "ignored"))
        calcVm.onIntent(EditorIntent.ResolveComment("n1"))
        calcVm.onIntent(EditorIntent.DeleteComment("n1"))
        runCurrent()
        assertEquals(listOf(".uno:DeleteNote"), calcLok.unoLog.filter { "Note" in it || "Comment" in it }.map { it.substringBefore(":{") })

        val odpFile = tempFolder.newFile("notes.odp").apply { writeText("deck") }
        val impressLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        val impressVm = newEditor(odpFile, impressLok)
        impressVm.open(odpFile)
        runCurrent()
        impressVm.onIntent(EditorIntent.ReplyToComment("a1", "Thanks"))
        impressVm.onIntent(EditorIntent.ResolveComment("a1"))
        impressVm.onIntent(EditorIntent.DeleteComment("a1"))
        runCurrent()
        assertEquals(
            listOf(".uno:ReplyToAnnotation", ".uno:DeleteAnnotation"),
            impressLok.unoLog.filter { "Annotation" in it || "Comment" in it }.map { it.substringBefore(":{") },
        )
    }

    @Test
    fun slideThumbnails_refreshOncePerBurstOfRepaintsOnThatSlide() = runTest(testDispatcher) {
        val odpFile = tempFolder.newFile("thumbs.odp").apply { writeText("deck") }
        val fakeLok = TestLokGateway(family = DocumentFamily.IMPRESS)
        val viewModel = newEditor(odpFile, fakeLok)
        viewModel.open(odpFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        repeat(5) {
            fakeLok.eventsFlow.emit(LokCallbackEvent.InvalidateTiles(session.sessionId, ViewId(0), partIndex = 1, dirtyRect = null, sequence = 1L))
        }
        runCurrent()
        assertTrue(viewModel.uiState.value.impressDrawState.thumbnailRevisions.isEmpty())
        advanceTimeBy(EditorSessionController.THUMBNAIL_REFRESH_DELAY_MS + 1)
        runCurrent()
        assertEquals(mapOf("h1" to 1), viewModel.uiState.value.impressDrawState.thumbnailRevisions)
    }

    @Test
    fun openingAnotherDocumentWhileOneIsOpen_closesTheFirstEngineSession() = runTest(testDispatcher) {
        val first = tempFolder.newFile("first.odt").apply { writeText("one") }
        val second = tempFolder.newFile("second.odt").apply { writeText("two") }
        val fakeLok = TestLokGateway()
        val viewModel = newEditor(first, fakeLok)
        viewModel.open(first)
        runCurrent()
        assertEquals(0, fakeLok.closeSessionCount)

        viewModel.open(second)
        advanceUntilIdle()
        assertEquals(2, fakeLok.openSessionCount)
        assertEquals(1, fakeLok.closeSessionCount)
    }

    @Test
    fun openingAnotherDocument_carriesNothingOfThePreviousOneOver() {
        val previous = EditorUiState(
            loadingPhase = EditorUiState.LoadingPhase.Ready,
            comments = listOf(DocumentComment(id = "c1", author = "A", dateTime = "", text = "old")),
            selectedCommentId = "c1",
            searchBarState = SearchBarState(query = "old"),
            activeInspectorSheet = InspectorDeckType.COMMENTS,
            calcState = CalcSpreadsheetState(activeAddressLabel = "Z9", isFormulaEditing = true),
            impressDrawState = ImpressDrawState(selectedSlideHashes = setOf("s1")),
            customFontFamilies = listOf("Pretendard"),
            zoomPercent = 150,
            isExporting = true,
        )
        val opening = EditorSessionController.stateForOpening(previous)
        assertEquals(EditorUiState.LoadingPhase.Initializing, opening.loadingPhase)
        assertNull(opening.session)
        assertTrue(opening.comments.isEmpty())
        assertNull(opening.selectedCommentId)
        assertNull(opening.searchBarState)
        assertNull(opening.activeInspectorSheet)
        assertEquals(CalcSpreadsheetState(), opening.calcState)
        assertEquals(ImpressDrawState(), opening.impressDrawState)
        assertFalse(opening.isExporting)
        // App- and window-level settings stay.
        assertEquals(listOf("Pretendard"), opening.customFontFamilies)
        assertEquals(150, opening.zoomPercent)
    }

    @Test
    fun toggleObjectRotateMode_syncsEngineCallbacksDoesNotMarkModifiedAndResetsOnDeselect() = runTest(testDispatcher) {
        val docFile = tempFolder.newFile("rotate_writer.odt").apply { writeText("odt") }
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER)
        val viewModel = newEditor(docFile, fakeLok)

        viewModel.open(docFile)
        runCurrent()
        val session = viewModel.uiState.value.session!!
        val graphicBounds = TwipRect(Twip(1000), Twip(2000), Twip(3000), Twip(1500))
        val pivot = com.libreproject.core.model.TwipPoint(Twip(2500), Twip(2750))

        // Select a graphic (normal move mode).
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.SelectionChanged(
                session.sessionId,
                session.primaryViewId,
                SelectionOverlayState(
                    graphicSelection = com.libreproject.core.model.GraphicSelectionState(bounds = graphicBounds),
                ),
            ),
        )
        runCurrent()
        assertFalse(viewModel.uiState.value.isGraphicRotateMode)

        // Toggle rotate mode: sends .uno:ToggleObjectRotateMode and stays unmodified.
        viewModel.onIntent(EditorIntent.ToggleObjectRotateMode)
        runCurrent()
        assertTrue(viewModel.uiState.value.isGraphicRotateMode)
        assertTrue(viewModel.uiState.value.selectionOverlay.graphicSelection!!.isRotateMode)
        assertTrue(fakeLok.unoLog.any { it == ".uno:ToggleObjectRotateMode:{}" })
        assertEquals(SyncBadgeState.SAVED, viewModel.uiState.value.syncStatus)

        // Engine confirms Ref1 pivot via LOK_CALLBACK_GRAPHIC_SELECTION and STATE_CHANGED.
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.SelectionChanged(
                session.sessionId,
                session.primaryViewId,
                SelectionOverlayState(
                    graphicSelection = com.libreproject.core.model.GraphicSelectionState(
                        bounds = graphicBounds,
                        rotationPivot = pivot,
                        isRotateMode = true,
                    ),
                ),
            ),
        )
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.UnoStateChanged(session.sessionId, session.primaryViewId, UnoCommand.TOGGLE_OBJECT_ROTATE_MODE, "true"),
        )
        runCurrent()
        assertEquals(pivot, viewModel.uiState.value.selectionOverlay.graphicSelection!!.rotationPivot)
        assertTrue(viewModel.uiState.value.isGraphicRotateMode)

        // Engine drops Ref1 when exiting rotate mode -> rotates off even before STATE_CHANGED arrives.
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.SelectionChanged(
                session.sessionId,
                session.primaryViewId,
                SelectionOverlayState(
                    graphicSelection = com.libreproject.core.model.GraphicSelectionState(
                        bounds = graphicBounds,
                        rotationPivot = null,
                        isRotateMode = false,
                    ),
                ),
            ),
        )
        runCurrent()
        assertFalse(viewModel.uiState.value.isGraphicRotateMode)
        assertFalse(viewModel.uiState.value.selectionOverlay.graphicSelection!!.isRotateMode)

        // Re-enable via STATE_CHANGED (e.g. Writer image bLimitedRotation without Ref1) then Back clears both.
        fakeLok.eventsFlow.emit(
            LokCallbackEvent.UnoStateChanged(session.sessionId, session.primaryViewId, UnoCommand.TOGGLE_OBJECT_ROTATE_MODE, "true"),
        )
        runCurrent()
        assertTrue(viewModel.uiState.value.isGraphicRotateMode)
        assertTrue(viewModel.uiState.value.selectionOverlay.graphicSelection!!.isRotateMode)

        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertNull(viewModel.uiState.value.selectionOverlay.graphicSelection)
        assertFalse(viewModel.uiState.value.isGraphicRotateMode)
    }

    @Test
    fun saveAsLossyTextOrCsv_exportsCopyWithoutClosingModifiedDocument() = runTest(testDispatcher) {
        val odtFile = tempFolder.newFile("report.odt").apply { writeText("formatted") }
        val txtTarget = tempFolder.newFile("report.txt")
        val fakeLok = TestLokGateway(family = DocumentFamily.WRITER, runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT)
        val viewModel = newEditor(odtFile, fakeLok)
        viewModel.open(odtFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        assertTrue(viewModel.uiState.value.session!!.isModified)

        viewModel.onIntent(EditorIntent.SaveAsDocument(ExportFormat.TXT, DocumentUri(txtTarget.toURI().toString())))
        runCurrent()

        // The current session stayed open with its unsaved edits intact, while TXT was exported as a copy.
        assertEquals(0, fakeLok.closeSessionCount)
        assertEquals(DocumentUri(odtFile.toURI().toString()), viewModel.uiState.value.session?.originUri)
        assertTrue(viewModel.uiState.value.session!!.isModified)
        assertEquals("EXPORTED-txt", txtTarget.readText())
    }

    @Test
    fun delimitedCsvSession_blocksSheetAdditionAndDuplication() = runTest(testDispatcher) {
        val csvFile = tempFolder.newFile("contacts.csv").apply { writeText("a,b\n1,2\n") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.CALC,
            runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT,
            isDelimitedText = true,
            initialParts = listOf(DocumentPart(0, "Sheet1", "h0")),
        )
        val viewModel = newEditor(csvFile, fakeLok)
        viewModel.open(csvFile)
        runCurrent()

        viewModel.sideEffects.test {
            viewModel.onIntent(EditorIntent.AddCalcSheet("Sheet2"))
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_csv_single_sheet), awaitItem())

            viewModel.onIntent(EditorIntent.DuplicateCalcSheet(0))
            runCurrent()
            assertEquals(EditorSideEffect.ShowError(R.string.editor_error_csv_single_sheet), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:Insert:") || it.startsWith(".uno:Move:") })
    }

    @Test
    fun uncommittedFormulaInput_commitsBeforeSaveBackSheetSwitchAndIgnoresUnchangedCommit() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("calc_commit.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(
            family = DocumentFamily.CALC,
            runtimeMode = EngineRuntimeMode.FULL_LIBREOFFICE_KIT,
            initialParts = listOf(DocumentPart(0, "Sheet1", "s1"), DocumentPart(1, "Sheet2", "s2")),
        )
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()

        // Unchanged commit does not send EnterString or mark modified.
        viewModel.onIntent(EditorIntent.CommitFormulaBarText(""))
        runCurrent()
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:EnterString:") })
        assertFalse(viewModel.uiState.value.session!!.isModified)

        // Typing without pressing Enter marks modified and commits before SaveToOrigin.
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("42"))
        assertEquals(SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        assertFalse(viewModel.uiState.value.calcState.isFormulaEditing)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:EnterString:") && "42" in it })
        assertEquals(1, fakeLok.saveWorkingCopyCount)

        // Switching sheets commits pending formula input on Sheet1 before selecting Sheet2.
        fakeLok.engineLog.clear()
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("99"))
        viewModel.onIntent(EditorIntent.SelectPart(1))
        runCurrent()
        val enterIdx = fakeLok.engineLog.indexOf(".uno:EnterString")
        val partIdx = fakeLok.engineLog.indexOf("PART:1")
        assertTrue("Expected formula commit before part switch, log=${fakeLok.engineLog}", enterIdx in 0 until partIdx)

        // Back commits a modified formula instead of silently discarding it.
        fakeLok.unoLog.clear()
        viewModel.onIntent(EditorIntent.UpdateFormulaInput("123"))
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        runCurrent()
        assertFalse(viewModel.uiState.value.calcState.isFormulaEditing)
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:EnterString:") && "123" in it })
    }

    @Test
    fun timedAutosave_leavesAFormulaBeingWrittenAlone_butCommitsItWhenTheAppGoesToTheBackground() = runTest(testDispatcher) {
        val calcFile = tempFolder.newFile("calc_draft.ods").apply { writeText("sheet") }
        val fakeLok = TestLokGateway(family = DocumentFamily.CALC)
        val viewModel = newEditor(calcFile, fakeLok)
        viewModel.open(calcFile)
        runCurrent()

        viewModel.onIntent(EditorIntent.UpdateFormulaInput("=SUM(A1"))
        advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
        runCurrent()
        assertTrue(viewModel.uiState.value.calcState.isFormulaEditing)
        assertEquals("=SUM(A1", viewModel.uiState.value.calcState.formulaInputText)
        assertTrue(fakeLok.unoLog.none { it.startsWith(".uno:EnterString:") })

        viewModel.onIntent(EditorIntent.OnAppBackgrounded)
        runCurrent()
        assertTrue(fakeLok.unoLog.any { it.startsWith(".uno:EnterString:") && "=SUM(A1" in it })
    }

    private inner class TestLokGateway(
        private val failOpen: Boolean = false,
        private val family: DocumentFamily = DocumentFamily.WRITER,
        private val forceReadOnly: Boolean = false,
        private val requireModifyPassword: Boolean = false,
        private val runtimeMode: EngineRuntimeMode = EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE,
        private val isDelimitedText: Boolean = false,
        private val initialParts: List<DocumentPart> = listOf(
            DocumentPart(0, "Page 1", "h0"),
            DocumentPart(1, "Page 2", "h1"),
        ),
    ) : LokEngineGateway {
        val eventsFlow = MutableSharedFlow<LokCallbackEvent>(extraBufferCapacity = 32)
        override val watchdogStalls = MutableSharedFlow<EngineWatchdogStall>(extraBufferCapacity = 4)
        val readOnlyCalls = mutableListOf<Boolean>()

        override suspend fun setReadOnly(sessionId: SessionId, readOnly: Boolean): Result<Boolean> {
            readOnlyCalls += readOnly
            return Result.success(readOnly)
        }

        val touchLog = mutableListOf<String>()
        val unoLog = mutableListOf<String>()

        /** Part switches, commands, touches and typed text in the order they arrived. */
        val engineLog = mutableListOf<String>()
        val notifiedCommands = mutableListOf<UnoCommand>()
        val imeLog = mutableListOf<String>()
        val jsDialogLog = mutableListOf<String>()
        val formulaLog = mutableListOf<String>()
        var formula: String? = null
        override var lastInitDiagnostic: String? = null
        var openSessionCount: Int = 0
        var saveWorkingCopyCount: Int = 0
        var closeSessionCount: Int = 0
        var embeddedFormulaOpen: Boolean = false

        /** The length of the engine's undo list. Like the engine, this fake does not report such edits. */
        var undoActions: Int = 0
        var throwOnNextUno: Boolean = false
        var throwOnNextTouch: Boolean = false
        var onOpenSession: ((SessionId) -> Unit)? = null

        /** When set, openSession suspends until it completes. */
        var openGate: CompletableDeferred<Unit>? = null

        /** When set, the next working-copy saves suspend until it completes (simulates slow native I/O). */
        var saveGate: CompletableDeferred<Unit>? = null
        var onSaveWorkingCopy: ((workingPath: String) -> Unit)? = null

        var onKeyEvent: (suspend (keyCode: Int) -> Unit)? = null

        /** What the engine writes to a file to be sealed; `null` leaves the document as loaded. */
        var onSaveCopy: ((File) -> Unit)? = null
        var lastExportFormat: String? = null

        /** Body of the `.odt` the engine exports; `null` exports something unreadable. */
        var odtBody: String? = null
        var lastPdfOptions: PdfExportOptions? = null
        private val workingPaths = mutableMapOf<SessionId, String>()
        override val events: Flow<LokCallbackEvent> = eventsFlow

        override suspend fun openSession(
            sessionId: SessionId,
            workingFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> = openSessionFromSource(
            sessionId = sessionId,
            workingFilePath = workingFilePath,
            loadFilePath = workingFilePath,
            displayName = displayName,
            mimeType = mimeType,
            originUriRaw = originUriRaw,
            password = password,
            readOnly = readOnly,
        )

        override suspend fun openSessionFromSource(
            sessionId: SessionId,
            workingFilePath: String,
            loadFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> {
            openSessionCount++
            workingPaths[sessionId] = workingFilePath
            openGate?.await()
            if (failOpen) return Result.failure(IllegalStateException("Corrupted document"))
            if (requireModifyPassword && !readOnly && password.isNullOrEmpty()) {
                return Result.failure(
                    com.libreproject.core.lok.DocumentPasswordRequiredException(
                        isToModify = true,
                        wrongPassword = false,
                    ),
                )
            }
            onOpenSession?.invoke(sessionId)
            return Result.success(
                DocumentSession(
                    sessionId = sessionId,
                    primaryViewId = ViewId(0),
                    originUri = DocumentUri(originUriRaw),
                    workingFilePath = workingFilePath,
                    displayName = displayName,
                    mimeType = mimeType,
                    family = family,
                    pageOrPartCount = initialParts.size,
                    currentPartIndex = 0,
                    parts = initialParts,
                    documentSizeTwips = TwipRect.A4_PAGE,
                    isReadOnly = readOnly || forceReadOnly,
                    isModified = false,
                    signatureState = SignatureState.NONE,
                    runtimeMode = runtimeMode,
                    isDelimitedText = isDelimitedText,
                ),
            )
        }

        override suspend fun getCommandValues(sessionId: SessionId, command: String): Result<String> =
            if (command == ".uno:Undo") Result.success("$undoActions actions") else super.getCommandValues(sessionId, command)
        override suspend fun closeSession(sessionId: SessionId) {
            closeSessionCount++
        }
        val selectPartLog = mutableListOf<Int>()
        /** While set, the engine has not got round to switching parts yet. */
        var selectPartGate: CompletableDeferred<Unit>? = null
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> {
            selectPartLog += partIndex
            engineLog += "PART:$partIndex"
            selectPartGate?.await()
            return Result.success(Unit)
        }
        val viewModeLog = mutableListOf<SlideViewMode>()
        override suspend fun setSlideViewMode(sessionId: SessionId, mode: SlideViewMode): Result<Unit> {
            viewModeLog += mode
            eventsFlow.emit(
                LokCallbackEvent.DocumentSizeOrPartsChanged(
                    sessionId = sessionId,
                    viewId = ViewId(0),
                    sizeTwips = TwipRect.A4_PAGE,
                    currentPart = 0,
                    parts = initialParts,
                    slideViewMode = mode,
                ),
            )
            return Result.success(Unit)
        }
        var trackedChanges: List<TrackedChange> = emptyList()
        var trackedChangesReads = 0
        override suspend fun trackedChanges(sessionId: SessionId): Result<List<TrackedChange>> {
            trackedChangesReads++
            return Result.success(trackedChanges)
        }
        override suspend fun settleTrackedChange(sessionId: SessionId, changeId: Long, accept: Boolean): Result<Boolean> {
            val exists = trackedChanges.any { it.id == changeId }
            trackedChanges = trackedChanges.filterNot { it.id == changeId }
            return Result.success(exists)
        }
        var contentControlTaken = true
        val contentControlLog = mutableListOf<Pair<ContentControl, ContentControlInput>>()
        override suspend fun fillContentControl(
            sessionId: SessionId,
            control: ContentControl,
            input: ContentControlInput,
        ): Result<Boolean> {
            contentControlLog += control to input
            return Result.success(contentControlTaken)
        }
        val movePartLog = mutableListOf<String>()
        override suspend fun movePart(sessionId: SessionId, fromIndex: Int, toIndex: Int): Result<Unit> {
            movePartLog += "MOVE:$fromIndex->$toIndex"
            return Result.success(Unit)
        }
        override suspend fun formulaMarkup(sessionId: SessionId): String? = formula
        override suspend fun setFormulaMarkup(sessionId: SessionId, markup: String, redraw: Boolean): Result<Unit> {
            formulaLog += "$markup:$redraw"
            return Result.success(Unit)
        }
        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>) = Unit
        override suspend fun postUnoCommand(sessionId: SessionId, viewId: ViewId, command: UnoCommand, args: Map<String, UnoArgValue>, notifyWhenFinished: Boolean) {
            if (throwOnNextUno) {
                throwOnNextUno = false
                throw IllegalStateException("Simulated UNO crash")
            }
            // The engine routes every command to the formula while one is open inside the document.
            val target = if (embeddedFormulaOpen) DocumentFamily.MATH else family
            UnoContract.violation(target, command, args)?.let { contractViolations += it }
            unoLog += "${command.command}:$args"
            engineLog += command.command
            if (notifyWhenFinished) notifiedCommands += command
        }
        override suspend fun postTouchEvent(sessionId: SessionId, viewId: ViewId, action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip, clickCount: Int, modifiers: Int) {
            if (throwOnNextTouch) {
                throwOnNextTouch = false
                throw IllegalStateException("Simulated touch crash")
            }
            touchLog += "TOUCH:${action.name}:${xTwip.value},${yTwip.value}:count=$clickCount:mod=$modifiers"
            engineLog += "TOUCH:${action.name}"
        }
        override suspend fun setTextSelection(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.TextSelectionType, xTwip: Twip, yTwip: Twip) {
            touchLog += "SELECT_TEXT:${type.name}:${xTwip.value},${yTwip.value}"
        }
        override suspend fun setGraphicSelection(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.GraphicSelectionType, xTwip: Twip, yTwip: Twip) {
            touchLog += "SELECT_GRAPHIC:${type.name}:${xTwip.value},${yTwip.value}"
        }
        override suspend fun postImeExtTextInput(sessionId: SessionId, viewId: ViewId, phase: LokEngineGateway.ImeCompositionPhase, text: String) {
            imeLog += "${phase.name}:$text"
            engineLog += "IME:${phase.name}"
        }
        override suspend fun postKeyEvent(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.KeyAction, charCode: Int, keyCode: Int) {
            onKeyEvent?.invoke(keyCode)
        }
        override suspend fun sendJsDialogAction(
            sessionId: SessionId,
            viewId: ViewId,
            dialogId: String,
            widgetId: String,
            action: String,
            data: String?,
            widgetType: String,
        ) {
            jsDialogLog += if (widgetType.isNotBlank()) "$dialogId:$widgetId:$widgetType:$action" else "$dialogId:$widgetId:$action"
        }
        override suspend fun exportPdf(sessionId: SessionId, targetPath: String, options: PdfExportOptions): Result<Unit> {
            lastPdfOptions = options
            return saveWorkingCopy(sessionId, "pdf", targetPath)
        }
        override suspend fun saveWorkingCopy(sessionId: SessionId, exportFormatFilter: String?, targetPath: String?): Result<Unit> {
            saveGate?.await()
            saveWorkingCopyCount++
            lastExportFormat = exportFormatFilter
            val workingPath = workingPaths[sessionId]
            if (targetPath == null && workingPath != null) onSaveWorkingCopy?.invoke(workingPath)
            if (targetPath != null && exportFormatFilter == null && workingPath != null) {
                // An engine copy save into a sealing staging file: the document as loaded.
                File(workingPath).copyTo(File(targetPath), overwrite = true)
                onSaveCopy?.invoke(File(targetPath))
            } else if (targetPath != null && exportFormatFilter == "odt" && odtBody != null) {
                ZipOutputStream(File(targetPath).outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("content.xml"))
                    zip.write("<body xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\">$odtBody</body>".toByteArray())
                    zip.closeEntry()
                }
            } else if (targetPath != null) {
                val payload = if (exportFormatFilter.equals("pdf", ignoreCase = true)) {
                    "%PDF-1.4\n%%EOF\n"
                } else {
                    "EXPORTED-${exportFormatFilter.orEmpty()}"
                }
                File(targetPath).writeText(payload)
            }
            return Result.success(Unit)
        }
        override suspend fun trimNativeMemory(level: Int) = Unit
    }
}
