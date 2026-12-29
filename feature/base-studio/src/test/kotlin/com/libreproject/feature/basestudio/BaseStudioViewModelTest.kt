package com.libreproject.feature.basestudio

import app.cash.turbine.test
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OdbSqlEngine
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.data.testing.MainDispatcherRule
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher = mainDispatcherRule.dispatcher

    @Test
    fun loadEditTableRunSqlFormAndPersistOdb_roundTripsCleanly() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("base_work", "working_sessions")
        val connector = FileOriginConnector(workDir)
        val creator = SampleDocumentCreator(connector, testDispatcher)
        val repo = OdbDatabaseRepository(connector, testDispatcher)
        val workingStore = OdbWorkingCopyStore(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), testDispatcher)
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
    fun formFieldDraft_isKeptWhenMovingOnWithoutSavingTheRecord() = runTest(testDispatcher) {
        val leaveForm = mapOf(
            "next record" to BaseStudioIntent.NavigateFormRecord(1),
            "another form" to BaseStudioIntent.SelectForm("Obj11"),
            "another tab" to BaseStudioIntent.SelectTab(BaseStudioTab.TABLES),
            "another table" to BaseStudioIntent.SelectTable("ITEMS"),
            "new table" to BaseStudioIntent.CreateTable("EXTRA", listOf("ID")),
            "new row" to BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Cable", "Accessory", "3", "9000")),
            "new form record" to BaseStudioIntent.AppendFormRecord("ITEMS", List(5) { "" }),
            "deleted other row" to BaseStudioIntent.DeleteTableRow("ITEMS", rowIndex = 2),
        )
        leaveForm.entries.forEachIndexed { index, (name, intent) ->
            val (vm, _) = loadedStudio("KeepDraft$index")
            vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = "Typed"))

            vm.onIntent(intent)

            val state = vm.uiState.value as BaseStudioUiState.Loaded
            assertEquals(name, "Typed", state.document.tables.first { it.name == "ITEMS" }.rows[0][1])
            assertEquals(name, null, state.formFieldDraft)
            assertTrue(name, state.isDirty)
        }
    }

    @Test
    fun runSqlQuery_seesTheFormDraftAndNeverOverwritesEditsMadeWhileItRan() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("SqlDraft")
        fun items() = (vm.uiState.value as BaseStudioUiState.Loaded).document.tables.first { it.name == "ITEMS" }.rows

        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = "Typed"))
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("DELETE FROM ITEMS WHERE ID = '3'"))
        vm.onIntent(BaseStudioIntent.RunSqlQuery)
        advanceUntilIdle()
        assertEquals(2, items().size)
        assertEquals("Typed", items()[0][1])

        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.UpdateSqlDraft("DELETE FROM ITEMS WHERE ID = '2'"))
            vm.onIntent(BaseStudioIntent.RunSqlQuery)
            // Typed before the statement finished on the background dispatcher.
            vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 1, columnIndex = 1, value = "Late"))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_sql_not_applied_notice), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertEquals(2, items().size)
        assertEquals("Late", (vm.uiState.value as BaseStudioUiState.Loaded).formFieldDraft?.get(1))
        // Not the previous statement's "1 rows deleted", which would read as this one's outcome.
        assertEquals(null, (vm.uiState.value as BaseStudioUiState.Loaded).lastQueryResult)
    }

    @Test
    fun formDraft_isWrittenToTheTableItWasTypedFor_evenWhenTheFormHasNone() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("UnboundForm")
        val loaded = vm.uiState.value as BaseStudioUiState.Loaded
        val other = OdbTableData("OTHER", listOf(OdbColumnSpec("ID", "INTEGER", true)), listOf(listOf("1")))
        val typing = loaded.copy(
            document = loaded.document.copy(
                tables = listOf(other) + loaded.document.tables,
                forms = loaded.document.forms.map { it.copy(boundTable = "GONE") },
            ),
            selectedTableName = "OTHER",
            formFieldDraft = listOf("1", "Typed", "", "", ""),
            formDraftTable = "ITEMS",
        )

        val committed = commitPendingFormDraft(typing)
        assertEquals(listOf(listOf("1")), committed.document.tables.first { it.name == "OTHER" }.rows)
        assertEquals("Typed", committed.document.tables.first { it.name == "ITEMS" }.rows[0][1])
        // Nothing typed any more: the form follows the selected table again.
        assertEquals("OTHER", committed.activeFormBoundTable?.name)
        assertEquals("ITEMS", typing.toWorkingDraft().formDraftTable)
        assertEquals(null, committed.toWorkingDraft().formDraftTable)
    }

    @Test
    fun savingAQuery_replacesOnlyTheOneItNames() {
        val inSales = OdbSavedQuery("Top", "SELECT 1", folder = "Sales")
        val inStock = OdbSavedQuery("Top", "SELECT 2", folder = "Stock")
        val outside = OdbSavedQuery("Top", "SELECT 3")
        assertEquals(
            listOf(inSales, outside.copy(sql = "X"), inStock),
            withSavedQuery(listOf(inSales, outside, inStock), "Top", "X"),
        )
        assertEquals(listOf(inSales.copy(name = "TOP", sql = "X")), withSavedQuery(listOf(inSales), "TOP", "X"))
        // Which of the two is meant is unknown: neither is overwritten.
        assertEquals(
            listOf(inSales, inStock, OdbSavedQuery("Top", "X")),
            withSavedQuery(listOf(inSales, inStock), "Top", "X"),
        )
    }

    @Test
    fun failedCheckpoint_isTriedAgainInsteadOfCountingAsStored() = runTest(testDispatcher) {
        val journal = InMemorySessionJournalDao()
        var failing = false
        val flaky = object : SessionJournalDao by journal {
            override suspend fun upsert(entity: SessionJournalEntity) {
                if (failing) error("disk I/O error")
                journal.upsert(entity)
            }
        }
        val (vm, _) = loadedStudio("FlakyCheckpoint", flaky)
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Kept", "Accessory", "3", "9000")))
        failing = true
        vm.onIntent(BaseStudioIntent.OnAppBackgrounded)
        advanceUntilIdle()
        assertTrue(journal.entries.values.none { it.hasUnflushedChanges })

        failing = false
        vm.onIntent(BaseStudioIntent.OnAppBackgrounded)
        advanceUntilIdle()
        assertTrue(journal.entries.values.single().hasUnflushedChanges)
    }

    @Test
    fun changesEveryRow_onlyForUpdateAndDeleteWithoutWhere() {
        assertTrue(changesEveryRow(" delete from ITEMS;"))
        assertTrue(changesEveryRow("UPDATE ITEMS SET NOTE = 'WHERE x'"))
        assertTrue(changesEveryRow("UPDATE \"WHERE\" SET QTY = '0'"))
        assertFalse(changesEveryRow("DELETE FROM ITEMS\nWHERE ID = '1'"))
        assertFalse(changesEveryRow("SELECT * FROM ITEMS"))
        assertFalse(changesEveryRow("INSERT INTO ITEMS VALUES ('1')"))
        assertFalse(changesEveryRow(""))
    }

    @Test
    fun sqlTemplates_runOnTheColumnsOfTheirOwnTable() {
        val table = OdbTableData(
            name = "Order list",
            columns = listOf(OdbColumnSpec("No", isPrimaryKey = true), OdbColumnSpec("Ship to")),
            rows = listOf(listOf("1", "Seoul"), listOf("2", "")),
        )
        val results = sqlTemplatesFor(table).associate { (label, sql) -> label to OdbSqlEngine.execute(listOf(table), sql) }

        results.forEach { (label, result) -> assertFalse("$label: ${result.second.message}", result.second.isError) }
        assertEquals(listOf(listOf("1", "Seoul")), results.getValue("WHERE").second.rows)
        assertEquals(listOf("2", "1"), results.getValue("ORDER BY").second.rows.map { it.first() })
        assertEquals(3, results.getValue("INSERT").first.single().rows.size)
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
        val dmlQuery = OdbSavedQuery("WipeAll", "DELETE FROM ITEMS WHERE ID = '1'")
        val selectQuery = OdbSavedQuery("AllItems", "SELECT * FROM ITEMS")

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

    /** Another app saves the same `.odb` after the studio read it. */
    private suspend fun changeOutsideTheStudio(odbUri: DocumentUri) {
        val document = repoFor.openDatabase(odbUri).getOrThrow()
        val items = document.tables.first { it.name == "ITEMS" }
        val changed = items.copy(rows = items.rows + listOf(listOf("77", "External", "Other", "1", "1")))
        repoFor.saveDatabase(document.copy(tables = listOf(changed))).getOrThrow()
        File(URI(odbUri.raw)).setLastModified(document.originModifiedMillis + 60_000L)
    }

    private suspend fun storedItemNames(odbUri: DocumentUri): List<String> =
        repoFor.openDatabase(odbUri).getOrThrow().tables.first { it.name == "ITEMS" }.rows.map { it[1] }

    @Test
    fun save_ofADatabaseChangedElsewhere_asksInsteadOfOverwriting() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("Conflict")
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Mine", "Accessory", "3", "9000")))
        changeOutsideTheStudio(odbUri)

        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.SaveAndClose)
            advanceUntilIdle()
            val refused = vm.uiState.value as BaseStudioUiState.Loaded
            assertEquals(BaseOriginConflict(closeAfterSave = true), refused.originConflict)
            assertFalse(refused.isSaving)
            assertTrue(refused.hasUnsavedChanges)
            assertTrue("External" in storedItemNames(odbUri))
            expectNoEvents()

            // Cancel keeps both versions; the next save asks again.
            vm.onIntent(BaseStudioIntent.DismissOriginConflict)
            vm.onIntent(BaseStudioIntent.SaveDatabase)
            advanceUntilIdle()
            assertEquals(BaseOriginConflict(closeAfterSave = false), (vm.uiState.value as BaseStudioUiState.Loaded).originConflict)

            vm.onIntent(BaseStudioIntent.OverwriteChangedOrigin)
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowSavedNotice, awaitItem())
            assertTrue("Mine" in storedItemNames(odbUri))
            assertFalse("External" in storedItemNames(odbUri))

            // The overwritten version is the new baseline.
            vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("10", "Again", "Accessory", "1", "1")))
            vm.onIntent(BaseStudioIntent.SaveDatabase)
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowSavedNotice, awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun reloadingAChangedOrigin_dropsTheEditsOnlyWhenTheOriginCouldBeRead() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("ConflictReload")
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Mine", "Accessory", "3", "9000")))
        changeOutsideTheStudio(odbUri)
        vm.onIntent(BaseStudioIntent.SaveDatabase)
        advanceUntilIdle()

        val originFile = File(URI(odbUri.raw))
        val parked = File(originFile.parentFile, "parked.odb")
        assertTrue(originFile.renameTo(parked))
        vm.onIntent(BaseStudioIntent.ReloadChangedOrigin)
        advanceUntilIdle()
        val kept = vm.uiState.value as BaseStudioUiState.Loaded
        assertTrue(kept.hasUnsavedChanges)
        assertTrue(kept.activeTable!!.rows.any { it[1] == "Mine" })

        assertTrue(parked.renameTo(originFile))
        vm.onIntent(BaseStudioIntent.SaveDatabase)
        advanceUntilIdle()
        vm.onIntent(BaseStudioIntent.ReloadChangedOrigin)
        advanceUntilIdle()
        val reloaded = vm.uiState.value as BaseStudioUiState.Loaded
        assertFalse(reloaded.hasUnsavedChanges)
        assertEquals(storedItemNames(odbUri), reloaded.activeTable!!.rows.map { it[1] })

        // The dropped edits do not come back as a recovery, and saving works again.
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("11", "Later", "Accessory", "1", "1")))
        vm.onIntent(BaseStudioIntent.SaveDatabase)
        advanceUntilIdle()
        assertEquals(null, (vm.uiState.value as BaseStudioUiState.Loaded).originConflict)
        assertEquals(listOf("External", "Later"), storedItemNames(odbUri).takeLast(2))
    }

    @Test
    fun recoveredEdits_ofADatabaseChangedMeanwhile_alsoAskBeforeOverwriting() = runTest(testDispatcher) {
        val (vm, odbUri) = loadedStudio("ConflictRecovery")
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Mine", "Accessory", "3", "9000")))
        vm.onIntent(BaseStudioIntent.OnAppBackgrounded)
        advanceUntilIdle()
        changeOutsideTheStudio(odbUri)

        val recoveredVm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        recoveredVm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        recoveredVm.onIntent(BaseStudioIntent.SaveDatabase)
        advanceUntilIdle()

        assertEquals(
            BaseOriginConflict(closeAfterSave = false),
            (recoveredVm.uiState.value as BaseStudioUiState.Loaded).originConflict,
        )
        assertTrue("External" in storedItemNames(odbUri))
    }

    @Test
    fun undoAndRedo_stepThroughEveryKindOfEdit_andKnowWhatIsSaved() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("Undo")
        fun loaded() = vm.uiState.value as BaseStudioUiState.Loaded
        fun names() = loaded().document.tables.first { it.name == "ITEMS" }.rows.map { it[1] }
        val original = names()
        assertFalse(loaded().canUndo)

        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "Added", "", "", "")))
        vm.onIntent(BaseStudioIntent.CreateTable("ORDERS", listOf("ID")))
        vm.onIntent(BaseStudioIntent.UpdateSqlDraft("DELETE FROM ITEMS WHERE NAME = 'Added'"))
        vm.onIntent(BaseStudioIntent.RunSqlQuery)
        advanceUntilIdle()
        assertEquals(original, names())

        // Text typed into the form is a step as well, and undoing takes it back first.
        vm.onIntent(BaseStudioIntent.UpdateFormField("ITEMS", recordIndex = 0, columnIndex = 1, value = "Typed"))
        vm.onIntent(BaseStudioIntent.Undo)
        assertEquals(null, loaded().formFieldDraft)
        assertEquals(original, names())
        vm.onIntent(BaseStudioIntent.Redo)
        assertEquals("Typed", names().first())
        vm.onIntent(BaseStudioIntent.Undo)

        vm.onIntent(BaseStudioIntent.Undo)
        assertEquals(original + "Added", names())
        assertEquals("ITEMS", loaded().selectedTableName)
        vm.onIntent(BaseStudioIntent.Undo)
        assertFalse(loaded().document.tables.any { it.name == "ORDERS" })
        vm.onIntent(BaseStudioIntent.Undo)
        assertFalse(loaded().canUndo)
        assertFalse(loaded().hasUnsavedChanges)

        vm.onIntent(BaseStudioIntent.Redo)
        assertTrue(loaded().hasUnsavedChanges)
        vm.onIntent(BaseStudioIntent.SaveDatabase)
        advanceUntilIdle()
        assertFalse(loaded().hasUnsavedChanges)
        // The file now holds the added row: going back behind it is a change, returning to it is none.
        vm.onIntent(BaseStudioIntent.Undo)
        assertTrue(loaded().hasUnsavedChanges)
        vm.onIntent(BaseStudioIntent.Redo)
        assertFalse(loaded().hasUnsavedChanges)

        // A new edit ends what could be redone.
        vm.onIntent(BaseStudioIntent.Undo)
        vm.onIntent(BaseStudioIntent.DeleteTableRow("ITEMS", 0))
        assertFalse(loaded().canRedo)
    }

    @Test
    fun csv_isExportedAndImportedUnchanged_andImportingCanBeUndone() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("Csv")
        fun loaded() = vm.uiState.value as BaseStudioUiState.Loaded
        vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("9", "=1+1", "가, \"나\"\n다", "-5", "'=x")))
        val exported = loaded().activeTable!!
        val file = File(tempFolder.root, "goods.csv")
        val uri = DocumentUri(file.toURI().toString())

        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.ExportCsv("ITEMS", uri))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_csv_exported_guarded, "2"), awaitItem())
            assertTrue("'=1+1" in file.readText())

            vm.onIntent(BaseStudioIntent.ReadCsv(uri))
            advanceUntilIdle()
            assertEquals("goods", loaded().csvImport!!.name)
            vm.onIntent(BaseStudioIntent.ConfirmCsvImport(CsvImportTarget.NewTable("goods"), hasHeader = true))
            assertEquals(
                BaseStudioSideEffect.ShowMessage(R.string.base_csv_imported, exported.rows.size.toString()),
                awaitItem(),
            )
            assertEquals("goods", loaded().activeTable!!.name)
            assertEquals(exported.rows, loaded().activeTable!!.rows)
            assertEquals(exported.columns.map { it.name }, loaded().activeTable!!.columns.map { it.name })
            assertEquals(null, loaded().csvImport)

            vm.onIntent(BaseStudioIntent.Undo)
            assertFalse(loaded().document.tables.any { it.name == "goods" })

            file.writeText("")
            vm.onIntent(BaseStudioIntent.ReadCsv(uri))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_csv_empty), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun csvAddedToATable_isRefusedWhenItRepeatsAPrimaryKey() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("CsvKeys")
        fun loaded() = vm.uiState.value as BaseStudioUiState.Loaded
        val before = loaded().document.tables.first { it.name == "ITEMS" }
        val file = File(tempFolder.root, "more.csv").apply { writeText("ID\n77\n1\n") }
        vm.sideEffects.test {
            vm.onIntent(BaseStudioIntent.ReadCsv(DocumentUri(file.toURI().toString())))
            advanceUntilIdle()
            vm.onIntent(BaseStudioIntent.ConfirmCsvImport(CsvImportTarget.ExistingTable("ITEMS"), hasHeader = true))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk), awaitItem())
            assertEquals(before, loaded().document.tables.first { it.name == "ITEMS" })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun duplicatePrimaryKey_duplicateColumn_andSaveAs_workAsExpected() = runTest(testDispatcher) {
        val (vm, _) = loadedStudio("Constraints")
        fun loaded() = vm.uiState.value as BaseStudioUiState.Loaded
        val initialRowCount = loaded().activeTable!!.rows.size

        vm.sideEffects.test {
            // Duplicate PK "1" already exists in starter ITEMS table (#57).
            vm.onIntent(BaseStudioIntent.AddTableRow("ITEMS", listOf("1", "Collision", "Cat", "1", "100")))
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_pk), awaitItem())
            assertEquals(initialRowCount, loaded().activeTable!!.rows.size)

            // Duplicate column name in CreateTable is rejected instead of silently dropped (#57).
            vm.onIntent(BaseStudioIntent.CreateTable("NEW_TBL", listOf("ID", "Name", "name")))
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_error_duplicate_column, "name"), awaitItem())
            assertFalse(loaded().document.tables.any { it.name == "NEW_TBL" })

            // SaveDatabaseAs writes a new copy (#40).
            val saveAsFile = File(tempFolder.root, "saved_as.odb")
            vm.onIntent(BaseStudioIntent.SaveDatabaseAs(DocumentUri(saveAsFile.toURI().toString())))
            advanceUntilIdle()
            assertEquals(BaseStudioSideEffect.ShowMessage(R.string.base_saved_as_notice), awaitItem())
            assertTrue(saveAsFile.isFile && saveAsFile.length() > 0L)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private lateinit var repoFor: OdbDatabaseRepository
    private lateinit var storeFor: OdbWorkingCopyStore

    private suspend fun kotlinx.coroutines.test.TestScope.loadedStudio(
        title: String,
        journalDao: SessionJournalDao = InMemorySessionJournalDao(),
    ): Pair<BaseStudioViewModel, DocumentUri> {
        val workDir = tempFolder.newFolder("base_$title", "working_sessions")
        val connector = FileOriginConnector(workDir)
        val odbUri = SampleDocumentCreator(connector, testDispatcher).createNewDocument(DocumentFamily.BASE, title).getOrThrow()
        repoFor = OdbDatabaseRepository(connector, testDispatcher)
        storeFor = OdbWorkingCopyStore(connector, InMemoryRecentDocumentDao(), journalDao, testDispatcher)
        val vm = BaseStudioViewModel(repoFor, storeFor, testDispatcher)
        vm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        return vm to odbUri
    }
}
