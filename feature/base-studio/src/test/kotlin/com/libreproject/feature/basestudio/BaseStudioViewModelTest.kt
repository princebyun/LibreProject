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
}
