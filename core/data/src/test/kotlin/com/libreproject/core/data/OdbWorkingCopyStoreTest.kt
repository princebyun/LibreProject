package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val connector = FileOriginConnector(workDir)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()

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
        cleaner.cleanupStaleTempArtifacts(liveSessionIds = emptySet(), sealedSessionIds = emptySet(), startedBefore = Long.MAX_VALUE)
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
        assertEquals(listOf(odbUri), connector.releasedUris)
    }

    @Test
    fun aCheckpointCutShort_leavesThePreviousDraftWhole() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workDir = tempFolder.newFolder("base_cut", "working_sessions")
        val connector = FileOriginConnector(workDir)
        val uri = SampleDocumentCreator(connector, dispatcher).createNewDocument(DocumentFamily.BASE, "Cut").getOrThrow()
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val store = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher)
        val origin = repo.openDatabase(uri).getOrThrow()
        val session = store.openOrRecoverSession(uri, origin)
        val first = origin.tables.first()
        suspend fun checkpoint(row: String) = store.checkpointDraft(
            session.sessionId, uri, "Cut.odb", session.originBaselineModifiedMillis,
            OdbWorkingDraft(tables = listOf(first.copy(rows = listOf(first.columns.map { row }))), savedQueries = emptyList()),
        ).getOrThrow()

        checkpoint("old")
        val manifest = File(File(workDir, session.sessionId.value), OdbWorkingCopyStore.DRAFT_FILE_NAME)
        val oldTables = manifest.parentFile!!.listFiles()!!.filter { it.name.startsWith("table_") }.associate { it.name to it.readBytes() }
        val oldManifest = manifest.readBytes()
        checkpoint("new")
        val newTables = manifest.parentFile!!.listFiles()!!.filter { it.name.startsWith("table_") }
        assertEquals("the replaced table files are gone", 1, newTables.size)
        assertTrue("a table file is never written over", newTables.none { it.name in oldTables })

        // As if the process had died after the tables and before the manifest.
        oldTables.forEach { (name, bytes) -> File(manifest.parentFile, name).writeBytes(bytes) }
        manifest.writeBytes(oldManifest)
        val recovered = OdbWorkingCopyStore(connector, recentDao, journalDao, dispatcher).openOrRecoverSession(uri, origin)
        assertTrue(recovered.recoveredFromCrash)
        assertEquals("old", recovered.document.tables.first().rows.single().first())
    }

    @Test
    fun corruptDraftOnDisk_quarantinesAndFallsBackCleanlyToOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val workDir = tempFolder.newFolder("base_corrupt", "working_sessions")
        val connector = FileOriginConnector(workDir)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()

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
        val connector = FileOriginConnector(workDir)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()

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
}
