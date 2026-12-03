package com.libreproject.feature.home

import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HomeViewModelTest {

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
    fun searchAndFamilyFilter_filtersRecentDocumentsReactively() = runTest {
        val recentDao = FakeRecentDao(
            listOf(
                RecentDocumentEntity("file:///a.odt", "Alpha.odt", "application/odt", DocumentFamily.WRITER.name, 200L, 1024L),
                RecentDocumentEntity("file:///b.ods", "Budget.ods", "application/ods", DocumentFamily.CALC.name, 100L, 2048L),
            ),
        )
        val viewModel = buildViewModel(recentDao)

        viewModel.uiState.test {
            assertEquals(0, awaitItem().recentDocuments.size)
            val initial = awaitItem()
            assertEquals(2, initial.recentDocuments.size)

            viewModel.onIntent(HomeIntent.SelectFamilyFilter(DocumentFamily.CALC))
            val calcOnly = awaitItem()
            assertEquals(1, calcOnly.recentDocuments.size)
            assertEquals("Budget.ods", calcOnly.recentDocuments[0].displayName)

            viewModel.onIntent(HomeIntent.UpdateSearchQuery("nonexistent"))
            assertEquals(0, awaitItem().recentDocuments.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createNewDocument_createsArchiveAndEmitsNavigationSideEffect() = runTest {
        val viewModel = buildViewModel(FakeRecentDao(emptyList()))

        viewModel.sideEffects.test {
            viewModel.onIntent(HomeIntent.CreateNewDocument(DocumentFamily.IMPRESS))
            advanceUntilIdle()

            val effect = awaitItem()
            assertTrue(effect is HomeSideEffect.NavigateToDocument)
            val nav = effect as HomeSideEffect.NavigateToDocument
            assertEquals(DocumentFamily.IMPRESS, nav.family)
            assertTrue(nav.uri.raw.endsWith(".odp"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun buildViewModel(recentDao: RecentDocumentDao): HomeViewModel {
        val root = tempFolder.newFolder("home_work_${System.nanoTime()}", "working_sessions")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = root
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.failure(UnsupportedOperationException())
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = Result.failure(UnsupportedOperationException())
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = Result.success(Unit)
        }
        val journalDao = object : SessionJournalDao {
            override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? = null
            override fun observePendingRecoveryUris(): Flow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun upsert(entity: SessionJournalEntity) = Unit
            override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) = Unit
            override suspend fun delete(sessionId: String) = Unit
        }
        val recentStore = RecentDocumentsStore(recentDao, journalDao, testDispatcher)
        val creator = SampleDocumentCreator(connector, testDispatcher)
        return HomeViewModel(recentStore, creator)
    }

    private class FakeRecentDao(initial: List<RecentDocumentEntity>) : RecentDocumentDao {
        private val flow = MutableStateFlow(initial)
        override fun observeAll(): Flow<List<RecentDocumentEntity>> = flow
        override suspend fun upsert(entity: RecentDocumentEntity) { flow.value = flow.value + entity }
        override suspend fun setPinned(uriRaw: String, pinned: Boolean) {
            flow.value = flow.value.map { if (it.uriRaw == uriRaw) it.copy(isPinned = pinned) else it }
        }
        override suspend fun deleteByUri(uriRaw: String) {
            flow.value = flow.value.filterNot { it.uriRaw == uriRaw }
        }
    }
}
