package com.libreproject.feature.basestudio

import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OdbDatabaseRepository
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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
        val odbUri = creator.createNewDocument(DocumentFamily.BASE, "Warehouse").getOrThrow()

        val vm = BaseStudioViewModel(repo)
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

    private lateinit var repoFor: OdbDatabaseRepository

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
        val vm = BaseStudioViewModel(repoFor)
        vm.onIntent(BaseStudioIntent.Load(odbUri))
        advanceUntilIdle()
        return vm to odbUri
    }
}
