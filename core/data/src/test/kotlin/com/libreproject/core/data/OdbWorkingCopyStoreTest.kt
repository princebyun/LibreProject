package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI

@OptIn(ExperimentalCoroutinesApi::class)
class OdbWorkingCopyStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun checkpointAndRecover_survivesProcessDeathPreservesPinAndSandboxCleanerKeepsDraft() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workDir = tempFolder.newFolder("base_store", "working_sessions")
        val releasedUris = mutableListOf<DocumentUri>()
        val connector = testConnector(workDir, releasedUris)
        val recentDao = FakeRecentDao()
        val journalDao = FakeJournalDao()

        val odbUri = SampleDocumentCreator(connector, dispatcher)
            .createNewDocument(DocumentFamily.BASE, "Inventory").getOrThrow()
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val store = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher)

        // Pre-pin the document in recents so we verify reopening Base never clears isPinned.
        recentDao.upsert(
            RecentDocumentEntity(
                uriRaw = odbUri.raw,
                displayName = "Inventory.odb",
                mimeType = OdbDatabaseRepository.ODB_MIME_TYPE,
                familyName = DocumentFamily.BASE.name,
                lastOpenedEpochMillis = 1L,
                fileSizeBytes = 100L,
                isPinned = true,
            ),
        )

        val originDoc = repo.openDatabase(odbUri).getOrThrow()
        val firstSession = store.openOrRecoverSession(odbUri, originDoc)
        assertFalse(firstSession.recoveredFromCrash)
        assertTrue(recentDao.observeAll().first().first { it.uriRaw == odbUri.raw }.isPinned)
        assertEquals(DocumentFamily.BASE.name, recentDao.observeAll().first().first { it.uriRaw == odbUri.raw }.familyName)

        // Checkpoint a lightweight JSON draft (table edit + saved query + SQL + form field draft).
        val editedTable = originDoc.tables.first().copy(
            rows = originDoc.tables.first().rows + listOf(listOf("99", "Recovered Keyboard", "Accessory", "5", "99000")),
        )
        val draft = OdbWorkingDraft(
            tables = listOf(editedTable) + originDoc.tables.drop(1),
            savedQueries = originDoc.savedQueries + OdbSavedQuery("LowStock", "SELECT * FROM ITEMS WHERE QTY < 10"),
            selectedTableName = "ITEMS",
            sqlDraft = "SELECT * FROM ITEMS WHERE QTY < 10",
            selectedFormId = originDoc.forms.first().id,
            activeFormRecordIndex = 2,
            formFieldDraft = listOf("3", "Unsaved Form Title", "Accessory", "8", "78000"),
            selectedReportId = originDoc.reports.first().id,
        )
        store.checkpointDraft(
            sessionId = firstSession.sessionId,
            originUri = odbUri,
            displayName = originDoc.summary.displayName,
            originBaselineModifiedMillis = firstSession.originBaselineModifiedMillis,
            draft = draft,
        ).getOrThrow()

        // Home recovery badge lights up automatically through the shared SessionJournalDao!
        assertEquals(listOf(odbUri.raw), journalDao.observePendingRecoveryUris().first())

        // Startup WorkingSandboxCleaner must preserve the recoverable Base draft dir, while
        // sweeping stale odb_open_*.odb temp files older than the grace window.
        val draftDir = File(workDir, firstSession.sessionId.value)
        assertTrue(File(draftDir, OdbWorkingCopyStore.DRAFT_FILE_NAME).isFile)
        val staleTemp = File(workDir, "odb_open_12345.odb").apply {
            writeText("stale")
            setLastModified(System.currentTimeMillis() - 120_000L)
        }
        val cleaner = WorkingSandboxCleaner(connector, journalDao)
        cleaner.cleanupStaleTempArtifacts(liveSessionIds = emptySet(), sealedSessionIds = emptySet())
        assertTrue("Recoverable Base draft dir must survive startup cleanup", File(draftDir, OdbWorkingCopyStore.DRAFT_FILE_NAME).isFile)
        assertFalse("Old abandoned odb_open temp file must be cleaned", staleTemp.exists())

        // Simulate OS process death: brand-new store instance reopens the same origin URI.
        val storeAfterRestart = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher)
        val recovered = storeAfterRestart.openOrRecoverSession(odbUri, repo.openDatabase(odbUri).getOrThrow())
        assertTrue(recovered.recoveredFromCrash)
        assertEquals(firstSession.sessionId, recovered.sessionId)
        assertEquals(4, recovered.document.tables.first { it.name == "ITEMS" }.rows.size)
        assertEquals("Recovered Keyboard", recovered.document.tables.first { it.name == "ITEMS" }.rows.last()[1])
        assertTrue(recovered.document.savedQueries.any { it.name == "LowStock" })
        assertEquals(draft.formFieldDraft, recovered.recoveredDraft?.formFieldDraft)
        assertEquals(2, recovered.recoveredDraft?.activeFormRecordIndex)

        // Saving clears the draft & recovery badge, and clean close removes the dir & drops
        // persistable URI permission if the document was removed from recents.
        storeAfterRestart.markSavedToOrigin(recovered.sessionId, odbUri, originDoc.summary.displayName, remainingUnsavedDraft = null)
        assertTrue(journalDao.observePendingRecoveryUris().first().isEmpty())
        assertFalse(draftDir.exists())

        recentDao.deleteByUri(odbUri.raw)
        storeAfterRestart.closeSessionClean(recovered.sessionId, odbUri)
        assertEquals(listOf(odbUri), releasedUris)
    }

    @Test
    fun corruptDraftOnDisk_quarantinesAndFallsBackCleanlyToOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workDir = tempFolder.newFolder("base_corrupt", "working_sessions")
        val connector = testConnector(workDir)
        val recentDao = FakeRecentDao()
        val journalDao = FakeJournalDao()

        val odbUri = SampleDocumentCreator(connector, dispatcher)
            .createNewDocument(DocumentFamily.BASE, "CorruptRecovery").getOrThrow()
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val store = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher)

        val originDoc = repo.openDatabase(odbUri).getOrThrow()
        val first = store.openOrRecoverSession(odbUri, originDoc)
        store.checkpointDraft(
            sessionId = first.sessionId,
            originUri = odbUri,
            displayName = originDoc.summary.displayName,
            originBaselineModifiedMillis = first.originBaselineModifiedMillis,
            draft = OdbWorkingDraft(tables = originDoc.tables, savedQueries = originDoc.savedQueries),
        ).getOrThrow()

        // Corrupt the on-disk draft file.
        val draftFile = File(File(workDir, first.sessionId.value), OdbWorkingCopyStore.DRAFT_FILE_NAME)
        draftFile.writeText("{truncated-corrupt-json")

        val reopened = store.openOrRecoverSession(odbUri, repo.openDatabase(odbUri).getOrThrow())
        assertFalse(reopened.recoveredFromCrash)
        assertTrue(reopened.corruptDraftQuarantined)
        assertEquals(3, reopened.document.tables.first().rows.size)
        assertFalse(draftFile.exists())
        val conflicts = File(workDir, WorkingCopyCoordinator.CONFLICTS_DIR).listFiles().orEmpty()
        assertTrue("Corrupt draft should be quarantined in conflicts/", conflicts.any { it.name.startsWith("corrupt_base_") })
    }

    @Test
    fun backgroundCheckpointQueuedBeforeCleanClose_neverResurrectsClosedSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workDir = tempFolder.newFolder("base_race", "working_sessions")
        val connector = testConnector(workDir)
        val recentDao = FakeRecentDao()
        val journalDao = FakeJournalDao()

        val odbUri = SampleDocumentCreator(connector, dispatcher)
            .createNewDocument(DocumentFamily.BASE, "CloseRace").getOrThrow()
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val store = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher)

        val originDoc = repo.openDatabase(odbUri).getOrThrow()
        val session = store.openOrRecoverSession(odbUri, originDoc)
        val draft = OdbWorkingDraft(
            tables = listOf(OdbTableData("T", listOf(OdbColumnSpec("ID", "INTEGER", true)), listOf(listOf("1")))),
            savedQueries = emptyList(),
        )

        // Queue a background checkpoint and immediately close cleanly (discard).
        store.checkpointDraftInBackground(
            sessionId = session.sessionId,
            originUri = odbUri,
            displayName = originDoc.summary.displayName,
            originBaselineModifiedMillis = session.originBaselineModifiedMillis,
            draft = draft,
        )
        store.releaseSessionInBackground(
            sessionId = session.sessionId,
            originUri = odbUri,
            displayName = originDoc.summary.displayName,
            originBaselineModifiedMillis = session.originBaselineModifiedMillis,
            unsavedDraft = null,
        )
        advanceUntilIdle()

        assertNull(journalDao.findRecoverableByOrigin(odbUri.raw))
        assertFalse(File(workDir, session.sessionId.value).exists())
    }

    private fun testConnector(
        workDir: File,
        releasedUris: MutableList<DocumentUri> = mutableListOf(),
    ): DocumentOriginConnector = object : DocumentOriginConnector {
        override fun workingSessionsRootDir(): File = workDir
        override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
            val f = File(URI(uri.raw))
            OriginFileMetadata(f.name, OdbDatabaseRepository.ODB_MIME_TYPE, f.length(), f.lastModified())
        }
        override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
            destinationFile.parentFile?.mkdirs()
            File(URI(uri.raw)).copyTo(destinationFile, overwrite = true).length()
        }
        override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
            sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
            Unit
        }
        override fun releasePersistableUriPermission(uri: DocumentUri) {
            releasedUris += uri
        }
    }

    private class FakeRecentDao : RecentDocumentDao {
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

    private class FakeJournalDao : SessionJournalDao {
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
