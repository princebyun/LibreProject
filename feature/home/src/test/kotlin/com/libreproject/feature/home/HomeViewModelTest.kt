package com.libreproject.feature.home

import androidx.datastore.core.DataStore
import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavSyncScheduler
import com.libreproject.core.data.WebDavUploadQueue
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.WebDavAccount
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
            advanceUntilIdle()
            val latest = expectMostRecentItem()
            assertEquals(2, latest.recentDocuments.size)

            viewModel.onIntent(HomeIntent.SelectFamilyFilter(DocumentFamily.CALC))
            advanceUntilIdle()
            val calcOnly = expectMostRecentItem()
            assertEquals(1, calcOnly.recentDocuments.size)
            assertEquals("Budget.ods", calcOnly.recentDocuments[0].displayName)

            viewModel.onIntent(HomeIntent.UpdateSearchQuery("nonexistent"))
            advanceUntilIdle()
            assertEquals(0, expectMostRecentItem().recentDocuments.size)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createNewDocument_createsArchiveAndEmitsNavigationSideEffect() = runTest {
        val viewModel = buildViewModel(FakeRecentDao(emptyList()))

        viewModel.sideEffects.test {
            // Default preference is MS Office Open XML (.pptx for Impress).
            viewModel.onIntent(HomeIntent.CreateNewDocument(DocumentFamily.IMPRESS))
            advanceUntilIdle()

            val effect = awaitItem()
            assertTrue(effect is HomeSideEffect.NavigateToDocument)
            val nav = effect as HomeSideEffect.NavigateToDocument
            assertEquals(DocumentFamily.IMPRESS, nav.family)
            assertTrue("Expected .pptx by default, was ${nav.uri.raw}", nav.uri.raw.endsWith(".pptx"))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun formatPreferenceAndExplicitCreation_switchBetweenMsOfficeAndOdfAndSupportSafUri() = runTest(testDispatcher) {
        val viewModel = buildViewModel(FakeRecentDao(emptyList()))
        advanceUntilIdle()

        viewModel.uiState.test {
            assertEquals(DocumentFormatPreference.OFFICE_OPEN_XML, expectMostRecentItem().defaultFormatPreference)

            viewModel.onIntent(HomeIntent.SetDefaultFormatPreference(DocumentFormatPreference.OPEN_DOCUMENT))
            advanceUntilIdle()
            assertEquals(DocumentFormatPreference.OPEN_DOCUMENT, expectMostRecentItem().defaultFormatPreference)

            viewModel.sideEffects.test {
                viewModel.onIntent(HomeIntent.CreateNewDocument(DocumentFamily.CALC))
                advanceUntilIdle()
                val odsNav = awaitItem() as HomeSideEffect.NavigateToDocument
                assertTrue("Expected .ods under OPEN_DOCUMENT, was ${odsNav.uri.raw}", odsNav.uri.raw.endsWith(".ods"))

                // Explicit format + custom title overrides default preference cleanly.
                viewModel.onIntent(
                    HomeIntent.CreateNewDocument(
                        family = DocumentFamily.WRITER,
                        format = ExportFormat.DOCX,
                        titleBase = "MeetingNotes",
                    ),
                )
                advanceUntilIdle()
                val docxNav = awaitItem() as HomeSideEffect.NavigateToDocument
                assertTrue(docxNav.uri.raw.endsWith("MeetingNotes.docx"))

                val safTarget = tempFolder.newFile("DirectSave.xlsx")
                val safUri = DocumentUri(safTarget.toURI().toString())
                viewModel.onIntent(
                    HomeIntent.CreateNewDocumentAtUri(
                        family = DocumentFamily.CALC,
                        targetUri = safUri,
                        format = ExportFormat.XLSX,
                    ),
                )
                advanceUntilIdle()
                val safNav = awaitItem() as HomeSideEffect.NavigateToDocument
                assertEquals(safUri, safNav.uri)
                assertEquals(DocumentFamily.CALC, safNav.family)
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun createFromTemplateAndWebDavAccountManagement_workEndToEnd() = runTest(testDispatcher) {
        val viewModel = buildViewModel(FakeRecentDao(emptyList()))
        advanceUntilIdle()

        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.AddWebDavAccount("Work Cloud", "https://dav.example.com", "kim", "/Docs"))
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertEquals(3, state.templates.size)
            assertEquals(1, state.webDavAccounts.size)
            assertEquals("Work Cloud", state.webDavAccounts[0].displayName)

            val calcTemplate = state.templates.first { it.family == DocumentFamily.CALC }
            viewModel.sideEffects.test {
                viewModel.onIntent(HomeIntent.CreateFromTemplate(calcTemplate))
                advanceUntilIdle()
                val nav = awaitItem() as HomeSideEffect.NavigateToDocument
                assertEquals(DocumentFamily.CALC, nav.family)
                assertTrue(nav.uri.raw.endsWith(".ods"))
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun webDavSecrets_areKeptInTheCredentialStoreAndSyncOnlyPromisesWhatItCanDo() = runTest(testDispatcher) {
        val localDoc = tempFolder.newFile("budget.ods").apply { writeText("cells") }
        val recents = FakeRecentDao(
            listOf(
                RecentDocumentEntity(
                    uriRaw = "content://com.android.providers/document/42",
                    displayName = "picked.odt",
                    mimeType = "application/vnd.oasis.opendocument.text",
                    familyName = DocumentFamily.WRITER.name,
                    lastOpenedEpochMillis = 2_000L,
                    fileSizeBytes = 10L,
                ),
            ),
        )
        val credentials = InMemoryCredentialStore()
        val uploads = RecordingUploadQueue()
        val viewModel = buildViewModel(recents, credentials, uploads)
        advanceUntilIdle()

        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.AddWebDavAccount("Team", "https://dav.example.com", "kim", "/Docs", secret = "app-token-1"))
            advanceUntilIdle()
            val added = expectMostRecentItem()
            val account = added.webDavAccounts.single()
            assertEquals("app-token-1", credentials.secrets[account.id])
            assertEquals(setOf(account.id), added.webDavAccountsWithSecret)

            viewModel.sideEffects.test {
                // Only a SAF (content://) document: nothing the worker can read, so no "scheduled".
                viewModel.onIntent(HomeIntent.TriggerWebDavSync(account))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.WebDavNothingToSync(account), awaitItem())
                assertTrue(uploads.requests.isEmpty())

                recents.upsert(
                    RecentDocumentEntity(
                        uriRaw = localDoc.toURI().toString(),
                        displayName = "budget.ods",
                        mimeType = "application/vnd.oasis.opendocument.spreadsheet",
                        familyName = DocumentFamily.CALC.name,
                        lastOpenedEpochMillis = 1_000L,
                        fileSizeBytes = localDoc.length(),
                    ),
                )
                viewModel.onIntent(HomeIntent.TriggerWebDavSync(account))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.WebDavSyncScheduled(account), awaitItem())
                val (queuedAccount, queuedPath, queuedUrl) = uploads.requests.single()
                assertEquals(account.id, queuedAccount.id)
                assertEquals(localDoc.absolutePath, queuedPath)
                assertEquals("https://dav.example.com/Docs/budget.ods", queuedUrl)
                cancelAndIgnoreRemainingEvents()
            }

            viewModel.onIntent(HomeIntent.SetWebDavSecret(account.id, "rotated"))
            advanceUntilIdle()
            assertEquals("rotated", credentials.secrets[account.id])

            viewModel.onIntent(HomeIntent.RemoveWebDavAccount(account.id))
            advanceUntilIdle()
            assertTrue(credentials.secrets.isEmpty())
            assertTrue(expectMostRecentItem().webDavAccountsWithSecret.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun removeRecent_releasesSafPersistablePermission() = runTest(testDispatcher) {
        val safUri = DocumentUri("content://com.android.externalstorage.documents/document/primary:Report.odt")
        val releasedUris = mutableListOf<DocumentUri>()
        val recentDao = FakeRecentDao(
            listOf(
                RecentDocumentEntity(
                    uriRaw = safUri.raw,
                    displayName = "Report.odt",
                    mimeType = "application/vnd.oasis.opendocument.text",
                    familyName = DocumentFamily.WRITER.name,
                    lastOpenedEpochMillis = 100L,
                    fileSizeBytes = 1024L,
                ),
            ),
        )
        val viewModel = buildViewModel(recentDao, releasedUris = releasedUris)
        viewModel.onIntent(HomeIntent.RemoveRecent(safUri))
        advanceUntilIdle()

        assertEquals(listOf(safUri), releasedUris)
    }

    @Test
    fun webDavKeystoreFailure_emitsErrorSideEffectWithoutCrashing() = runTest(testDispatcher) {
        val failingCredentials = object : WebDavCredentialStore {
            override suspend fun save(accountId: String, secret: String): Unit =
                throw java.security.GeneralSecurityException("Keystore unavailable")
            override suspend fun load(accountId: String): String? = null
            override suspend fun remove(accountId: String) = Unit
            override suspend fun accountsWithSecret(): Set<String> = emptySet()
        }
        val viewModel = buildViewModel(FakeRecentDao(emptyList()), credentials = failingCredentials)

        viewModel.sideEffects.test {
            viewModel.onIntent(
                HomeIntent.AddWebDavAccount(
                    displayName = "Broken Keystore",
                    serverBaseUrl = "https://dav.example.com",
                    username = "alice",
                    remoteRootPath = "/Docs",
                    secret = "secret-token",
                ),
            )
            advanceUntilIdle()
            val err = awaitItem()
            assertTrue(err is HomeSideEffect.ShowErrorMessage)
            assertTrue((err as HomeSideEffect.ShowErrorMessage).detail.contains("Keystore unavailable"))

            viewModel.onIntent(HomeIntent.SetWebDavSecret("acc-1", "new-secret"))
            advanceUntilIdle()
            val err2 = awaitItem()
            assertTrue(err2 is HomeSideEffect.ShowErrorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun vaultFailureAtStartup_becomesAnErrorMessageInsteadOfCrashing() = runTest(testDispatcher) {
        // A plain file where the template folder belongs: seeding the built-in templates throws on init.
        val viewModel = buildViewModel(FakeRecentDao(emptyList()), prepareStorage = { File(it, "templates_vault").writeText("x") })
        viewModel.sideEffects.test {
            advanceUntilIdle()
            assertTrue(awaitItem() is HomeSideEffect.ShowErrorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class InMemoryCredentialStore : WebDavCredentialStore {
        val secrets = linkedMapOf<String, String>()
        override suspend fun save(accountId: String, secret: String) {
            secrets[accountId] = secret
        }
        override suspend fun load(accountId: String): String? = secrets[accountId]
        override suspend fun remove(accountId: String) {
            secrets.remove(accountId)
        }
        override suspend fun accountsWithSecret(): Set<String> = secrets.keys.toSet()
    }

    private class RecordingUploadQueue : WebDavUploadQueue {
        val requests = mutableListOf<Triple<WebDavAccount, String, String>>()
        override fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String) {
            requests += Triple(account, localFilePath, remoteUrl)
        }
    }

    private fun buildViewModel(
        recentDao: RecentDocumentDao,
        credentials: WebDavCredentialStore = InMemoryCredentialStore(),
        uploads: WebDavUploadQueue = RecordingUploadQueue(),
        releasedUris: MutableList<DocumentUri> = mutableListOf(),
        prepareStorage: (appFilesDir: File) -> Unit = {},
    ): HomeViewModel {
        val root = tempFolder.newFolder("home_work_${System.nanoTime()}", "working_sessions")
        prepareStorage(root.parentFile)
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = root
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.failure(UnsupportedOperationException())
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = Result.failure(UnsupportedOperationException())
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = Result.success(Unit)
            override fun releasePersistableUriPermission(uri: DocumentUri) {
                releasedUris += uri
            }
        }
        val journalDao = object : SessionJournalDao {
            override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? = null
            override fun observePendingRecoveryUris(): Flow<List<String>> = MutableStateFlow(emptyList())
            override suspend fun findRecoverableSessionIds(): List<String> = emptyList()
            override suspend fun upsert(entity: SessionJournalEntity) = Unit
            override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) = Unit
            override suspend fun updateOriginBaseline(sessionId: String, originModifiedMillis: Long) = Unit
            override suspend fun delete(sessionId: String) = Unit
        }
        val recentStore = RecentDocumentsStore(recentDao, journalDao, connector, testDispatcher)
        val creator = SampleDocumentCreator(connector, testDispatcher)
        val prefsStore = UserPreferencesStore(InMemoryPrefsDataStore())
        val vault = TemplateAndFontVault(connector, prefsStore, testDispatcher)
        val syncScheduler = WebDavSyncScheduler(recentStore, uploads, testDispatcher)
        return HomeViewModel(recentStore, creator, vault, prefsStore, credentials, syncScheduler)
    }

    private class InMemoryPrefsDataStore : DataStore<UserPreferences> {
        private val flow = MutableStateFlow(UserPreferences())
        override val data: Flow<UserPreferences> = flow
        override suspend fun updateData(transform: suspend (t: UserPreferences) -> UserPreferences): UserPreferences {
            val next = transform(flow.value)
            flow.value = next
            return next
        }
    }

    private class FakeRecentDao(initial: List<RecentDocumentEntity>) : RecentDocumentDao {
        private val flow = MutableStateFlow(initial)
        override fun observeAll(): Flow<List<RecentDocumentEntity>> = flow
        override suspend fun upsert(entity: RecentDocumentEntity) { flow.value = flow.value + entity }
        override suspend fun setPinned(uriRaw: String, pinned: Boolean) {
            flow.value = flow.value.map { if (it.uriRaw == uriRaw) it.copy(isPinned = pinned) else it }
        }
        override suspend fun updateFileSize(uriRaw: String, fileSizeBytes: Long) {
            flow.value = flow.value.map { if (it.uriRaw == uriRaw) it.copy(fileSizeBytes = fileSizeBytes) else it }
        }
        override suspend fun deleteByUri(uriRaw: String) {
            flow.value = flow.value.filterNot { it.uriRaw == uriRaw }
        }
    }
}
