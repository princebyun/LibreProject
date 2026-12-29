package com.libreproject.core.data

import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.lok.DelimitedTextMultipleSheetsException
import com.libreproject.core.lok.testing.FakeLokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * Automated regression suite for data-loss paths across persistence, recovery, and versions (G2).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DataLossRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun processDeathMidOriginSaveBeforeFirstAutosave_preservesWorkingCopyAsRecoverable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_mid_write")
        val origin = tempFolder.newFile("draft.odt").apply { writeText("v1") }
        val uri = DocumentUri(origin.toURI().toString())
        val journalDao = InMemorySessionJournalDao()
        val recentDao = InMemoryRecentDocumentDao()

        var failOriginWrite = true
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
                OriginFileMetadata(origin.name, "application/vnd.oasis.opendocument.text", origin.length(), origin.lastModified()),
            )
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                origin.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> =
                if (failOriginWrite) Result.failure(IOException("Simulated crash during write")) else runCatching {
                    sourceFile.copyTo(origin, overwrite = true)
                }
        }
        val lok1 = FakeLokEngineGateway().apply {
            onWriteWorkingCopy = { it.writeText("v2 unsaved edit before autosave") }
        }
        val coordinator1 = WorkingCopyCoordinator(connector, recentDao, journalDao, lok1, dispatcher)
        val opened1 = coordinator1.acquireAndOpenSession(uri).getOrThrow().session

        // Manual save before any autosave fails mid-origin-write (simulating process kill).
        assertTrue(coordinator1.saveToOriginWithConflictCheck(opened1, origin.lastModified()).isFailure)

        // Simulate next process startup: cleanup must NOT delete the working copy, and reopening recovers v2.
        failOriginWrite = false
        val lok2 = FakeLokEngineGateway()
        val coordinator2 = WorkingCopyCoordinator(connector, recentDao, journalDao, lok2, dispatcher)
        coordinator2.cleanupStaleTempArtifacts()
        val reopened = coordinator2.acquireAndOpenSession(uri).getOrThrow()
        assertTrue("Working copy written right before crash must be recovered", reopened.recoveredFromCrash)
        assertEquals("v2 unsaved edit before autosave", File(reopened.session.workingFilePath).readText())
    }

    @Test
    fun quarantineBrokenRecovery_keepsRecoveryFileWhenConflictsDirCannotBeWritten() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_quarantine_fail")
        val origin = tempFolder.newFile("orig.odt").apply { writeText("origin") }
        val brokenDir = File(sessionsDir, "broken-1").apply { mkdirs() }
        val brokenFile = File(brokenDir, "document-broken1.odt").apply { writeText("only copy of edits") }
        // Block conflicts/ by placing a plain file where the directory should be.
        File(sessionsDir, WorkingCopyCoordinator.CONFLICTS_DIR).writeText("blocker")

        val journalDao = InMemorySessionJournalDao()
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "broken-1",
                originUriRaw = origin.toURI().toString(),
                workingFilePath = brokenFile.absolutePath,
                displayName = origin.name,
                mimeType = "application/vnd.oasis.opendocument.text",
                state = WorkingCopyCoordinator.STATE_OPENING,
                originLastModifiedMillis = origin.lastModified(),
                lastCheckpointMillis = 100L,
                hasUnflushedChanges = true,
            ),
        )
        val connector = FileOriginConnector(sessionsDir, origin)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokEngineGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow()
        assertTrue(acquired.recoveryQuarantineFailed)
        assertTrue("Unmovable recovery copy must NOT be deleted", brokenFile.isFile)
        assertEquals("only copy of edits", brokenFile.readText())
        assertTrue(journalDao.findBySessionId("broken-1")?.hasUnflushedChanges == true)
    }

    @Test
    fun copyOfVersion_createsFreshCopyWhenPreviousVersionCopyWasEdited() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_version_copy")
        val origin = tempFolder.newFile("memo.odt").apply { writeText("v1 original") }
        val uri = DocumentUri(origin.toURI().toString())
        val connector = FileOriginConnector(sessionsDir, origin)
        val versions = DocumentVersionFiles(connector)
        versions.keepCurrent(uri)
        val v1 = versions.list(uri).single()

        val store = KeptDocumentsStore(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), dispatcher)
        val firstCopyUri = store.copyOfVersion(uri, "memo.odt", v1).getOrThrow()
        val firstCopyFile = File(java.net.URI(firstCopyUri.raw))
        assertEquals("v1 original", firstCopyFile.readText())

        // User edits the opened version copy.
        firstCopyFile.writeText("edited copy")

        // Opening the same version again must return a new copy with intact v1 content, not the edited one.
        val secondCopyUri = store.copyOfVersion(uri, "memo.odt", v1).getOrThrow()
        val secondCopyFile = File(java.net.URI(secondCopyUri.raw))
        assertFalse(firstCopyUri == secondCopyUri)
        assertEquals("v1 original", secondCopyFile.readText())
        assertEquals("edited copy", firstCopyFile.readText())
    }

    @Test
    fun sharedFakeGateway_enforcesClosedSessionAndCsvMultiSheetInvariants() = runTest {
        val lok = FakeLokEngineGateway(
            family = DocumentFamily.CALC,
            isDelimitedText = true,
            initialParts = listOf(DocumentPart(0, "Sheet1", "h0")),
        )
        val working = tempFolder.newFile("data.csv").apply { writeText("a,b\n1,2\n") }
        val sid = com.libreproject.core.model.SessionId("csv-1")
        lok.openSession(sid, working.absolutePath, "data.csv", "text/csv", working.toURI().toString()).getOrThrow()
        lok.setSheetCount(sid, 2)

        val multiSheetSave = lok.saveWorkingCopy(sid)
        assertTrue(multiSheetSave.exceptionOrNull() is DelimitedTextMultipleSheetsException)

        lok.closeSession(sid)
        assertTrue(lok.saveWorkingCopy(sid).isFailure)
    }

    @Test
    fun checkpointWorkingCopy_whenStorageFull_preservesExistingWorkingCopyAndFailsWithInsufficientStorage() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_autosave_nospace")
        val origin = tempFolder.newFile("notes.odt").apply { writeText("v1 original") }
        val uri = DocumentUri(origin.toURI().toString())
        val journalDao = InMemorySessionJournalDao()
        var availableBytes = 100L * 1024L * 1024L
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun availableStorageBytes(): Long = availableBytes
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
        val lok = FakeLokEngineGateway().apply {
            onWriteWorkingCopy = { it.writeText("v2 checkpointed") }
        }
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)
        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session

        // First checkpoint succeeds while disk has room.
        assertTrue(coordinator.checkpointWorkingCopy(session).isSuccess)
        assertEquals("v2 checkpointed", File(session.workingFilePath).readText())

        // Disk fills up before next autosave: checkpoint fails cleanly and v2 stays intact.
        availableBytes = 1024L
        lok.onWriteWorkingCopy = { it.writeText("v3 should not overwrite") }
        val failed = coordinator.checkpointWorkingCopy(session)
        assertTrue(failed.exceptionOrNull() is InsufficientStorageException)
        assertEquals("v2 checkpointed", File(session.workingFilePath).readText())
        assertTrue(journalDao.findBySessionId(session.sessionId.value)?.hasUnflushedChanges == true)
    }

    @Test
    fun saveToOriginAndFlushOnClose_whenStorageFull_leavesOriginUntouchedAndKeepsRecoveryCopy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_origin_nospace")
        val origin = tempFolder.newFile("report.odt").apply { writeText("v1 on disk") }
        val uri = DocumentUri(origin.toURI().toString())
        val journalDao = InMemorySessionJournalDao()
        var availableBytes = 512L // Below MIN_SAVE_HEADROOM_BYTES
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun availableStorageBytes(): Long = availableBytes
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
        val lok = FakeLokEngineGateway().apply {
            onWriteWorkingCopy = { it.writeText("v2 local edit") }
        }
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)
        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session

        val saveResult = coordinator.saveToOriginWithConflictCheck(session, origin.lastModified())
        assertTrue(saveResult.exceptionOrNull() is InsufficientStorageException)
        assertEquals("v1 on disk", origin.readText())
        assertEquals("v2 local edit", File(session.workingFilePath).readText())
        assertTrue(journalDao.findBySessionId(session.sessionId.value)?.hasUnflushedChanges == true)

        val closeResult = coordinator.flushAndCloseSession(
            session = session,
            flushToOrigin = true,
            hasUnsavedChanges = true,
            baselineOriginModifiedMillis = origin.lastModified(),
        )
        assertTrue(closeResult.exceptionOrNull() is InsufficientStorageException)
        assertEquals("v1 on disk", origin.readText())
        assertTrue("Session must stay open after failed flush", session.sessionId !in lok.closedSessions)

        // Once space is freed, saving succeeds.
        availableBytes = 100L * 1024L * 1024L
        assertTrue(coordinator.saveToOriginWithConflictCheck(session, origin.lastModified()).isSuccess)
        assertEquals("v2 local edit", origin.readText())
    }
}
