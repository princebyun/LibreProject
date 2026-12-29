package com.libreproject.feature.home

import app.cash.turbine.test
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.DocumentSecurityInspector
import com.libreproject.core.data.KeptDocumentsStore
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.data.RecentDocumentsStore
import com.libreproject.core.data.SampleDocumentCreator
import com.libreproject.core.data.ShareOutbox
import com.libreproject.core.data.StorageMaintenanceStore
import com.libreproject.core.data.TemplateAndFontVault
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavDocuments
import com.libreproject.core.data.WebDavHttpException
import com.libreproject.core.data.WebDavSyncScheduler
import com.libreproject.core.data.WebDavUploadFailure
import com.libreproject.core.data.WebDavUploadQueue
import com.libreproject.core.data.WebDavUploadStatus
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.data.testing.InMemoryDataStore
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.data.testing.InMemoryWebDavCredentialStore
import com.libreproject.core.data.testing.InMemoryWebDavServer
import com.libreproject.core.data.testing.MainDispatcherRule
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HomeViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val testDispatcher = mainDispatcherRule.dispatcher

    @Test
    fun searchAndFamilyFilter_filtersRecentDocumentsReactively() = runTest {
        val recentDao = InMemoryRecentDocumentDao(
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
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())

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
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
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
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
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
        val recents = InMemoryRecentDocumentDao(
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
        val credentials = InMemoryWebDavCredentialStore()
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
                assertEquals(HomeSideEffect.WebDavSyncScheduled(account, "budget.ods"), awaitItem())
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
    fun webDavSync_uploadsTheDocumentOpenedLast_notThePinnedOne() = runTest(testDispatcher) {
        fun document(name: String, openedAt: Long, pinned: Boolean) = RecentDocumentEntity(
            uriRaw = tempFolder.newFile(name).toURI().toString(),
            displayName = name,
            mimeType = "application/vnd.oasis.opendocument.text",
            familyName = DocumentFamily.WRITER.name,
            lastOpenedEpochMillis = openedAt,
            fileSizeBytes = 1L,
            isPinned = pinned,
        )
        val uploads = RecordingUploadQueue()
        val recents = InMemoryRecentDocumentDao(
            listOf(document("pinned.odt", 1L, pinned = true), document("older.odt", 2L, pinned = false), document("latest.odt", 3L, pinned = false)),
        )
        val viewModel = buildViewModel(recents, uploads = uploads)
        val account = WebDavAccount("acc", "Team", "https://dav.example.com", "kim")
        viewModel.sideEffects.test {
            viewModel.onIntent(HomeIntent.TriggerWebDavSync(account))
            advanceUntilIdle()
            assertEquals(HomeSideEffect.WebDavSyncScheduled(account, "latest.odt"), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(uploads.requests.single().third.endsWith("/latest.odt"))

        viewModel.uiState.test {
            val failed = WebDavUploadStatus.Failed(5L, WebDavUploadFailure.AUTHENTICATION, httpStatus = 401)
            uploads.status.value = mapOf("acc" to failed)
            advanceUntilIdle()
            assertEquals(failed, expectMostRecentItem().webDavUploads["acc"])
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun webDavAccounts_needAnHttpsAddressWithAHost() = runTest(testDispatcher) {
        assertTrue(isWebDavServerUrl(" https://cloud.example.com/remote.php/dav/files/kim "))
        assertTrue(isWebDavServerUrl("HTTPS://192.168.0.5:8443"))
        for (refused in listOf("", "https://", "http", "http://cloud.example.com", "https:///dav", "ftp://cloud.example.com", "cloud.example.com")) {
            assertFalse(refused, isWebDavServerUrl(refused))
        }
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.AddWebDavAccount("Plain", "http://dav.example.com", "kim", "/Docs"))
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().webDavAccounts.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun databaseErrors_becomeMessagesInsteadOfCrashing() = runTest(testDispatcher) {
        val broken = object : RecentDocumentDao by InMemoryRecentDocumentDao() {
            override suspend fun setPinned(uriRaw: String, pinned: Boolean) = error("disk I/O error")
            override suspend fun deleteByUri(uriRaw: String) = error("disk I/O error")
        }
        val viewModel = buildViewModel(broken)
        viewModel.sideEffects.test {
            viewModel.onIntent(HomeIntent.TogglePin(DocumentUri("content://a"), pinned = true))
            viewModel.onIntent(HomeIntent.RemoveRecent(DocumentUri("content://a")))
            assertTrue(awaitItem() is HomeSideEffect.RecentRemoved)
            viewModel.onIntent(HomeIntent.ConfirmRemoveRecent(DocumentUri("content://a")))
            advanceUntilIdle()
            repeat(2) { assertEquals(HomeSideEffect.ShowErrorMessage(HomeFailure.UNKNOWN), awaitItem()) }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun repeatedTapsOnATemplate_createOneDocument() = runTest(testDispatcher) {
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
        viewModel.uiState.test {
            advanceUntilIdle()
            val template = expectMostRecentItem().templates.first()
            viewModel.sideEffects.test {
                repeat(3) { viewModel.onIntent(HomeIntent.CreateFromTemplate(template)) }
                advanceUntilIdle()
                assertTrue(awaitItem() is HomeSideEffect.NavigateToDocument)
                expectNoEvents()
                // Not stuck: the next tap works again.
                viewModel.onIntent(HomeIntent.CreateFromTemplate(template))
                advanceUntilIdle()
                assertTrue(awaitItem() is HomeSideEffect.NavigateToDocument)
                cancelAndIgnoreRemainingEvents()
            }
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun removeRecent_releasesSafPersistablePermission() = runTest(testDispatcher) {
        val safUri = DocumentUri("content://com.android.externalstorage.documents/document/primary:Report.odt")
        val releasedUris = mutableListOf<DocumentUri>()
        val recentDao = InMemoryRecentDocumentDao(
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
        viewModel.onIntent(HomeIntent.ConfirmRemoveRecent(safUri))
        advanceUntilIdle()

        assertEquals(listOf(safUri), releasedUris)
    }

    @Test
    fun documentsStoredInTheApp_areListedAgainAndCanBeDeletedOrMoved() = runTest(testDispatcher) {
        lateinit var docs: File
        val recentDao = InMemoryRecentDocumentDao()
        val viewModel = buildViewModel(recentDao, prepareStorage = { filesDir ->
            docs = File(filesDir, "local_documents").apply { mkdirs() }
            File(docs, "새 문서.odt").writeText("a")
            File(docs, "Budget.ods").writeText("b")
        })
        viewModel.uiState.test {
            advanceUntilIdle()
            // Both were dropped from recents by an earlier version; their files had stayed behind.
            val listed = expectMostRecentItem().recentDocuments.associateBy { it.displayName }
            assertEquals(setOf("새 문서.odt", "Budget.ods"), listed.keys)
            assertTrue(listed.values.all { it.isStoredInApp })
            assertEquals(DocumentFamily.CALC, listed.getValue("Budget.ods").family)

            viewModel.sideEffects.test {
                viewModel.onIntent(HomeIntent.DeleteAppDocument(listed.getValue("새 문서.odt").uri))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.AppDocumentDeleted, awaitItem())
                viewModel.onIntent(
                    HomeIntent.MoveAppDocument(listed.getValue("Budget.ods").uri, DocumentUri("content://docs/budget")),
                )
                advanceUntilIdle()
                assertEquals(HomeSideEffect.AppDocumentMoved, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(expectMostRecentItem().recentDocuments.isEmpty())
            assertTrue(docs.listFiles().orEmpty().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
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
        val viewModel = buildViewModel(InMemoryRecentDocumentDao(), credentials = failingCredentials)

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
            assertEquals(HomeSideEffect.ShowErrorMessage(HomeFailure.CREDENTIALS), err)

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
        val viewModel = buildViewModel(InMemoryRecentDocumentDao(), prepareStorage = { File(it, "templates_vault").writeText("x") })
        viewModel.sideEffects.test {
            advanceUntilIdle()
            assertTrue(awaitItem() is HomeSideEffect.ShowErrorMessage)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun webDavFolder_opensAFileFromTheServer_andSendsItBackOnceSaved() = runTest(testDispatcher) {
        val server = InMemoryWebDavServer().apply { put("https://dav.example.com/Docs/plan.odt", "v1") }
        val recents = InMemoryRecentDocumentDao()
        val uploads = RecordingUploadQueue()
        val viewModel = buildViewModel(recents, uploads = uploads, server = server)
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.AddWebDavAccount("Team", "https://dav.example.com", "kim", "/Docs", secret = "pw"))
            viewModel.onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.CLOUD_ACCOUNTS))
            advanceUntilIdle()
            val account = expectMostRecentItem().webDavAccounts.single()

            // A folder that cannot be read says why, and can be tried again.
            server.failure = WebDavHttpException(401, "Unauthorized")
            viewModel.onIntent(HomeIntent.BrowseWebDav(account))
            advanceUntilIdle()
            val failed = expectMostRecentItem().webDavBrowser!!
            assertEquals(WebDavFailure(WebDavUploadFailure.AUTHENTICATION, 401), failed.failure)
            assertEquals(null, failed.entries)

            server.failure = null
            viewModel.onIntent(HomeIntent.ReloadWebDavFolder)
            advanceUntilIdle()
            val entry = expectMostRecentItem().webDavBrowser!!.entries!!.single()
            assertEquals("plan.odt", entry.name)

            val document = viewModel.sideEffects.let { effects ->
                var opened: HomeSideEffect.NavigateToDocument? = null
                effects.test {
                    viewModel.onIntent(HomeIntent.OpenWebDavEntry(entry))
                    advanceUntilIdle()
                    opened = awaitItem() as HomeSideEffect.NavigateToDocument
                    cancelAndIgnoreRemainingEvents()
                }
                opened!!
            }
            assertEquals(DocumentFamily.WRITER, document.family)
            val state = expectMostRecentItem()
            assertEquals(null, state.webDavBrowser)
            assertEquals(null, state.activeVaultSheet)

            // The editor lists the document, and saving it changes its row.
            val file = File(java.net.URI(document.uri.raw))
            val row = RecentDocumentEntity(document.uri.raw, file.name, "", DocumentFamily.WRITER.name, 1L, file.length())
            recents.upsert(row)
            advanceUntilIdle()
            assertTrue(uploads.requests.isEmpty())
            file.writeText("edited here")
            recents.updateFileSize(document.uri.raw, file.length())
            advanceUntilIdle()
            assertEquals("https://dav.example.com/Docs/plan.odt", uploads.requests.single().third)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun webDavFolder_goesDownAndUp_andCloses() = runTest(testDispatcher) {
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
        val account = WebDavAccount("acc", "Team", "https://dav.example.com", "kim", "/Docs")
        val sub = com.libreproject.core.data.WebDavFolderEntry("2026", "https://dav.example.com/Docs/2026", isFolder = true)
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.BrowseWebDav(account))
            viewModel.onIntent(HomeIntent.OpenWebDavEntry(sub))
            advanceUntilIdle()
            val below = expectMostRecentItem().webDavBrowser!!
            assertEquals(listOf("https://dav.example.com/Docs", sub.url), below.folders.map { it.url })
            assertTrue(below.entries!!.isEmpty())

            // Up from the first folder leads nowhere.
            repeat(2) { viewModel.onIntent(HomeIntent.WebDavFolderUp) }
            advanceUntilIdle()
            assertEquals(1, expectMostRecentItem().webDavBrowser!!.folders.size)
            viewModel.onIntent(HomeIntent.CloseWebDavBrowser)
            advanceUntilIdle()
            assertEquals(null, expectMostRecentItem().webDavBrowser)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private class RecordingUploadQueue : WebDavUploadQueue {
        val requests = mutableListOf<Triple<WebDavAccount, String, String>>()
        override fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String, restart: Boolean) {
            requests += Triple(account, localFilePath, remoteUrl)
        }

        val status = MutableStateFlow<Map<String, WebDavUploadStatus>>(emptyMap())
        override fun observeStatus() = status
    }

    @Test
    fun keptCopies_areFoundOnReturnAndCanBeDeleted() = runTest {
        lateinit var conflicts: File
        val viewModel = buildViewModel(
            InMemoryRecentDocumentDao(),
            prepareStorage = { conflicts = File(it, "working_sessions/conflicts").apply { mkdirs() } },
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().keptCopies.isEmpty())

            File(conflicts, "Plan_conflict_1700000000000.odt").writeText("mine")
            viewModel.onIntent(HomeIntent.RefreshKeptCopies)
            advanceUntilIdle()
            val copy = expectMostRecentItem().keptCopies.single()
            assertEquals("Plan.odt", copy.originalName)

            viewModel.onIntent(HomeIntent.DeleteAppDocument(copy.uri))
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().keptCopies.isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
        assertTrue(conflicts.listFiles().isNullOrEmpty())
    }

    @Test
    fun history_opensOnceItsVersionsAreRead() = runTest {
        val uri = DocumentUri("file:///a.odt")
        val viewModel = buildViewModel(InMemoryRecentDocumentDao())
        val document = RecentDocument(uri, "a.odt", "", DocumentFamily.WRITER, 0L, 0L)
        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onIntent(HomeIntent.OpenHistory(document))
            advanceUntilIdle()
            assertEquals(DocumentHistory(document, emptyList()), expectMostRecentItem().openHistory)

            viewModel.onIntent(HomeIntent.CloseHistory)
            advanceUntilIdle()
            assertEquals(null, expectMostRecentItem().openHistory)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun externalContentDocument_checksAccessAndOpensRecoveryInboxItems() = runTest(testDispatcher) {
        val journalDao = InMemorySessionJournalDao()
        lateinit var sessionsRoot: File
        val viewModel = buildViewModel(
            InMemoryRecentDocumentDao(),
            journalDao = journalDao,
            prepareStorage = { filesDir ->
                sessionsRoot = File(filesDir, "working_sessions").apply { mkdirs() }
            },
        )
        val lostUri = DocumentUri("content://com.messenger/attachments/lost.docx")
        val recoverableUri = DocumentUri("content://com.messenger/attachments/draft.odt")
        val recoveryDir = File(sessionsRoot, "rec-session-1").apply { mkdirs() }
        val recoveryFile = File(recoveryDir, "document-rec.odt").apply { writeText("unsaved edits") }
        journalDao.upsert(
            com.libreproject.core.data.db.SessionJournalEntity(
                sessionId = "rec-session-1",
                originUriRaw = recoverableUri.raw,
                workingFilePath = recoveryFile.absolutePath,
                displayName = "draft.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                state = com.libreproject.core.data.WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                originLastModifiedMillis = 100L,
                lastCheckpointMillis = 200L,
                hasUnflushedChanges = true,
            ),
        )
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.RefreshKeptCopies)
            advanceUntilIdle()
            val pending = expectMostRecentItem().pendingRecoveries.single()
            assertEquals("rec-session-1", pending.sessionId)
            assertEquals("draft.odt", pending.displayName)
            assertTrue(pending.canExportStandalone)

            viewModel.sideEffects.test {
                // Lost permission without recovery copy -> notifies and opens picker.
                viewModel.onIntent(HomeIntent.OpenDocument(lostUri, DocumentFamily.WRITER, "lost.docx", checkAccess = true))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.DocumentAccessLost("lost.docx"), awaitItem())
                assertEquals(HomeSideEffect.LaunchSystemFilePicker, awaitItem())

                // Lost permission WITH recovery copy -> navigates directly to reopen recovery copy.
                viewModel.onIntent(HomeIntent.OpenDocument(recoverableUri, DocumentFamily.WRITER, "draft.odt", checkAccess = true))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.NavigateToDocument(recoverableUri, DocumentFamily.WRITER), awaitItem())

                // Discard clears both the journal and the recovery file.
                viewModel.onIntent(HomeIntent.DiscardPendingRecovery("rec-session-1"))
                advanceUntilIdle()
                assertEquals(HomeSideEffect.PendingRecoveryDiscarded, awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertTrue(expectMostRecentItem().pendingRecoveries.isEmpty())
            assertFalse(recoveryFile.exists())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun removedRecent_comesBackWhenUndone_andGoesWhenNot() = runTest(testDispatcher) {
        val uri = DocumentUri("content://provider/a")
        val dao = InMemoryRecentDocumentDao(
            listOf(RecentDocumentEntity(uri.raw, "a.odt", "application/odt", DocumentFamily.WRITER.name, 1L, 1L)),
        )
        val viewModel = buildViewModel(dao)
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.RemoveRecent(uri, "a.odt"))
            advanceUntilIdle()
            assertTrue(expectMostRecentItem().recentDocuments.isEmpty())
            assertEquals("nothing is lost yet", 1, dao.observeAll().first().size)

            viewModel.onIntent(HomeIntent.UndoRemoveRecent(uri))
            viewModel.onIntent(HomeIntent.ConfirmRemoveRecent(uri))
            advanceUntilIdle()
            assertEquals(1, expectMostRecentItem().recentDocuments.size)

            viewModel.onIntent(HomeIntent.RemoveRecent(uri, "a.odt"))
            viewModel.onIntent(HomeIntent.ConfirmRemoveRecent(uri))
            advanceUntilIdle()
            assertTrue(dao.observeAll().first().isEmpty())
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun deletedTemplate_goesOnlyWhenTheSheetCloses() = runTest(testDispatcher) {
        lateinit var file: File
        val viewModel = buildViewModel(
            InMemoryRecentDocumentDao(),
            prepareStorage = { files ->
                file = File(File(files, "templates_vault").apply { mkdirs() }, "Mine.ott").apply { writeText("t") }
            },
        )
        advanceUntilIdle()
        viewModel.onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.TEMPLATES))
        viewModel.onIntent(HomeIntent.DeleteTemplate("Mine.ott"))
        viewModel.onIntent(HomeIntent.UndoVaultRemoval("Mine.ott"))
        viewModel.onIntent(HomeIntent.OpenVaultSheet(null))
        advanceUntilIdle()
        assertTrue("undone", file.exists())

        viewModel.onIntent(HomeIntent.DeleteTemplate("Mine.ott"))
        advanceUntilIdle()
        assertTrue("the sheet is still open", file.exists())
        viewModel.onIntent(HomeIntent.OpenVaultSheet(null))
        advanceUntilIdle()
        assertFalse(file.exists())
    }

    @Test
    fun documentInTheApp_canBeRenamed_butNotToATakenName() = runTest(testDispatcher) {
        val dao = InMemoryRecentDocumentDao()
        val viewModel = buildViewModel(dao)
        advanceUntilIdle()
        viewModel.sideEffects.test {
            viewModel.onIntent(HomeIntent.CreateNewDocument(DocumentFamily.WRITER, titleBase = "One"))
            advanceUntilIdle()
            val one = awaitItem() as HomeSideEffect.NavigateToDocument
            assertTrue("a new document opens for editing", one.isNew)
            viewModel.onIntent(HomeIntent.CreateNewDocument(DocumentFamily.WRITER, titleBase = "Two"))
            advanceUntilIdle()
            awaitItem()

            viewModel.onIntent(HomeIntent.RenameAppDocument(one.uri, "Two"))
            advanceUntilIdle()
            assertEquals(HomeSideEffect.ShowErrorMessage(HomeFailure.NAME_TAKEN), awaitItem())
            viewModel.onIntent(HomeIntent.RenameAppDocument(one.uri, "Three"))
            advanceUntilIdle()
            assertEquals(HomeSideEffect.AppDocumentRenamed("Three.docx"), awaitItem())
            assertTrue(dao.observeAll().first().any { it.displayName == "Three.docx" })
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun settings_showStorageUse_andClearOldVersions() = runTest(testDispatcher) {
        val viewModel = buildViewModel(
            InMemoryRecentDocumentDao(),
            prepareStorage = { files ->
                File(File(files, "working_sessions/versions/x").apply { mkdirs() }, "v").writeBytes(ByteArray(100))
            },
        )
        viewModel.uiState.test {
            viewModel.onIntent(HomeIntent.OpenVaultSheet(HomeVaultSheet.SETTINGS))
            advanceUntilIdle()
            assertEquals(100L, expectMostRecentItem().storage!!.versionsBytes)
            viewModel.onIntent(HomeIntent.ClearVersionHistory)
            advanceUntilIdle()
            assertEquals(0L, expectMostRecentItem().storage!!.versionsBytes)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun buildViewModel(
        recentDao: RecentDocumentDao,
        credentials: WebDavCredentialStore = InMemoryWebDavCredentialStore(),
        uploads: WebDavUploadQueue = RecordingUploadQueue(),
        server: InMemoryWebDavServer = InMemoryWebDavServer(),
        releasedUris: MutableList<DocumentUri> = mutableListOf(),
        journalDao: InMemorySessionJournalDao = InMemorySessionJournalDao(),
        prepareStorage: (appFilesDir: File) -> Unit = {},
    ): HomeViewModel {
        val root = tempFolder.newFolder("home_work_${System.nanoTime()}", "working_sessions")
        prepareStorage(root.parentFile!!)
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = root
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.failure(UnsupportedOperationException())
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = Result.failure(UnsupportedOperationException())
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = Result.success(Unit)
            override fun releasePersistableUriPermission(uri: DocumentUri) {
                releasedUris += uri
            }
        }
        val recentStore = RecentDocumentsStore(recentDao, journalDao, connector, testDispatcher)
        val creator = SampleDocumentCreator(connector, testDispatcher)
        val prefsStore = UserPreferencesStore(InMemoryDataStore(UserPreferences()))
        val vault = TemplateAndFontVault(connector, prefsStore, testDispatcher)
        val webDav = WebDavDocuments(server, credentials, connector, recentDao, journalDao, testDispatcher)
        val syncScheduler = WebDavSyncScheduler(recentStore, webDav, uploads, testDispatcher)
        val keptStore = KeptDocumentsStore(connector, recentDao, journalDao, testDispatcher)
        val outbox = ShareOutbox(connector, journalDao, DocumentSecurityInspector(testDispatcher), testDispatcher)
        val storage = StorageMaintenanceStore(connector, testDispatcher)
        return HomeViewModel(recentStore, creator, vault, prefsStore, credentials, syncScheduler, webDav, keptStore, outbox, storage)
    }
}
