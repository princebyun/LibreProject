package com.libreproject.feature.basestudio

import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI

@OptIn(ExperimentalCoroutinesApi::class)
class BaseStudioViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun loadEditTableRunSqlFormAndPersistOdb_roundTripsCleanly() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("base_work", "working_sessions")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = workDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
                val f = File(URI(uri.raw))
                OriginFileMetadata(f.name, "application/vnd.oasis.opendocument.database", f.length(), f.lastModified())
            }
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                val src = File(URI(uri.raw))
                destinationFile.parentFile?.mkdirs()
                src.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                val dst = File(URI(targetUri.raw))
                sourceFile.copyTo(dst, overwrite = true)
            }
        }
        val creator = SampleDocumentCreator(connector, testDispatcher)
        val repo = OdbDatabaseRepository(connector, testDispatcher)
        val workingStore = OdbWorkingCopyStore(connector, InMemoryRecentDao(), InMemoryJournalDao(), testDispatcher)
        val odbUri = creator.createNewDocument(DocumentFamily.BASE, "Warehouse").getOrThrow()

        val vm = BaseStudioViewModel(repo, workingStore, testDispatcher)
        vm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()

        val initial = vm.uiState.value as BaseStudioUiState.Loaded
        assertEquals("ITEMS", initial.selectedTableName)
        assertEquals(3, initial.activeTable!!.rows.size)
        assertEquals(1, initial.document.forms.size)
        assertEquals(1, initial.document.reports.size)

        // 1. SQL SELECT with WHERE & ORDER BY
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("SELECT NAME, QTY FROM ITEMS WHERE QTY > 10 ORDER BY QTY DESC"))
        vm.onIntent(BaseStudioIntent.RunSqlQuery)
        advanceUntilIdle()
        val afterSelect = vm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(afterSelect.lastQueryResult!!.isError)
        assertEquals(2, afterSelect.lastQueryResult!!.rows.size)
        assertEquals("Stylus Pen Gen2", afterSelect.lastQueryResult!!.rows[0][0])

        // 2. Form record insertion + SQL query save + persist back to .odb archive
        vm.onIntent(
            BaseStudioIntent.AppendFormRecord(
                tableName = "ITEMS",
                values = listOf("4", "Mechanical Keyboard", "Accessory", "25", "165000"),
            ),
        )
        vm.onIntent(BaseStudioIntent.SaveCurrentQuery("HighStock"))

        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.SaveDatabase)
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowSavedNotice, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }

        // 3. Reload .odb from disk and confirm 4 rows & saved query persisted!
        val reloaded = repo.openDatabase(odbUri).getOrThrow()
        assertEquals(4, reloaded.tables.first { it.name == "ITEMS" }.rows.size)
        assertTrue(reloaded.savedQueries.any { it.name == "HighStock" })
    }

    @Test
    fun back_closesCleanStudioImmediately_butAsksBeforeDroppingUnsavedEdits() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("BackGuard")

        vm.sideEffects.test {
            // Clean -> closes straight away.
            vm.onIntent(BaseStudioIntent.RequestClose)
            assertEquals(BaseStudioSideEffect.CloseStudio, awaitItem())

            // Dirty -> dialog instead of closing.
            vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("9", "Cable", "Accessory", "3", "9000")))
            vm.onIntent(BaseStudioIntent.RequestClose)
            assertTrue((vm.uiState.value as BaseStudioUiState.Loaded).showUnsavedChangesDialog)
            expectNoEvents()

            // Cancel keeps editing.
            vm.onIntent(BaseStudioIntent.DismissUnsavedChangesDialog)
            assertFalse((vm.uiState.value as BaseStudioUiState.Loaded).showUnsavedChangesDialog)
            expectNoEvents()

            // Save & close writes the archive, then closes.
            vm.onIntent(BaseStudioIntent.RequestClose)
            vm.onIntent(BaseStudioIntent.SaveAndClose)
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowSavedNotice, awaitItem())
            assertEquals(BaseStudioSideEffect.CloseStudio, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(4, repoFor.openDatabase(odbUri).getOrThrow().tables.first { it.name == "ITEMS" }.rows.size)
    }

    @Test
    fun loadRepeatedAfterActivityRecreation_keepsUnsavedEditsInsteadOfReloadingTheOrigin() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("Recreate")
        vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("9", "Cable", "Accessory", "3", "9000")))
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("SELECT NAME FROM ITEMS"))

        // The recreated screen's LaunchedEffect asks for the same database again.
        vm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()

        val state = vm.uiState.value as BaseStudioUiState.Loaded
        assertTrue(state.isDirty)
        assertEquals(4, state.document.tables.first { it.name == "ITEMS" }.rows.size)
        assertEquals("SELECT NAME FROM ITEMS", state.sqlDraft)
    }

    @Test
    fun discardAndClose_leavesOriginUntouched() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("Discard")

        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("9", "Cable", "Accessory", "3", "9000")))
            vm.onIntent(BaseStudioIntent.RequestClose)
            vm.onIntent(BaseStudioIntent.DiscardAndClose)
            assertEquals(BaseStudioSideEffect.CloseStudio, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(3, repoFor.openDatabase(odbUri).getOrThrow().tables.first { it.name == "ITEMS" }.rows.size)
    }

    @Test
    fun editMadeWhileSaving_keepsStudioDirty() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("SaveRace")

        vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("9", "Cable", "Accessory", "3", "9000")))
        vm.onIntent(BaseStudioIntent.SaveDatabase)
        // The save is queued on the I/O dispatcher; this edit lands before it completes.
        vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("10", "Hub", "Accessory", "1", "30000")))
        advanceUntilIdle()

        val state = vm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(state.isSaving)
        assertTrue("the second record is not in the saved file", state.isDirty)
    }

    @Test
    fun formFieldDraft_marksUnsavedChangesGuardsBackAndAutoCommitsOnSaveAndClose() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("FormDraft")
        val initial = vm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(initial.hasUnsavedChanges)
        val originalName = initial.activeTable!!.rows[0][1]

        // Typing into a form field (without tapping Save Record) must mark unsaved changes
        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = "Edited Tablet"))
        val edited = vm.uiState.value as BaseStudioUiState.Loaded
        assertTrue(edited.hasUnsavedFormDraft)
        assertTrue(edited.hasUnsavedChanges)

        // Reverting back to the original value clears the draft dirty flag
        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = originalName))
        assertFalse((vm.uiState.value as BaseStudioUiState.Loaded).hasUnsavedChanges)

        // Re-edit and press Back -> unsaved dialog appears instead of losing input
        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = "Tablet Ultra"))
        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.RequestClose)
            assertTrue((vm.uiState.value as BaseStudioUiState.Loaded).showUnsavedChangesDialog)
            expectNoEvents()

            // Save & Close auto-commits the form draft into the .odb archive
            vm.onIntent(BaseStudioIntent.SaveAndClose)
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowSavedNotice, awaitItem())
            assertEquals(BaseStudioSideEffect.CloseStudio, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        val persisted = repoFor.openDatabase(odbUri).getOrThrow()
        assertEquals("Tablet Ultra", persisted.tables.first { it.name == "ITEMS" }.rows[0][1])
    }

    @Test
    fun loadSavedQuery_runsSelectReadOnlyButNeverAutoExecutesDmlOrMultiStatement() = runTest(testDispatcher) {
        assertTrue(isReadOnlySelectSql("SELECT * FROM ITEMS"))
        assertTrue(isReadOnlySelectSql("  -- header\n  select NAME from ITEMS;  "))
        assertTrue(isReadOnlySelectSql("/* block */ SELECT * FROM ITEMS WHERE NAME = 'a;b'"))
        assertFalse(isReadOnlySelectSql("DELETE FROM ITEMS"))
        assertFalse(isReadOnlySelectSql("UPDATE ITEMS SET QTY = '0'"))
        assertFalse(isReadOnlySelectSql("INSERT INTO ITEMS VALUES ('9','X','Y','1','1')"))
        assertFalse(isReadOnlySelectSql("CREATE TABLE T (ID INT)"))
        assertFalse(isReadOnlySelectSql("SELECT * FROM ITEMS; DELETE FROM ITEMS"))

        val (vm, _) = loadedStudio("DmlGuard")
        val dmlQuery = com.libreproject.core.model.OdbSavedQuery("WipeAll", "DELETE FROM ITEMS WHERE ID = '1'")
        val selectQuery = com.libreproject.core.model.OdbSavedQuery("AllItems", "SELECT * FROM ITEMS")

        vm.sideEffects.test {
            // Tapping a saved DML chip must NOT execute it or mutate the table
            vm.onIntent(BaseStudioIntent.LoadSavedQuery(dmlQuery))
            val afterDmlLoad = vm.uiState.value as BaseStudioUiState.Loaded
            assertEquals(dmlQuery.sql, afterDmlLoad.sqlDraft)
            assertEquals(3, afterDmlLoad.activeTable!!.rows.size)
            assertEquals(null, afterDmlLoad.lastQueryResult)
            assertFalse(afterDmlLoad.isDirty)
            assertEquals(
                BaseStudioSideEffect.ShowMessage(R.string.base_sql_dml_loaded_notice),
                awaitItem(),
            )

            // Tapping a read-only SELECT chip executes preview safely without marking dirty
            vm.onIntent(BaseStudioIntent.LoadSavedQuery(selectQuery))
            advanceUntilIdle()
            val afterSelectLoad = vm.uiState.value as BaseStudioUiState.Loaded
            assertEquals(3, afterSelectLoad.lastQueryResult!!.rows.size)
            assertFalse(afterSelectLoad.isDirty)
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createTable_preservesHangulIdentifiersAndRunsSqlOnDefaultDispatcher() = runTest(testDispatcher) {
        assertEquals("재고_목록", sanitizeSqlIdentifier("재고 목록"))
        assertEquals("상품명", sanitizeSqlIdentifier("상품명"))
        assertEquals("_2026매출", sanitizeSqlIdentifier("2026매출"))
        assertEquals("", sanitizeSqlIdentifier("   !!!   "))

        val (vm, _) = loadedStudio("HangulBase")
        vm.onIntent(BaseStudioIntent.CreateTable("재고 목록", listOf("상품명", "수량", "   ")))
        val afterCreate = vm.uiState.value as BaseStudioUiState.Loaded
        assertEquals("재고_목록", afterCreate.selectedTableName)
        assertEquals(listOf("상품명", "수량"), afterCreate.activeTable!!.columns.map { it.name })

        vm.onIntent(BaseStudioIntent.AddTableRow("재고_목록", listOf("태블릿", "8")))
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("SELECT 상품명 FROM 재고_목록 WHERE 수량 > 5"))
        vm.onIntent(BaseStudioIntent.RunSqlQuery)
        // Before advancing the injected DefaultDispatcher, SQL has not blocked the caller thread
        assertEquals(null, (vm.uiState.value as BaseStudioUiState.Loaded).lastQueryResult)
        advanceUntilIdle()

        val afterQuery = vm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(afterQuery.lastQueryResult!!.isError)
        assertEquals(listOf(listOf("태블릿")), afterQuery.lastQueryResult!!.rows)
    }

    @Test
    fun processDeathAfterOnAppBackgrounded_recoversTableQuerySqlAndFormDraftInFreshViewModel() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("CrashRecovery")

        // Edit table, save a SQL query, edit SQL draft, and leave an unsubmitted form field draft.
        vm.onIntent(BaseStudioIntent.AppendFormRecord("ITEMS", listOf("9", "Mechanical Pad", "Accessory", "7", "55000")))
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("SELECT NAME FROM ITEMS WHERE QTY < 10"))
        vm.onIntent(BaseStudioIntent.SaveCurrentQuery("LowQty"))
        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 3, columnIndex = 1, value = "Mechanical Pad Pro"))

        // ON_STOP checkpoints immediately without waiting for the 5s idle timer.
        vm.onIntent(BaseStudioIntent.OnAppBackgrounded)
        advanceUntilIdle()

        // Simulate Android killing the process: instantiate a brand-new ViewModel with the same disk/DB.
        val recoveredVm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        recoveredVm.sideEffects.test {
            recoveredVm.onIntent(BaseStudioIntent.Load(odbUri))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_recovered_notice), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }

        val state = recoveredVm.uiState.value as BaseStudioUiState.Loaded
        assertTrue(state.isDirty)
        assertTrue(state.hasUnsavedFormDraft)
        assertEquals(4, state.document.tables.first { it.name == "ITEMS" }.rows.size)
        assertTrue(state.document.savedQueries.any { it.name == "LowQty" })
        assertEquals("SELECT NAME FROM ITEMS WHERE QTY < 10", state.sqlDraft)
        assertEquals("Mechanical Pad Pro", state.formFieldDraft?.get(1))

        // Saving clears the recovery draft so reopening a third time starts completely clean.
        recoveredVm.onIntent(BaseStudioIntent.SaveAndClose)
        advanceUntilIdle()
        val afterSaveVm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        afterSaveVm.sideEffects.test {
            afterSaveVm.onIntent(BaseStudioIntent.Load(odbUri))
            advanceUntilIdle()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
        val cleanState = afterSaveVm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(cleanState.hasUnsavedChanges)
        assertEquals("Mechanical Pad Pro", cleanState.document.tables.first { it.name == "ITEMS" }.rows[3][1])
    }

    @Test
    fun idleAutoCheckpoint_persistsUnsavedEditsAndDiscardDeletesRecoveryDraft() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("IdleCheckpoint")

        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("12", "USB Hub", "Accessory", "6", "32000")))
        // Advance past the 5s idle debounce so the draft is written automatically.
        advanceTimeBy(BaseStudioViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS + 100L)
        advanceUntilIdle()

        // Reopening in a fresh ViewModel recovers the auto-checkpointed row.
        val recoveredVm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        recoveredVm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        assertEquals(4, (recoveredVm.uiState.value as BaseStudioUiState.Loaded).activeTable!!.rows.size)

        // Discarding deletes the working draft so a subsequent open returns to the original 3 rows.
        recoveredVm.onIntent(BaseStudioIntent.DiscardAndClose)
        advanceUntilIdle()

        val freshVm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        freshVm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        val freshState = freshVm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(freshState.hasUnsavedChanges)
        assertEquals(3, freshState.activeTable!!.rows.size)
    }

    private lateinit var repoFor: OdbDatabaseRepository
    private lateinit var storeFor: OdbWorkingCopyStore

    private suspend fun kotlinx.coroutines.test.TestScope.loadedStudio(title: String): Pair<BaseStudioViewModel, DocumentUri> {
        val workDir = tempFolder.newFolder("base_$title", "working_sessions")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = workDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
                val f = File(URI(uri.raw))
                OriginFileMetadata(f.name, "application/vnd.oasis.opendocument.database", f.length(), f.lastModified())
            }
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                File(URI(uri.raw)).copyTo(destinationFile, overwrite = true).length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
                Unit
            }
        }
        val odbUri = SampleDocumentCreator(connector, testDispatcher).createNewDocument(DocumentFamily.BASE, title).getOrThrow()
        repoFor = OdbDatabaseRepository(connector, testDispatcher)
        storeFor = OdbWorkingCopyStore(connector, InMemoryRecentDao(), InMemoryJournalDao(), testDispatcher)
        val vm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        vm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        return vm to odbUri
    }

    private class InMemoryRecentDao : RecentDocumentDao {
        private val items = MutableStateFlow<List<RecentDocumentEntity>>(emptyList())
        override fun observeAll(): Flow<List<RecentDocumentEntity>> = items
        override suspend fun upsert(entity: RecentDocumentEntity) {
            items.value = items.value.filterNot { it.uriRaw == entity.uriRaw } + entity
        }
        override suspend fun setPinned(uriRaw: String, pinned: Boolean) {
            items.value = items.value.map { if (it.uriRaw == uriRaw) it.copy(isPinned = pinned) else it }
        }
        override suspend fun updateFileSize(uriRaw: String, fileSizeBytes: Long) {
            items.value = items.value.map { if (it.uriRaw == uriRaw) it.copy(fileSizeBytes = fileSizeBytes) else it }
        }
        override suspend fun deleteByUri(uriRaw: String) {
            items.value = items.value.filterNot { it.uriRaw == uriRaw }
        }
    }

    private class InMemoryJournalDao : SessionJournalDao {
        private val entries = MutableStateFlow<Map<String, SessionJournalEntity>>(emptyMap())
        override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? =
            entries.value.values
                .filter { it.originUriRaw == originUriRaw && it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN }
                .maxByOrNull { it.lastCheckpointMillis }

        override fun observePendingRecoveryUris(): Flow<List<String>> = entries.map { map ->
            map.values
                .filter { it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN && it.hasUnflushedChanges }
                .map { it.originUriRaw }
        }

        override suspend fun findRecoverableSessionIds(): List<String> =
            entries.value.values
                .filter { it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN && it.hasUnflushedChanges }
                .map { it.sessionId }

        override suspend fun upsert(entity: SessionJournalEntity) {
            entries.value = entries.value + (entity.sessionId to entity)
        }

        override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) {
            val cur = entries.value[sessionId] ?: return
            entries.value = entries.value + (
                sessionId to cur.copy(state = state, lastCheckpointMillis = timestamp, hasUnflushedChanges = unflushed)
                )
        }

        override suspend fun updateOriginBaseline(sessionId: String, originModifiedMillis: Long) {
            val cur = entries.value[sessionId] ?: return
            entries.value = entries.value + (sessionId to cur.copy(originLastModifiedMillis = originModifiedMillis))
        }

        override suspend fun delete(sessionId: String) {
            entries.value = entries.value - sessionId
        }
    }
}
