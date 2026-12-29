package com.libreproject.feature.editorshell

import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.data.testing.MainDispatcherRule
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.testing.FakeLokEngineGateway
import com.libreproject.core.model.CsvExportEncoding
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.CsvExportSeparator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EditingContext
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Editor-shell regression suite for data-loss paths (G2): continuous-typing autosave cap,
 * embedded formula discard guard, CSV export options, and conflict reload preservation.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DataLossEditorRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher = mainDispatcherRule.dispatcher

    @Test
    fun continuousEditingWithoutIdlePause_stillCheckpointsAtMaxWaitCap() = runTest(testDispatcher) {
        val file = tempFolder.newFile("continuous.odt").apply { writeText("v1") }
        val lok = FakeLokEngineGateway(family = DocumentFamily.WRITER)
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_cap"), file)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            testDispatcher,
        )
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))
        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(file.toURI().toString())))
        runCurrent()

        // Edit every 10s (< 15s idle delay) for 70s: max-wait cap (60s) must force a checkpoint.
        repeat(7) {
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            advanceTimeBy(10_000L)
            runCurrent()
        }
        assertTrue("Expected at least one checkpoint despite continuous edits", lok.savedFiles.isNotEmpty())
    }

    @Test
    fun leavingDirtyEmbeddedFormula_promptsBeforeDiscardingAndAppliesOnConfirm() = runTest(testDispatcher) {
        val file = tempFolder.newFile("paper.odt").apply { writeText("doc") }
        val lok = FakeLokEngineGateway(family = DocumentFamily.WRITER)
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_math_guard"), file)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            testDispatcher,
        )
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))
        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(file.toURI().toString())))
        runCurrent()
        val session = viewModel.uiState.value.session!!

        lok.eventsFlow.emit(LokCallbackEvent.ContextChanged(session.sessionId, ViewId(0), EditingContext.EMBEDDED_MATH))
        runCurrent()
        viewModel.onIntent(EditorIntent.UpdateStarMathMarkup("a over b"))
        assertTrue(viewModel.uiState.value.starMathState.isDirty)

        // A tap beside the formula would close it: asked first, and not sent.
        viewModel.onIntent(EditorIntent.SendDocumentTap(Twip(10L), Twip(10L)))
        assertTrue(viewModel.uiState.value.showPendingFormulaDiscardDialog)
        viewModel.onIntent(EditorIntent.DismissFormulaExitDialog)
        assertEquals("a over b", viewModel.uiState.value.starMathState.markupText)

        // Pressing Back or exiting OLE opens confirmation instead of dropping the formula.
        viewModel.onIntent(EditorIntent.RequestNavigateBack)
        assertTrue(viewModel.uiState.value.showPendingFormulaDiscardDialog)
        assertTrue(viewModel.uiState.value.isInPlaceOleActive)

        // Confirming applies the formula and exits OLE.
        viewModel.onIntent(EditorIntent.ConfirmApplyAndExitFormula)
        runCurrent()
        assertFalse(viewModel.uiState.value.showPendingFormulaDiscardDialog)
        assertFalse(viewModel.uiState.value.isInPlaceOleActive)
        assertTrue(lok.unoCalls.any { it.first == UnoCommand.MATH_SET_FORMULA })
    }

    @Test
    fun csvExportDialogChoices_reachGatewayExportCsv() = runTest(testDispatcher) {
        val file = tempFolder.newFile("book.xlsx").apply { writeText("xlsx") }
        val target = tempFolder.newFile("sheet2.csv")
        val lok = FakeLokEngineGateway(
            family = DocumentFamily.CALC,
            initialParts = listOf(DocumentPart(0, "Sheet1", "h0"), DocumentPart(1, "Sheet2", "h1")),
        )
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_csv_opt"))
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            testDispatcher,
        )
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))
        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(file.toURI().toString())))
        runCurrent()

        val chosen = CsvExportOptions(
            sheetIndex = 1,
            encoding = CsvExportEncoding.CP949,
            separator = CsvExportSeparator.SEMICOLON,
        )
        viewModel.onIntent(EditorIntent.ChooseCsvOptions(chosen))
        viewModel.onIntent(EditorIntent.ExportDocument(ExportFormat.CSV, DocumentUri(target.toURI().toString())))
        runCurrent()

        assertEquals(chosen, lok.lastCsvOptions)
        assertEquals("EXPORTED", target.readText())
    }

    @Test
    fun conflictReloadOrigin_preservesAdditionalEditsTypedAfterConflictDetected() = runTest(testDispatcher) {
        val sessionsDir = tempFolder.newFolder("sessions_conflict_reload")
        val origin = tempFolder.newFile("shared.odt").apply { writeText("v1") }
        var originModified = 100L
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
                OriginFileMetadata(origin.name, "application/vnd.oasis.opendocument.text", origin.length(), originModified),
            )
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                origin.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(origin, overwrite = true)
            }
        }
        val lok = FakeLokEngineGateway(family = DocumentFamily.WRITER)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            testDispatcher,
        )
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))
        viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(origin.toURI().toString())))
        runCurrent()

        // External edit advances origin timestamp -> save produces conflict copy #1.
        originModified = 200L
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        viewModel.onIntent(EditorIntent.SaveToOrigin)
        runCurrent()
        val conflictsDir = File(sessionsDir, "conflicts")
        assertEquals(1, conflictsDir.listFiles().orEmpty().size)

        // User types more edits after the conflict, then chooses "Reload origin".
        viewModel.onIntent(EditorIntent.MarkDocumentModified)
        // The autosave in between writes only the working copy, which reloading removes.
        advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
        runCurrent()
        viewModel.onIntent(EditorIntent.ResolveConflictReloadOrigin)
        runCurrent()

        // Additional edits were preserved as another conflict snapshot before reloading.
        assertEquals(2, conflictsDir.listFiles().orEmpty().size)
    }

    @Test
    fun autosaveAndOriginSave_whenStorageFull_reportNoSpaceErrorAndKeepModifiedState() = runTest(testDispatcher) {
        val sessionsDir = tempFolder.newFolder("sessions_editor_nospace")
        val origin = tempFolder.newFile("draft.odt").apply { writeText("v1") }
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun availableStorageBytes(): Long = 2048L // Below 1 MiB save headroom
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
                OriginFileMetadata(origin.name, "application/vnd.oasis.opendocument.text", origin.length(), origin.lastModified()),
            )
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                origin.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(origin, overwrite = true)
            }
        }
        val lok = FakeLokEngineGateway(family = DocumentFamily.WRITER)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            testDispatcher,
        )
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))
        val effects = mutableListOf<EditorSideEffect>()
        val collectJob = launch { viewModel.sideEffects.collect { effects += it } }
        try {
            viewModel.onIntent(EditorIntent.OpenDocument(DocumentUri(origin.toURI().toString())))
            runCurrent()

            // Autosave hits storage-full guard -> emits autosave error with no-space detail and stays modified.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            advanceTimeBy(EditorViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 1)
            runCurrent()
            assertEquals(com.libreproject.core.model.SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)
            assertTrue(
                effects.any {
                    it is EditorSideEffect.ShowError &&
                        it.messageRes == R.string.editor_error_autosave &&
                        it.detailRes == R.string.editor_error_reason_no_space
                },
            )

            // Explicit SaveToOrigin hits storage-full guard -> emits save error with no-space detail, origin intact.
            effects.clear()
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals("v1", origin.readText())
            assertEquals(com.libreproject.core.model.SyncBadgeState.MODIFIED_LOCAL, viewModel.uiState.value.syncStatus)
            assertTrue(
                effects.any {
                    it is EditorSideEffect.ShowError &&
                        it.messageRes == R.string.editor_error_save &&
                        it.detailRes == R.string.editor_error_reason_no_space
                },
            )
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun editorRenameDocument_updatesSessionJournalRecentsAndSavesToNewOrigin() = runTest(testDispatcher) {
        val sessionsDir = tempFolder.newFolder("sessions_editor_rename")
        val docsDir = File(sessionsDir.parentFile, "local_documents").apply { mkdirs() }
        val original = File(docsDir, "Meeting.odt").apply { writeText("v1") }
        val originalUri = DocumentUri(original.toURI().toString())
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val connector = FileOriginConnector(sessionsDir)
        val lok = FakeLokEngineGateway(family = DocumentFamily.WRITER).apply {
            onWriteWorkingCopy = { it.writeText("v2 edited before rename") }
        }
        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, lok, testDispatcher)
        val viewModel = EditorViewModel(coordinator, lok, DocumentSecurityInspector(testDispatcher))

        val effects = mutableListOf<EditorSideEffect>()
        val collectJob = launch { viewModel.sideEffects.collect { effects += it } }
        try {
            viewModel.onIntent(EditorIntent.OpenDocument(originalUri))
            runCurrent()
            recentDao.setPinned(originalUri.raw, true)
            assertTrue(viewModel.uiState.value.isOriginRenameable)

            // Type an edit, then rename while open without saving first.
            viewModel.onIntent(EditorIntent.MarkDocumentModified)
            viewModel.onIntent(EditorIntent.RenameDocument("Quarterly Review"))
            runCurrent()

            val expectedFile = File(docsDir, "Quarterly Review.odt")
            val expectedUri = DocumentUri(expectedFile.toURI().toString())
            assertFalse(original.exists())
            assertTrue(expectedFile.exists())
            assertEquals("Quarterly Review.odt", viewModel.uiState.value.session?.displayName)
            assertEquals(expectedUri, viewModel.uiState.value.session?.originUri)
            assertTrue(effects.any { it == EditorSideEffect.ShowRenamedToast("Quarterly Review.odt") })

            // Active journal row and pinned recent entry migrated to the new URI.
            val sid = viewModel.uiState.value.session!!.sessionId.value
            assertEquals(expectedUri.raw, journalDao.findBySessionId(sid)?.originUriRaw)
            assertEquals("Quarterly Review.odt", journalDao.findBySessionId(sid)?.displayName)
            assertEquals(true, recentDao.findPinned(expectedUri.raw))

            // Subsequent save writes the unsaved edit to the renamed file.
            viewModel.onIntent(EditorIntent.SaveToOrigin)
            runCurrent()
            assertEquals("v2 edited before rename", expectedFile.readText())

            // Duplicate target name reports name-taken error without disturbing session.
            File(docsDir, "Existing.odt").writeText("other")
            effects.clear()
            viewModel.onIntent(EditorIntent.RenameDocument("Existing"))
            runCurrent()
            assertEquals("Quarterly Review.odt", viewModel.uiState.value.session?.displayName)
            assertTrue(
                effects.any {
                    it is EditorSideEffect.ShowError &&
                        it.messageRes == R.string.editor_error_rename &&
                        it.detailRes == R.string.editor_error_reason_name_taken
                },
            )
        } finally {
            collectJob.cancel()
        }
    }
}
