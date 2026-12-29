package com.libreproject.core.data

import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkingCopyCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acquireAndOpenSession_copiesToSandboxAndPersistsRecentAndJournal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("proposal.odt").apply { writeText("sample payload") }
        val connector = FileOriginConnector(tempFolder.newFolder("sessions"), sourceFile)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val fakeLok = FakeLokGateway()

        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, fakeLok, dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow()
        assertFalse(acquired.recoveredFromCrash)
        assertTrue(File(acquired.session.workingFilePath).exists())
        assertEquals(1, recentDao.observeAll().first().size)
        assertEquals(WorkingCopyCoordinator.STATE_ACTIVE, journalDao.entries.values.first().state)
    }

    @Test
    fun acquireAndOpenSession_givesEverySessionItsOwnFileName() = runTest {
        // Calc resolves the target document of a sheet move by title, which is this file name.
        val dispatcher = StandardTestDispatcher(testScheduler)
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_titles"))
        val coordinator =
            WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)

        val names = listOf("a.ods", "b.ods").map { name ->
            val origin = tempFolder.newFile(name).apply { writeText("sheet") }
            val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session
            File(session.workingFilePath).name
        }

        assertEquals(2, names.toSet().size)
        assertTrue(names.all { it.endsWith(".ods") })
    }

    @Test
    fun acquireAndOpenSession_resumesUnflushedWorkingCopyAfterProcessDeath() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("notes.odt").apply { writeText("original") }
        val sessionsDir = tempFolder.newFolder("sessions_recover")
        val recoveredWorking = File(sessionsDir, "recovered_doc.odt").apply { writeText("unsaved edits") }

        val connector = FileOriginConnector(sessionsDir, sourceFile)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "crash-session-1",
                originUriRaw = sourceFile.toURI().toString(),
                workingFilePath = recoveredWorking.absolutePath,
                displayName = "notes.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                state = WorkingCopyCoordinator.STATE_ACTIVE,
                originLastModifiedMillis = 100L,
                lastCheckpointMillis = 200L,
                hasUnflushedChanges = true,
            ),
        )

        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, FakeLokGateway(), dispatcher)
        val acquired = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow()

        assertTrue(acquired.recoveredFromCrash)
        assertEquals(SessionId("crash-session-1"), acquired.session.sessionId)
        assertEquals(recoveredWorking.absolutePath, acquired.session.workingFilePath)
    }

    @Test
    fun sampleDocumentCreator_generatesValidArchivesForAllSixSuites() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sample_root", "working_sessions")
        val connector = FileOriginConnector(sessionsDir, null)
        val creator = SampleDocumentCreator(connector, dispatcher)
        val odbRepo = OdbDatabaseRepository(connector, dispatcher)

        for (family in DocumentFamily.entries) {
            val uri = creator.createNewDocument(family).getOrThrow()
            val file = File(java.net.URI(uri.raw))
            assertTrue("Expected file to exist for $family", file.exists() && file.length() > 0L)
            if (family == DocumentFamily.BASE) {
                val doc = odbRepo.openDatabase(uri).getOrThrow()
                assertEquals("Kotlin SQL (.odb)", doc.summary.databaseEngine)
                assertTrue(doc.summary.queryEntries.contains("ActiveInventory"))
            }
        }
    }

    @Test
    fun sampleDocumentCreator_createNewDocumentAtUri_writesRequestedFormatDirectly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("saf_create_root", "working_sessions")
        val targetFile = tempFolder.newFile("Budget2026.xlsx")
        val connector = FileOriginConnector(sessionsDir, targetFile)
        val creator = SampleDocumentCreator(connector, dispatcher)

        val uri = creator.createNewDocumentAtUri(
            family = DocumentFamily.CALC,
            targetUri = DocumentUri(targetFile.toURI().toString()),
            format = ExportFormat.XLSX,
        ).getOrThrow()
        assertEquals(DocumentUri(targetFile.toURI().toString()), uri)
        assertTrue(targetFile.length() > 0L)
        java.util.zip.ZipFile(targetFile).use { zip ->
            assertTrue(zip.getEntry("xl/workbook.xml") != null)
            assertTrue(zip.getEntry("xl/worksheets/sheet1.xml") != null)
        }
    }

    @Test
    fun acquireAndOpenSession_resolvesExtensionFromMimeWhenSafDisplayNameLacksExtension() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rawXlsx = tempFolder.newFile("no_ext_source").apply { writeText("xlsx-payload") }
        val sessionsDir = tempFolder.newFolder("mime_ext_sessions")
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
                OriginFileMetadata(
                    displayName = "Q4_Budget",
                    mimeType = OfficeFormats.MIME_XLSX,
                    sizeBytes = rawXlsx.length(),
                    lastModifiedMillis = 1_000L,
                    isWritable = true,
                ),
            )
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                rawXlsx.copyTo(destinationFile, overwrite = true)
                destinationFile.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = Result.success(Unit)
        }
        val fakeLok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), fakeLok, dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri("content://cloud/doc/42")).getOrThrow()
        assertTrue(
            "Expected working copy to preserve .xlsx from MIME, was ${acquired.session.workingFilePath}",
            acquired.session.workingFilePath.endsWith(".xlsx"),
        )
    }

    @Test
    fun checkpointAndSaveToOrigin_updatesJournalRecoveryFlagsAndFlushesFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("draft.odt").apply { writeText("v1") }
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_save"), sourceFile)
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val fakeLok = FakeLokGateway()

        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, fakeLok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session

        // Mutate working copy and checkpoint -> journal flags hasUnflushedChanges = true
        File(session.workingFilePath).writeText("v2 edited")
        assertTrue(coordinator.checkpointWorkingCopy(session).isSuccess)
        assertTrue(journalDao.entries[session.sessionId.value]!!.hasUnflushedChanges)
        assertEquals(listOf(session.originUri.raw), journalDao.observePendingRecoveryUris().first())

        // Save to origin -> writes back to origin file & clears unflushed flag while session remains active
        assertTrue(coordinator.saveToOrigin(session).isSuccess)
        assertEquals("v2 edited", sourceFile.readText())
        assertFalse(journalDao.entries[session.sessionId.value]!!.hasUnflushedChanges)
        assertEquals(WorkingCopyCoordinator.STATE_ACTIVE, journalDao.entries[session.sessionId.value]!!.state)

        // Read-only session cannot save to origin
        val readOnlyResult = coordinator.saveToOrigin(session.copy(isReadOnly = true))
        assertTrue(readOnlyResult.isFailure)
    }

    @Test
    fun exportWorkingCopy_exportsWithFormatFilterAndCleansTempFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("report.odt").apply { writeText("odt content") }
        val exportTarget = tempFolder.newFile("report.pdf")
        val sessionsDir = tempFolder.newFolder("sessions_export")
        val connector = FileOriginConnector(sessionsDir, null)
        val fakeLok = FakeLokGateway(writeExportBytes = "PDF-1.7-DATA")

        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            fakeLok,
            dispatcher,
        )
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session

        val result = coordinator.exportWorkingCopy(
            session = session,
            targetUri = DocumentUri(exportTarget.toURI().toString()),
            formatFilter = "pdf",
        )
        assertTrue(result.isSuccess)
        assertEquals("pdf", fakeLok.lastExportFilter)
        assertTrue(fakeLok.lastTargetPath!!.endsWith(".pdf"))
        assertEquals("PDF-1.7-DATA", exportTarget.readText())
        assertFalse(File(fakeLok.lastTargetPath!!).exists())
    }

    @Test
    fun stageComparisonFile_copiesSecondaryDocumentIntoSandboxCompareCache() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val compareSource = tempFolder.newFile("revised_v2.docx").apply { writeText("docx bytes") }
        val sessionsDir = tempFolder.newFolder("sessions_compare")
        val connector = FileOriginConnector(sessionsDir, null)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            FakeLokGateway(),
            dispatcher,
        )

        val staged = coordinator.stageComparisonFile(DocumentUri(compareSource.toURI().toString())).getOrThrow()
        assertEquals("revised_v2.docx", staged.displayName)
        assertTrue(staged.localFilePath.endsWith(".docx"))
        assertEquals("docx bytes", File(staged.localFilePath).readText())
    }

    @Test
    fun saveToOriginWithConflictCheck_safTimestampsAllowConsecutiveSavesAndStillDetectExternalEdits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("saf_doc.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_saf"), origin, modifiedMillis = 1_000L)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/saf_doc")).getOrThrow()
        assertEquals(1_000L, acquired.originBaselineModifiedMillis)
        val session = acquired.session

        // 1st save: provider stamps the write with a new modification time -> Saved carries it back.
        File(session.workingFilePath).writeText("v2")
        connector.nextWriteStampMillis = 2_000L
        val first = coordinator.saveToOriginWithConflictCheck(session, acquired.originBaselineModifiedMillis).getOrThrow()
        assertEquals(SaveOriginOutcome.Saved(originModifiedMillis = 2_000L), first)
        assertEquals("v2", origin.readText())
        assertFalse(journalDao.entries[session.sessionId.value]!!.hasUnflushedChanges)

        // 2nd save with the refreshed baseline must NOT be reported as a conflict (regression: 100% false conflicts).
        File(session.workingFilePath).writeText("v3")
        connector.nextWriteStampMillis = 3_000L
        val second = coordinator.saveToOriginWithConflictCheck(session, 2_000L).getOrThrow()
        assertEquals(SaveOriginOutcome.Saved(originModifiedMillis = 3_000L), second)
        assertEquals("v3", origin.readText())

        // Another app edits the origin -> conflict copy preserved, origin left untouched.
        connector.modifiedMillis = 4_500L
        origin.writeText("v4 elsewhere")
        File(session.workingFilePath).writeText("v4 local")
        val third = coordinator.saveToOriginWithConflictCheck(session, 3_000L).getOrThrow()
        assertTrue(third is SaveOriginOutcome.ConflictPreserved)
        assertEquals("v4 elsewhere", origin.readText())
    }

    @Test
    fun aLaterTimestampOnWhatThisAppWrote_isNoConflict() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("uploaded.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_upload"), origin, modifiedMillis = 1_000L)
        val coordinator =
            WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/uploaded")).getOrThrow().session
        val workingFile = File(session.workingFilePath)

        // Never written by this session: only the time can tell.
        connector.modifiedMillis = 1_500L
        assertTrue(coordinator.saveToOriginWithConflictCheck(session, 1_000L).getOrThrow() is SaveOriginOutcome.ConflictPreserved)

        workingFile.writeText("v2")
        connector.nextWriteStampMillis = 2_000L
        coordinator.saveToOriginWithConflictCheck(session, 1_500L).getOrThrow()

        // The provider finished its upload and stamped the file again.
        connector.modifiedMillis = 2_700L
        workingFile.writeText("v3")
        connector.nextWriteStampMillis = 3_000L
        assertEquals(SaveOriginOutcome.Saved(3_000L), coordinator.saveToOriginWithConflictCheck(session, 2_000L).getOrThrow())
        assertEquals("v3", origin.readText())
        assertTrue("no copy of the origin stays behind", workingFile.parentFile!!.list().orEmpty().none { it.startsWith(".origin_check_") })

        // Back goes by the same rule.
        connector.modifiedMillis = 3_700L
        workingFile.writeText("v4")
        coordinator.flushAndCloseSession(session, flushToOrigin = true, hasUnsavedChanges = true, baselineOriginModifiedMillis = 3_000L)
            .getOrThrow()
        assertEquals("v4", origin.readText())
    }

    @Test
    fun recoveredSession_keepsJournalBaselineSoAnOriginEditedSinceIsAConflict() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("shared.odt").apply { writeText("colleague edit") }
        val sessionsDir = tempFolder.newFolder("sessions_recover_baseline")
        val recoveredWorking = File(sessionsDir, "recovered.odt").apply { writeText("my unsaved edits") }
        // The origin was last saved by this app at 1_000; a colleague changed it to 5_000 afterwards.
        val connector = ClockedOriginConnector(sessionsDir, origin, modifiedMillis = 5_000L)
        val journalDao = InMemorySessionJournalDao()
        val originUri = DocumentUri("content://provider/document/shared")
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "crashed",
                originUriRaw = originUri.raw,
                workingFilePath = recoveredWorking.absolutePath,
                displayName = "shared.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                originLastModifiedMillis = 1_000L,
                lastCheckpointMillis = 2_000L,
                hasUnflushedChanges = true,
            ),
        )
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(originUri).getOrThrow()

        assertTrue(acquired.recoveredFromCrash)
        assertEquals(1_000L, acquired.originBaselineModifiedMillis)
        assertEquals(1_000L, journalDao.entries.getValue("crashed").originLastModifiedMillis)
        val outcome = coordinator.saveToOriginWithConflictCheck(acquired.session, acquired.originBaselineModifiedMillis)
            .getOrThrow()
        assertTrue(outcome is SaveOriginOutcome.ConflictPreserved)
        assertEquals("colleague edit", origin.readText())
    }

    @Test
    fun originWrites_storeTheNewBaselineInTheJournal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("baseline.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_baseline"), origin, modifiedMillis = 1_000L)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/baseline")).getOrThrow().session
        fun journalBaseline() = journalDao.entries.getValue(session.sessionId.value).originLastModifiedMillis

        connector.nextWriteStampMillis = 2_000L
        coordinator.saveToOriginWithConflictCheck(session, 1_000L).getOrThrow()
        assertEquals(2_000L, journalBaseline())

        connector.nextWriteStampMillis = 3_000L
        assertEquals(3_000L, coordinator.saveToOrigin(session).getOrThrow())
        assertEquals(3_000L, journalBaseline())

        connector.nextWriteStampMillis = 4_000L
        coordinator.writeWorkingCopyToOrigin(session, baselineOriginModifiedMillis = 3_000L).getOrThrow()
        assertEquals(4_000L, journalBaseline())

        // A conflict was resolved by comparing with the origin version of 4_500.
        connector.modifiedMillis = 4_500L
        assertEquals(4_500L, coordinator.originModifiedMillis(session.originUri))
        coordinator.acceptOriginBaseline(session, 4_500L)
        assertEquals(4_500L, journalBaseline())
    }

    @Test
    fun saveToOriginWithConflictCheck_providerWithoutTimestampNeverRaisesFalseConflict() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("no_stamp.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_nostamp"), origin, modifiedMillis = 0L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/no_stamp")).getOrThrow()
        File(acquired.session.workingFilePath).writeText("v2")
        connector.nextWriteStampMillis = 0L

        val outcome = coordinator.saveToOriginWithConflictCheck(acquired.session, acquired.originBaselineModifiedMillis).getOrThrow()
        assertEquals(SaveOriginOutcome.Saved(originModifiedMillis = 0L), outcome)
        assertEquals("v2", origin.readText())
    }

    @Test
    fun saveToOrigin_returnsRefreshedOriginTimestampForNextBaseline() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("pw_doc.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_pw"), origin, modifiedMillis = 10L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/pw_doc")).getOrThrow().session

        connector.nextWriteStampMillis = 77L
        assertEquals(77L, coordinator.saveToOrigin(session).getOrThrow())
    }

    @Test
    fun acquireAndOpenSession_opensReadOnlyWhenOriginRejectsWrites() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("locked.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_ro"), origin, modifiedMillis = 5L, writable = false)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)

        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/locked")).getOrThrow().session

        assertTrue(session.isReadOnly)
        assertTrue(coordinator.saveToOrigin(session).isFailure)
        assertEquals("v1", origin.readText())
    }

    @Test
    fun flushAndCloseSession_withoutFlushKeepsJournalRecoverableWhenWorkingCopyIsAheadOfOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("unsaved.odt").apply { writeText("origin v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_unflushed"), origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val uri = DocumentUri("content://provider/document/unsaved")
        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session
        File(session.workingFilePath).writeText("checkpointed edits")

        assertTrue(coordinator.flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = true).isSuccess)

        val journal = journalDao.entries[session.sessionId.value]!!
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journal.state)
        assertTrue(journal.hasUnflushedChanges)
        assertEquals("origin v1", origin.readText())
        assertEquals(listOf(session.originUri.raw), journalDao.observePendingRecoveryUris().first())

        // Reopening restores the unsaved working copy instead of the stale origin.
        val reopened = coordinator.acquireAndOpenSession(uri).getOrThrow()
        assertTrue(reopened.recoveredFromCrash)
        assertEquals("checkpointed edits", File(reopened.session.workingFilePath).readText())
    }

    @Test
    fun flushAndCloseSession_withoutUnsavedChangesClosesClean() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("clean.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_clean"), origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/clean")).getOrThrow().session

        assertTrue(coordinator.flushAndCloseSession(session, flushToOrigin = false).isSuccess)

        assertTrue("Nothing to recover: the row goes too", journalDao.entries.isEmpty())
    }

    @Test
    fun reopening_keepsThePin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("pinned.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_pin"), origin, modifiedMillis = 10L)
        val recentDao = InMemoryRecentDocumentDao()
        val coordinator = WorkingCopyCoordinator(connector, recentDao, InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)
        val uri = DocumentUri("content://provider/document/pinned")
        val first = coordinator.acquireAndOpenSession(uri).getOrThrow().session
        assertFalse(recentDao.observeAll().first().single().isPinned)
        recentDao.setPinned(uri.raw, pinned = true)
        coordinator.flushAndCloseSession(first, flushToOrigin = false).getOrThrow()

        coordinator.acquireAndOpenSession(uri).getOrThrow()
        assertTrue(recentDao.observeAll().first().single().isPinned)
    }

    @Test
    fun sessionsOfAKilledProcessWithoutEdits_areForgottenOnReopenAndAtStartup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("killed.odt").apply { writeText("v1") }
        val root = tempFolder.newFolder("sessions_killed")
        val connector = ClockedOriginConnector(root, origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val uri = DocumentUri("content://provider/document/killed")
        fun row(id: String, origin: String, unflushed: Boolean) = SessionJournalEntity(
            sessionId = id,
            originUriRaw = origin,
            workingFilePath = File(File(root, id).apply { mkdirs() }, "document.odt").apply { writeText("x") }.absolutePath,
            displayName = "$id.odt",
            mimeType = "application/vnd.oasis.opendocument.text",
            state = WorkingCopyCoordinator.STATE_ACTIVE,
            originLastModifiedMillis = 10L,
            lastCheckpointMillis = 1_000L,
            hasUnflushedChanges = unflushed,
        )
        journalDao.upsert(row("same-origin", uri.raw, unflushed = false))
        journalDao.upsert(row("other-clean", "content://other/1", unflushed = false))
        journalDao.upsert(row("other-edited", "content://other/2", unflushed = true))
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session
        assertEquals(setOf("other-clean", "other-edited", session.sessionId.value), journalDao.entries.keys)
        assertFalse(File(root, "same-origin").exists())

        coordinator.cleanupStaleTempArtifacts()
        assertEquals(setOf("other-edited", session.sessionId.value), journalDao.entries.keys)
        assertFalse(File(root, "other-clean").exists())
        assertTrue(File(root, "other-edited").exists())
    }

    @Test
    fun checkpoint_reportsADatabaseErrorInsteadOfThrowing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("db_error.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_db_error"), origin, modifiedMillis = 10L)
        var failing = false
        val rows = InMemorySessionJournalDao()
        val journalDao = object : SessionJournalDao by rows {
            override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) {
                check(!failing) { "disk I/O error" }
                rows.updateState(sessionId, state, timestamp, unflushed)
            }
        }
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/db")).getOrThrow().session

        failing = true
        assertTrue(coordinator.checkpointWorkingCopy(session).isFailure)
        // Nobody waits for this one: its failure must not reach the process either.
        coordinator.releaseSessionInBackground(session, checkpointPendingEdits = true, hasUnsavedChanges = true).join()
    }

    @Test
    fun flushAndCloseSession_failedOriginWriteLeavesSessionOpenAndJournalActive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("locked_later.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_failflush"), origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/locked_later")).getOrThrow().session
        assertTrue(coordinator.checkpointWorkingCopy(session).isSuccess)

        connector.failWrites = true
        val result = coordinator.flushAndCloseSession(session, flushToOrigin = true, hasUnsavedChanges = true)

        assertTrue(result.isFailure)
        assertTrue("session must stay open so the user can retry", lok.closedSessions.isEmpty())
        val journal = journalDao.entries[session.sessionId.value]!!
        assertEquals(WorkingCopyCoordinator.STATE_ACTIVE, journal.state)
        assertTrue(journal.hasUnflushedChanges)
    }

    @Test
    fun flushAndCloseSession_withBaselineNeverOverwritesAnOriginEditedElsewhere() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("shared_close.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_close_conflict"), origin, modifiedMillis = 1_000L)
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher)
        val acquired = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/shared_close")).getOrThrow()
        val session = acquired.session
        File(session.workingFilePath).writeText("my edits")

        // A colleague saved the origin while it was open here; then Back flushes.
        connector.modifiedMillis = 5_000L
        origin.writeText("colleague edit")
        val result = coordinator.flushAndCloseSession(
            session,
            flushToOrigin = true,
            hasUnsavedChanges = true,
            baselineOriginModifiedMillis = acquired.originBaselineModifiedMillis,
        )

        val conflict = result.exceptionOrNull() as OriginChangedExternallyException
        assertEquals("colleague edit", origin.readText())
        assertTrue("session stays open for the conflict decision", lok.closedSessions.isEmpty())
        val copy = File(java.net.URI(conflict.outcome.conflict.conflictCopyUri.raw))
        assertEquals("my edits", copy.readText())

        // Unchanged origin: the same call writes and closes.
        connector.modifiedMillis = 1_000L
        origin.writeText("v1")
        coordinator.flushAndCloseSession(
            session,
            flushToOrigin = true,
            hasUnsavedChanges = true,
            baselineOriginModifiedMillis = 1_000L,
        ).getOrThrow()
        assertEquals("my edits", origin.readText())
        assertEquals(listOf(session.sessionId), lok.closedSessions)
    }

    @Test
    fun flushAndCloseSession_readOnlyRecoveredSessionKeepsItsRecoveryJournal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("now_locked.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_ro_recover"), origin, modifiedMillis = 10L, writable = false)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/now_locked")).getOrThrow().session
        assertTrue(session.isReadOnly)

        assertTrue(coordinator.flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = true).isSuccess)

        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journalDao.entries[session.sessionId.value]!!.state)
    }

    @Test
    fun releaseSessionInBackground_checkpointsThenClosesRecoverableWithoutBlockingCaller() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("swiped.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_swipe"), origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)
        val uri = DocumentUri("content://provider/document/swiped")
        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session
        val savesBefore = lok.saveWorkingCopyCount

        val job = coordinator.releaseSessionInBackground(session, checkpointPendingEdits = true, hasUnsavedChanges = true)
        // Nothing ran on the caller's thread: the work is queued on the I/O dispatcher.
        assertFalse(job.isCompleted)
        assertTrue(lok.closedSessions.isEmpty())

        job.join()
        assertEquals(savesBefore + 1, lok.saveWorkingCopyCount)
        assertEquals(listOf(session.sessionId), lok.closedSessions)
        val journal = journalDao.entries[session.sessionId.value]!!
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journal.state)
        assertTrue(journal.hasUnflushedChanges)
        assertEquals("v1", origin.readText())
    }

    @Test
    fun acquireAndOpenSession_waitsForPendingBackgroundReleaseOfSameDocument() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("reopen.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_reopen"), origin, modifiedMillis = 10L)
        val journalDao = InMemorySessionJournalDao()
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)
        val uri = DocumentUri("content://provider/document/reopen")
        val first = coordinator.acquireAndOpenSession(uri).getOrThrow().session
        File(first.workingFilePath).writeText("edits from first window")

        coordinator.releaseSessionInBackground(first, checkpointPendingEdits = true, hasUnsavedChanges = true)
        val reopened = coordinator.acquireAndOpenSession(uri).getOrThrow()

        // The reopen observed the finished release: old session closed, its edits recovered.
        assertEquals(listOf(first.sessionId), lok.closedSessions)
        assertTrue(reopened.recoveredFromCrash)
        assertEquals("edits from first window", File(reopened.session.workingFilePath).readText())
    }

    /** SAF-like origin whose modification time is controlled by the test, like a real DocumentsProvider. */
    /** Closes a changed document whose origin the app can still write later; returns the session. */
    private suspend fun closeForLaterWrite(coordinator: WorkingCopyCoordinator, uri: DocumentUri) =
        coordinator.acquireAndOpenSession(uri).getOrThrow().let { acquired ->
            File(acquired.session.workingFilePath).writeText("my edits")
            coordinator.flushAndCloseSession(
                acquired.session,
                flushToOrigin = true,
                hasUnsavedChanges = true,
                baselineOriginModifiedMillis = acquired.originBaselineModifiedMillis,
                mayWriteLater = true,
            ).getOrThrow()
            acquired.session
        }

    @Test
    fun closing_writesTheOriginAfterTheWindowIsGone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("later.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_later"), origin, modifiedMillis = 1_000L)
        connector.keepsWriteAccess = true
        connector.failWrites = true
        val journalDao = InMemorySessionJournalDao()
        val queued = mutableListOf<String>()
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(
            connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher, originWriteQueue = { queued += it },
        )
        val uri = DocumentUri("content://provider/document/later")
        val session = closeForLaterWrite(coordinator, uri)

        assertEquals("closed although the origin cannot be written yet", listOf(session.sessionId), lok.closedSessions)
        assertEquals(listOf(session.sessionId.value), queued)
        assertTrue(coordinator.finishOriginWrite(session.sessionId.value) is OriginWriteResult.Failed)
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_WRITING, journalDao.entries.getValue(session.sessionId.value).state)
        assertTrue("not offered as a recovery meanwhile", journalDao.listPendingRecoveries().isEmpty())

        connector.failWrites = false
        assertEquals(OriginWriteResult.Done, coordinator.finishOriginWrite(session.sessionId.value))
        assertEquals("my edits", origin.readText())
        assertTrue(journalDao.entries.isEmpty())
        assertFalse(File(session.workingFilePath).exists())
        assertEquals("nothing left to do", OriginWriteResult.Done, coordinator.finishOriginWrite(session.sessionId.value))
    }

    @Test
    fun documentOpenedAgain_isLeftToItsWindow_andGivenUpWritesBecomeRecoveries() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("again.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_again"), origin, modifiedMillis = 1_000L)
        connector.keepsWriteAccess = true
        connector.failWrites = true
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)
        val uri = DocumentUri("content://provider/document/again")
        val first = closeForLaterWrite(coordinator, uri)
        val reopened = coordinator.acquireAndOpenSession(uri).getOrThrow()
        assertTrue("the edits are still there", reopened.recoveredFromCrash)
        assertEquals(first.sessionId, reopened.session.sessionId)

        connector.failWrites = false
        assertEquals(OriginWriteResult.Done, coordinator.finishOriginWrite(first.sessionId.value))
        assertEquals("the open window decides", "v1", origin.readText())
        assertTrue(File(reopened.session.workingFilePath).exists())

        connector.failWrites = true
        coordinator.flushAndCloseSession(
            reopened.session,
            flushToOrigin = true,
            hasUnsavedChanges = true,
            baselineOriginModifiedMillis = reopened.originBaselineModifiedMillis,
            mayWriteLater = true,
        ).getOrThrow()
        coordinator.finishOriginWrite(first.sessionId.value)
        coordinator.giveUpOriginWrite(first.sessionId.value)
        assertEquals(1, journalDao.listPendingRecoveries().size)
    }

    @Test
    fun originChangedAfterClosing_isKeptAndTheEditsBecomeACopy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("race.odt").apply { writeText("v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_race"), origin, modifiedMillis = 1_000L)
        connector.keepsWriteAccess = true
        connector.failWrites = true
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)
        val session = closeForLaterWrite(coordinator, DocumentUri("content://provider/document/race"))
        coordinator.finishOriginWrite(session.sessionId.value)

        connector.failWrites = false
        connector.modifiedMillis = 9_000L
        origin.writeText("colleague edit")
        assertTrue(coordinator.finishOriginWrite(session.sessionId.value) is OriginWriteResult.ConflictKept)
        assertEquals("colleague edit", origin.readText())
        val kept = KeptCopyFiles.directory(connector).listFiles().orEmpty()
        assertEquals(listOf("my edits"), kept.map { it.readText() })
    }

    private class ClockedOriginConnector(
        private val rootDir: File,
        private val origin: File,
        var modifiedMillis: Long,
        private val writable: Boolean = true,
    ) : DocumentOriginConnector {
        var nextWriteStampMillis: Long = modifiedMillis
        var failWrites: Boolean = false
        var keepsWriteAccess: Boolean = false

        override fun keepsWriteAccess(uri: DocumentUri): Boolean = keepsWriteAccess

        override fun workingSessionsRootDir(): File = rootDir

        override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
            OriginFileMetadata(
                displayName = origin.name,
                mimeType = AndroidDocumentOriginConnector.mimeTypeForExtension(origin.extension),
                sizeBytes = origin.length(),
                lastModifiedMillis = modifiedMillis,
                isWritable = writable,
            ),
        )

        override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
            destinationFile.parentFile?.mkdirs()
            origin.copyTo(destinationFile, overwrite = true)
            destinationFile.length()
        }

        override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
            if (!writable) throw OriginNotWritableException(targetUri.raw)
            if (failWrites) throw java.io.IOException("ENOSPC")
            sourceFile.copyTo(origin, overwrite = true)
            modifiedMillis = nextWriteStampMillis
        }
    }

    private fun writePlainOdt(target: File, body: String) {
        OdfPackage.write(
            target,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml", "<office:document-content>$body</office:document-content>".toByteArray()),
                OdfPackage.Entry(
                    OdfPackage.MANIFEST_ENTRY,
                    OdfPackage.buildManifest("application/vnd.oasis.opendocument.text", listOf("content.xml")).toByteArray(),
                ),
            ),
        )
    }

    private fun entryNames(file: File): List<String> =
        java.util.zip.ZipFile(file).use { zip -> zip.entries().asSequence().map { it.name }.toList() }

    private fun assertSealedOdf(file: File) {
        val names = entryNames(file)
        assertEquals("mimetype", names.first())
        java.util.zip.ZipFile(file).use { zip ->
            assertEquals(java.util.zip.ZipEntry.STORED, zip.getEntry("mimetype").method)
            val contentBytes = zip.getInputStream(zip.getEntry("content.xml")).readBytes()
            assertFalse("Encrypted content.xml must not contain plaintext XML", contentBytes.decodeToString().contains("<office:document-content"))
            val manifest = zip.getInputStream(zip.getEntry(OdfPackage.MANIFEST_ENTRY)).readBytes().decodeToString()
            assertTrue(manifest.contains(OdfArchiveSealer.ODF_ALG_AES256_CBC))
        }
        assertTrue(OdfArchiveSealer.isSealed(file))
    }

    @Test
    fun passwordSealing_reEncryptsEveryEngineSaveBeforeItReachesTheOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("secret.odt").also { writePlainOdt(it, "v1") }
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_seal"), sourceFile)
        val lok = FakeLokGateway()
        // The engine always writes the document in plain ODF.
        val engineWrites = mutableListOf<File>()
        lok.onSaveWorkingCopy = { file -> engineWrites += file; writePlainOdt(file, "v2 edited") }
        val inspector = DocumentSecurityInspector(dispatcher)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher, inspector)
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session
        val workingFile = File(session.workingFilePath)

        coordinator.applyPasswordProtectionAndSave(session, "Pass#2026", sourceFile.lastModified()).getOrThrow()

        assertSealedOdf(sourceFile)
        assertSealedOdf(File(session.workingFilePath))
        val plain = inspector.decryptPasswordProtectedArchive(sourceFile, "Pass#2026").getOrThrow()
        assertTrue(plain.decodeToString().contains("v2 edited"))

        // Checkpoints stay sealed too.
        coordinator.checkpointWorkingCopy(session).getOrThrow()
        assertSealedOdf(File(session.workingFilePath))

        // The plaintext engine save never lands on the working copy (a process death between the
        // save and the reseal would otherwise leave the protected document readable on disk), and
        // its staging file is gone once sealed.
        assertEquals(2, engineWrites.size)
        assertTrue(engineWrites.none { it.canonicalPath == workingFile.canonicalPath })
        assertTrue(engineWrites.all { it.name.startsWith(WorkingCopyCoordinator.SEAL_STAGING_PREFIX) && !it.exists() })
    }

    @Test
    fun acquireAndOpenSession_sealedDocument_asksForPasswordAndHandsTheEngineThePlainPackage() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val inspector = DocumentSecurityInspector(dispatcher)
        val sourceFile = tempFolder.newFile("locked.odt")
        val plainSource = tempFolder.newFile("locked_plain.odt").also { writePlainOdt(it, "classified") }
        inspector.savePasswordProtectedArchive(plainSource, sourceFile, "open-sesame").getOrThrow()
        val sessionsDir = tempFolder.newFolder("sessions_locked")
        val connector = FileOriginConnector(sessionsDir, sourceFile)
        val lok = FakeLokGateway()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher, inspector)
        val uri = DocumentUri(sourceFile.toURI().toString())

        val missing = coordinator.acquireAndOpenSession(uri).exceptionOrNull()
        assertTrue(missing is DocumentPasswordRequiredException && !missing.wrongPassword)
        val wrong = coordinator.acquireAndOpenSession(uri, password = "guess").exceptionOrNull()
        assertTrue(wrong is DocumentPasswordRequiredException && wrong.wrongPassword)
        assertEquals(null, lok.bytesAtOpen)
        // Failed attempts leave no copies of the document behind.
        assertTrue(sessionsDir.listFiles().orEmpty().isEmpty())

        val session = coordinator.acquireAndOpenSession(uri, password = "open-sesame").getOrThrow().session
        val opened = File(tempFolder.root, "seen_by_engine.odt").apply { writeBytes(lok.bytesAtOpen!!) }
        assertTrue("content.xml" in entryNames(opened))
        // Sealed again as soon as the engine has loaded it, and future saves stay sealed.
        assertSealedOdf(File(session.workingFilePath))
        assertTrue(coordinator.isPasswordSealed(session.sessionId))

        // Removing password protection (G16) writes plain ODF back to origin and clears sealing state.
        lok.onSaveWorkingCopy = { file -> writePlainOdt(file, "unencrypted now") }
        coordinator.removePasswordProtectionAndSave(session, baselineOriginModifiedMillis = 0L).getOrThrow()
        assertFalse(coordinator.isPasswordSealed(session.sessionId))
        assertFalse(OdfArchiveSealer.isSealed(sourceFile))
        assertFalse(OdfArchiveSealer.isSealed(File(session.workingFilePath)))
    }

    @Test
    fun securityInspector_restoreGivesBackTheOriginalPackageAndKeepsOdfOrdering() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val inspector = DocumentSecurityInspector(dispatcher)
        val file = tempFolder.newFile("roundtrip.odt").also { writePlainOdt(it, "round trip") }
        val originalManifest = java.util.zip.ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry(OdfPackage.MANIFEST_ENTRY)).readBytes().decodeToString()
        }

        inspector.savePasswordProtectedArchive(file, file, "pw").getOrThrow()
        assertSealedOdf(file)
        // Sealing an already sealed package changes nothing.
        val sealedBytes = file.readBytes()
        inspector.savePasswordProtectedArchive(file, file, "pw").getOrThrow()
        assertTrue(sealedBytes.contentEquals(file.readBytes()))
        assertTrue(inspector.restorePasswordProtectedArchive(file, "nope").exceptionOrNull() is IncorrectArchivePasswordException)

        inspector.restorePasswordProtectedArchive(file, "pw").getOrThrow()
        assertEquals(listOf("mimetype", "content.xml", OdfPackage.MANIFEST_ENTRY), entryNames(file))
        java.util.zip.ZipFile(file).use { zip ->
            assertEquals(originalManifest, zip.getInputStream(zip.getEntry(OdfPackage.MANIFEST_ENTRY)).readBytes().decodeToString())
            assertTrue(zip.getInputStream(zip.getEntry("content.xml")).readBytes().decodeToString().contains("round trip"))
        }
        // A package without content.xml is not an OpenDocument file and is refused.
        val docx = tempFolder.newFile("other.docx").also {
            OdfPackage.writeEntries(it, listOf(OdfPackage.Entry("word/document.xml", "<w/>".toByteArray())))
        }
        assertTrue(inspector.savePasswordProtectedArchive(docx, docx, "pw").isFailure)
    }

    @Test
    fun flushAndCloseSession_cleansUpPlaintextTempFilesAndCleanSessionDirectory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("cleanup_target.odt").apply { writeText("v1") }
        val compareSrc = tempFolder.newFile("compare_src.odt").apply { writeText("compare") }
        val sessionsDir = tempFolder.newFolder("sessions_cleanup")
        val connector = FileOriginConnector(sessionsDir, null)
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session
        val workingFile = File(session.workingFilePath)
        val printPdf = coordinator.preparePrintablePdf(session).getOrThrow()
        val stagedCompare = coordinator.stageComparisonFile(
            DocumentUri(compareSrc.toURI().toString()),
            sessionId = session.sessionId,
        ).getOrThrow()
        assertTrue(workingFile.exists())
        assertTrue(printPdf.exists())
        assertTrue(File(stagedCompare.localFilePath).exists())

        coordinator.flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = false).getOrThrow()

        assertFalse("Clean session working copy must be removed on close", workingFile.exists())
        assertFalse("Print spool PDF must be removed on close", printPdf.exists())
        assertFalse("Session compare cache file must be removed on close", File(stagedCompare.localFilePath).exists())
    }

    @Test
    fun writeTemplate_writesTheTemplateFormatButNeverADocumentWithAPassword() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("template_source.odt").apply { writeText("document") }
        val fakeLok = FakeLokGateway(writeExportBytes = "template")
        fakeLok.onSaveWorkingCopy = { file -> writePlainOdt(file, "v1") }
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_template"), sourceFile)
        val coordinator =
            WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), fakeLok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session

        val target = File(tempFolder.root, "written.tmp")
        coordinator.writeTemplate(session, target).getOrThrow()
        assertEquals("ott", fakeLok.lastExportFilter)
        assertEquals("template", target.readText())

        coordinator.applyPasswordProtectionAndSave(session, "Pass#2026", sourceFile.lastModified()).getOrThrow()
        val refused = File(tempFolder.root, "refused.tmp")
        assertTrue(coordinator.writeTemplate(session, refused).isFailure)
        assertFalse(refused.exists())
    }

    @Test
    fun readingHeadingsOrText_leavesNoPlaintextCopyBehindEvenWhenItFails() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("outline.odt").apply { writeText("document") }
        val fakeLok = FakeLokGateway(writeExportBytes = "not an archive")
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_outline"), sourceFile)
        val coordinator =
            WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), fakeLok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session
        val workingFile = File(session.workingFilePath)
        val before = workingFile.readText()

        for (read in listOf(coordinator::readHeadings, coordinator::readText)) {
            fakeLok.lastTargetPath = null
            assertTrue(read(session).isFailure)
            assertEquals("odt", fakeLok.lastExportFilter)
            val copy = File(fakeLok.lastTargetPath!!)
            assertEquals(workingFile.parentFile, copy.parentFile)
            assertFalse(copy.exists())
        }
        assertEquals("the working copy is untouched", before, workingFile.readText())
    }

    @Test
    fun cleanupStaleTempArtifacts_purgesTempAndOrphansWhilePreservingRecoverableConflictsAndBackups() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_startup_gc")
        val printFile = File(sessionsDir, "print_spool/old_print.pdf").apply { parentFile!!.mkdirs(); writeText("%PDF-1.4") }
        val sentNow = File(sessionsDir, "share_outbox/a").apply { mkdirs() }
        val sentLongAgo = File(sessionsDir, "share_outbox/b").apply {
            mkdirs()
            setLastModified(System.currentTimeMillis() - 2 * ShareOutbox.KEEP_MILLIS)
        }
        val compareFile = File(sessionsDir, "compare_cache/old_compare.odt").apply { parentFile!!.mkdirs(); writeText("cmp") }
        val backupFile = File(sessionsDir, ".origin_write_backups/old.bak").apply { parentFile!!.mkdirs(); writeText("bak") }
        val conflictFile = File(sessionsDir, "conflicts/doc_conflict_1.odt").apply { parentFile!!.mkdirs(); writeText("keep") }
        val orphanSessionDir = File(sessionsDir, "orphan-session-id").apply { mkdirs(); File(this, "document.odt").writeText("old") }
        val recoverableSessionDir = File(sessionsDir, "recoverable-session-id").apply { mkdirs(); File(this, "document.odt").writeText("unsaved") }
        // Plaintext left behind by a process death between an engine save and its reseal.
        val leftoverStaging = File(recoverableSessionDir, "${WorkingCopyCoordinator.SEAL_STAGING_PREFIX}123.odt").apply { writeText("plain") }
        val leftoverOutline = File(recoverableSessionDir, "${WorkingCopyCoordinator.OUTLINE_PREFIX}123.odt").apply { writeText("plain") }
        val leftoverFormulaView = File(recoverableSessionDir, "${LokEngineGateway.FORMULA_VIEW_PREFIX}123.odt").apply { writeText("plain") }

        val journalDao = InMemorySessionJournalDao()
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "recoverable-session-id",
                originUriRaw = "content://doc/1",
                workingFilePath = File(recoverableSessionDir, "document.odt").absolutePath,
                displayName = "doc.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                originLastModifiedMillis = 10L,
                lastCheckpointMillis = 20L,
                hasUnflushedChanges = true,
            ),
        )
        val connector = FileOriginConnector(sessionsDir, null)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val removed = coordinator.cleanupStaleTempArtifacts()
        assertTrue(removed >= 3)
        assertFalse(printFile.exists())
        assertFalse(compareFile.exists())
        assertTrue("Another app may still be about to read it", sentNow.exists())
        assertFalse(sentLongAgo.exists())
        assertFalse(orphanSessionDir.exists())
        // A leftover origin backup may be the only intact copy of the original: moved, never deleted.
        assertFalse(backupFile.exists())
        val preserved = File(sessionsDir, "conflicts").listFiles().orEmpty().filter { "_previous_" in it.name }
        assertEquals(1, preserved.size)
        assertEquals("bak", preserved.single().readText())
        assertTrue("Conflict copies must be preserved", conflictFile.exists())
        assertTrue("Recoverable session working copy must be preserved", File(recoverableSessionDir, "document.odt").exists())
        assertFalse("Unsealed staging plaintext must be purged", leftoverStaging.exists())
        assertFalse(leftoverFormulaView.exists())
        assertFalse("A copy the headings were read from must go", leftoverOutline.exists())
    }

    @Test
    fun saving_keepsThePreviousContentUntilThePasswordProtectsTheDocument() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("history.odt").also { writePlainOdt(it, "before") }
        val before = origin.readBytes()
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_history"), origin, modifiedMillis = 100L)
        val lok = FakeLokGateway().apply { onSaveWorkingCopy = { writePlainOdt(it, "after") } }
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher)
        val uri = DocumentUri("content://provider/document/history.odt")
        val versions = DocumentVersionFiles(connector)
        val session = coordinator.acquireAndOpenSession(uri).getOrThrow().session

        connector.nextWriteStampMillis = 200L
        coordinator.saveToOriginWithConflictCheck(session, 100L).getOrThrow()
        val kept = versions.list(uri).single()
        assertEquals(100L, kept.savedAtEpochMillis)
        assertTrue(before.contentEquals(versions.file(uri, kept).readBytes()))

        connector.nextWriteStampMillis = 300L
        coordinator.applyPasswordProtectionAndSave(session, "secret-123", 200L).getOrThrow()
        assertTrue("no readable version may outlive the encryption", versions.list(uri).isEmpty())
    }

    @Test
    fun sheetTabColors_ofADocumentWithAPassword_areTheOnesSealedLast() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        fun writeOds(target: File, color: String) = ZipOutputStream(target.outputStream()).use { zip ->
            for ((name, text) in listOf(
                "mimetype" to "application/vnd.oasis.opendocument.spreadsheet",
                "content.xml" to """<c><style name="ta1"/><table-properties tab-color="$color"/><table name="Sales" style-name="ta1"/></c>""",
            )) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        val origin = tempFolder.newFile("book.ods").also { writeOds(it, "#111111") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_colors"), origin, modifiedMillis = 100L)
        val lok = FakeLokGateway().apply { onSaveWorkingCopy = { writeOds(it, "#222222") } }
        fun coordinator() = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher)
        val uri = DocumentUri("content://provider/document/book.ods")
        val first = coordinator()
        val session = first.acquireAndOpenSession(uri).getOrThrow().session
        assertEquals(mapOf("Sales" to "#111111"), first.readSheetTabColors(session))

        first.applyPasswordProtectionAndSave(session, "secret-123", 100L).getOrThrow()
        assertEquals(mapOf("Sales" to "#222222"), first.readSheetTabColors(session))

        val second = coordinator()
        val reopened = second.acquireAndOpenSession(uri, password = "secret-123").getOrThrow().session
        assertEquals(mapOf("Sales" to "#222222"), second.readSheetTabColors(reopened))
        assertSealedOdf(File(reopened.workingFilePath))
    }

    @Test
    fun applyPasswordProtectionAndSave_thatDoesNotReachTheOrigin_leavesTheWorkingCopyAsItWas() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("offline.odt").also { writePlainOdt(it, "v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_offline_enc"), origin, modifiedMillis = 100L)
        val offline = object : DocumentOriginConnector by connector {
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> =
                Result.failure(java.io.IOException("offline"))
        }
        val lok = FakeLokGateway().apply { onSaveWorkingCopy = { writePlainOdt(it, "by the engine") } }
        val coordinator = WorkingCopyCoordinator(offline, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/offline.odt")).getOrThrow().session
        val workingFile = File(session.workingFilePath)
        val before = workingFile.readBytes()

        assertTrue(coordinator.applyPasswordProtectionAndSave(session, "secret-123", 100L).isFailure)
        assertFalse(coordinator.isPasswordSealed(session.sessionId))
        assertTrue("could be shared without the password", before.contentEquals(workingFile.readBytes()))
        val left = workingFile.parentFile!!.list().orEmpty().filter { it.startsWith(WorkingCopyCoordinator.SEAL_STAGING_PREFIX) }
        assertEquals(emptyList<String>(), left)
    }

    @Test
    fun applyPasswordProtectionAndSave_nonOdfFailsAndRollsBackSoLaterSavesStillSucceed() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("memo.docx").apply { writeText("plain-docx-v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_docx_enc"), origin, modifiedMillis = 100L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)

        val session = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/memo.docx"))
            .getOrThrow().session
        val encryptRes = coordinator.applyPasswordProtectionAndSave(session, "secret-123", baselineOriginModifiedMillis = 100L)
        assertTrue(encryptRes.isFailure)
        assertFalse("Failed non-ODF encryption must not leave sealing enabled", coordinator.isPasswordSealed(session.sessionId))

        // Subsequent plain save must still succeed normally!
        File(session.workingFilePath).writeText("plain-docx-v2")
        connector.nextWriteStampMillis = 200L
        assertTrue(coordinator.saveToOrigin(session).isSuccess)
        assertEquals("plain-docx-v2", origin.readText())
    }

    @Test
    fun acquireAndOpenSession_quarantinesCrashingStateOpeningRecoveryAndOpensFreshOrigin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_crash_loop")
        val origin = tempFolder.newFile("report.odt").apply { writeText("clean-origin") }
        val originUri = DocumentUri("content://provider/document/report.odt")
        val brokenDir = File(sessionsDir, "poisoned-session").apply { mkdirs() }
        val brokenFile = File(brokenDir, "document.odt").apply { writeText("corrupt-sigsegv-bytes") }
        val journalDao = InMemorySessionJournalDao().apply {
            upsert(
                SessionJournalEntity(
                    sessionId = "poisoned-session",
                    originUriRaw = originUri.raw,
                    workingFilePath = brokenFile.absolutePath,
                    displayName = origin.name,
                    mimeType = "application/vnd.oasis.opendocument.text",
                    state = WorkingCopyCoordinator.STATE_OPENING,
                    originLastModifiedMillis = 1_000L,
                    lastCheckpointMillis = 2_000L,
                    hasUnflushedChanges = true,
                ),
            )
        }
        val connector = ClockedOriginConnector(sessionsDir, origin, modifiedMillis = 3_000L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, FakeLokGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(originUri).getOrThrow()

        assertFalse("STATE_OPENING crash loop must not be re-recovered", acquired.recoveredFromCrash)
        assertEquals("clean-origin", File(acquired.session.workingFilePath).readText())
        assertFalse("poisoned-session" in journalDao.entries)
        assertFalse("Poisoned working directory should be deleted", brokenDir.exists())
        // One crash does not prove the file broken: its unsaved edits are set aside, never deleted.
        val kept = File(java.net.URI(acquired.quarantinedRecoveryCopy!!.raw))
        assertEquals("corrupt-sigsegv-bytes", kept.readText())
        assertEquals(File(sessionsDir, "conflicts").canonicalPath, kept.parentFile?.canonicalPath)
    }

    @Test
    fun acquireAndOpenSession_fallsBackToFreshOriginWhenRecoveredCopyFailsToLoad() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_bad_recovery")
        val origin = tempFolder.newFile("slides.odp").apply { writeText("healthy-origin") }
        val originUri = DocumentUri("content://provider/document/slides.odp")
        val brokenDir = File(sessionsDir, "bad-recovered").apply { mkdirs() }
        val brokenFile = File(brokenDir, "document.odp").apply { writeText("truncated-zip") }
        val journalDao = InMemorySessionJournalDao().apply {
            upsert(
                SessionJournalEntity(
                    sessionId = "bad-recovered",
                    originUriRaw = originUri.raw,
                    workingFilePath = brokenFile.absolutePath,
                    displayName = origin.name,
                    mimeType = "application/vnd.oasis.opendocument.presentation",
                    state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                    originLastModifiedMillis = 1_000L,
                    lastCheckpointMillis = 2_000L,
                    hasUnflushedChanges = true,
                ),
            )
        }
        val lok = object : LokEngineGateway by FakeLokGateway() {
            override suspend fun openSession(
                sessionId: SessionId,
                workingFilePath: String,
                displayName: String,
                mimeType: String,
                originUriRaw: String,
                password: String?,
                readOnly: Boolean,
            ): Result<DocumentSession> {
                if (sessionId.value == "bad-recovered") {
                    return Result.failure(IllegalStateException("Corrupt recovered archive"))
                }
                return FakeLokGateway().openSession(
                    sessionId, workingFilePath, displayName, mimeType, originUriRaw, password, readOnly,
                )
            }
        }
        val connector = ClockedOriginConnector(sessionsDir, origin, modifiedMillis = 4_000L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)

        val acquired = coordinator.acquireAndOpenSession(originUri).getOrThrow()

        assertFalse(acquired.recoveredFromCrash)
        assertEquals("healthy-origin", File(acquired.session.workingFilePath).readText())
        assertFalse("bad-recovered" in journalDao.entries)
        assertFalse(brokenDir.exists())
    }

    @Test
    fun acquireAndOpenSession_recoveredEngineEncryptedDocument_preservesEditsAcrossPasswordPromptAndRetry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_recover_pw")
        val origin = tempFolder.newFile("secret_native.odt").apply { writeText("old-origin") }
        val originUri = DocumentUri("content://provider/document/secret_native.odt")
        val recoveredDir = File(sessionsDir, "recover-pw-session").apply { mkdirs() }
        val recoveredFile = File(recoveredDir, "document.odt").apply { writeText("unsaved-encrypted-edits") }
        val journalDao = InMemorySessionJournalDao().apply {
            upsert(
                SessionJournalEntity(
                    sessionId = "recover-pw-session",
                    originUriRaw = originUri.raw,
                    workingFilePath = recoveredFile.absolutePath,
                    displayName = origin.name,
                    mimeType = "application/vnd.oasis.opendocument.text",
                    state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                    originLastModifiedMillis = 1_000L,
                    lastCheckpointMillis = 2_000L,
                    hasUnflushedChanges = true,
                ),
            )
        }
        val delegate = FakeLokGateway()
        val lok = object : LokEngineGateway by delegate {
            override suspend fun openSession(
                sessionId: SessionId,
                workingFilePath: String,
                displayName: String,
                mimeType: String,
                originUriRaw: String,
                password: String?,
                readOnly: Boolean,
            ): Result<DocumentSession> = when (password) {
                null -> Result.failure(DocumentPasswordRequiredException(isToModify = false, wrongPassword = false))
                "correct-pw" -> delegate.openSession(
                    sessionId, workingFilePath, displayName, mimeType, originUriRaw, password, readOnly,
                )
                else -> Result.failure(DocumentPasswordRequiredException(isToModify = false, wrongPassword = true))
            }
        }
        val connector = ClockedOriginConnector(sessionsDir, origin, modifiedMillis = 1_000L)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher)

        // 1st attempt (no password): must ask for password without leaving STATE_OPENING behind.
        val missing = coordinator.acquireAndOpenSession(originUri).exceptionOrNull()
        assertTrue(missing is DocumentPasswordRequiredException && !missing.wrongPassword)
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journalDao.entries.getValue("recover-pw-session").state)
        assertTrue(journalDao.entries.getValue("recover-pw-session").hasUnflushedChanges)
        assertTrue(recoveredFile.exists())

        // 2nd attempt (wrong password): still preserves the recovered copy and journal.
        val wrong = coordinator.acquireAndOpenSession(originUri, password = "wrong").exceptionOrNull()
        assertTrue(wrong is DocumentPasswordRequiredException && wrong.wrongPassword)
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journalDao.entries.getValue("recover-pw-session").state)
        assertTrue(recoveredFile.exists())

        // 3rd attempt (right password): recovers the unsaved edits instead of quarantining them.
        val acquired = coordinator.acquireAndOpenSession(originUri, password = "correct-pw").getOrThrow()
        assertTrue(acquired.recoveredFromCrash)
        assertEquals(SessionId("recover-pw-session"), acquired.session.sessionId)
        assertEquals("unsaved-encrypted-edits", File(acquired.session.workingFilePath).readText())
        assertEquals(WorkingCopyCoordinator.STATE_ACTIVE, journalDao.entries.getValue("recover-pw-session").state)
    }

    @Test
    fun acquireAndOpenSession_cancelledMidLoadOnRecoveredSealedCopy_resealsAndKeepsRecovery() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val inspector = DocumentSecurityInspector(dispatcher)
        val sessionsDir = tempFolder.newFolder("sessions_recover_cancel")
        val origin = tempFolder.newFile("sealed_origin.odt").also { writePlainOdt(it, "origin-v1") }
        val originUri = DocumentUri(origin.toURI().toString())
        val recoveredDir = File(sessionsDir, "recover-sealed").apply { mkdirs() }
        val plainRecovered = tempFolder.newFile("plain_recovered.odt").also { writePlainOdt(it, "unsaved-secret-v2") }
        val recoveredFile = File(recoveredDir, "document.odt")
        inspector.savePasswordProtectedArchive(plainRecovered, recoveredFile, "vault-pw").getOrThrow()

        val journalDao = InMemorySessionJournalDao().apply {
            upsert(
                SessionJournalEntity(
                    sessionId = "recover-sealed",
                    originUriRaw = originUri.raw,
                    workingFilePath = recoveredFile.absolutePath,
                    displayName = origin.name,
                    mimeType = "application/vnd.oasis.opendocument.text",
                    state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                    originLastModifiedMillis = 1_000L,
                    lastCheckpointMillis = 2_000L,
                    hasUnflushedChanges = true,
                ),
            )
        }
        val openEntered = CompletableDeferred<Unit>()
        val openRelease = CompletableDeferred<Unit>()
        var failOrBlock = true
        val delegate = FakeLokGateway()
        val lok = object : LokEngineGateway by delegate {
            override suspend fun openSessionFromSource(
                sessionId: SessionId,
                workingFilePath: String,
                loadFilePath: String,
                displayName: String,
                mimeType: String,
                originUriRaw: String,
                password: String?,
                readOnly: Boolean,
            ): Result<DocumentSession> {
                if (failOrBlock) {
                    openEntered.complete(Unit)
                    openRelease.await()
                }
                return delegate.openSessionFromSource(
                    sessionId, workingFilePath, loadFilePath, displayName, mimeType, originUriRaw, password, readOnly,
                )
            }
        }
        val connector = FileOriginConnector(sessionsDir, origin)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), journalDao, lok, dispatcher, inspector)

        val openJob = launch(dispatcher) {
            coordinator.acquireAndOpenSession(originUri, password = "vault-pw")
        }
        openEntered.await()
        openJob.cancel()
        openJob.join()

        // Must never leave plaintext on disk or STATE_OPENING in the journal.
        assertSealedOdf(recoveredFile)
        assertEquals(WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED, journalDao.entries.getValue("recover-sealed").state)
        assertTrue(journalDao.entries.getValue("recover-sealed").hasUnflushedChanges)

        // Subsequent open recovers the sealed edits cleanly.
        failOrBlock = false
        val reopened = coordinator.acquireAndOpenSession(originUri, password = "vault-pw").getOrThrow()
        assertTrue(reopened.recoveredFromCrash)
        assertSealedOdf(File(reopened.session.workingFilePath))
        val plain = inspector.decryptPasswordProtectedArchive(File(reopened.session.workingFilePath), "vault-pw").getOrThrow()
        assertTrue(plain.decodeToString().contains("unsaved-secret-v2"))
    }

    @Test
    fun cleanupStaleTempArtifacts_failsClosedWhenJournalQueryThrows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_fail_closed")
        val printFile = File(sessionsDir, "print_spool/stale.pdf").apply { parentFile!!.mkdirs(); writeText("%PDF-1.4") }
        val recoverableDir = File(sessionsDir, "keep-me").apply { mkdirs(); File(this, "document.odt").writeText("unsaved") }
        val otherDir = File(sessionsDir, "also-untouched").apply { mkdirs(); File(this, "document.odt").writeText("maybe") }

        val brokenJournalDao = object : SessionJournalDao by InMemorySessionJournalDao() {
            override suspend fun findRecoverableSessionIds(): List<String> {
                throw IllegalStateException("SQLite database busy")
            }
        }
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, null),
            InMemoryRecentDocumentDao(),
            brokenJournalDao,
            FakeLokGateway(),
            dispatcher,
        )

        val removed = coordinator.cleanupStaleTempArtifacts()
        assertEquals(1, removed)
        assertFalse("Temp print spool can still be purged", printFile.exists())
        assertTrue("Recoverable directory must not be deleted when journal fails", recoverableDir.exists())
        assertTrue("No session directory may be deleted when journal fails", otherDir.exists())
    }

    @Test
    fun cleanupStaleTempArtifacts_skipsLiveOpeningSessionDirectory() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_live_race")
        val origin = tempFolder.newFile("racing.odt").apply { writeText("origin-bytes") }
        val originUri = DocumentUri(origin.toURI().toString())
        val openEntered = CompletableDeferred<Unit>()
        val openRelease = CompletableDeferred<Unit>()
        val delegate = FakeLokGateway()
        var liveWorkingFilePath: String? = null
        val lok = object : LokEngineGateway by delegate {
            override suspend fun openSession(
                sessionId: SessionId,
                workingFilePath: String,
                displayName: String,
                mimeType: String,
                originUriRaw: String,
                password: String?,
                readOnly: Boolean,
            ): Result<DocumentSession> {
                liveWorkingFilePath = workingFilePath
                openEntered.complete(Unit)
                openRelease.await()
                return delegate.openSession(
                    sessionId, workingFilePath, displayName, mimeType, originUriRaw, password, readOnly,
                )
            }
        }
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, origin),
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            dispatcher,
        )

        val openDeferred = launch(dispatcher) {
            coordinator.acquireAndOpenSession(originUri).getOrThrow()
        }
        openEntered.await()
        // Startup cleanup runs while the fresh session is still opening (not yet recoverable).
        val removed = coordinator.cleanupStaleTempArtifacts()
        assertEquals(0, removed)
        assertTrue("Live opening session file must survive cleanup", File(liveWorkingFilePath!!).exists())

        openRelease.complete(Unit)
        openDeferred.join()
    }

    @Test
    fun applyPasswordProtectionAndSave_and_writeWorkingCopyToOrigin_preserveConflictOnExternalEdit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("shared_sec.odt").also { writePlainOdt(it, "v1") }
        val connector = ClockedOriginConnector(tempFolder.newFolder("sessions_sec_conflict"), origin, modifiedMillis = 1_000L)
        val lok = FakeLokGateway().apply {
            onSaveWorkingCopy = { file -> writePlainOdt(file, "local-edits") }
        }
        val inspector = DocumentSecurityInspector(dispatcher)
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), lok, dispatcher, inspector)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri("content://provider/document/shared_sec.odt")).getOrThrow()
        val session = acquired.session

        // External collaborator edits the origin.
        origin.writeText("colleague-version")
        connector.modifiedMillis = 5_000L

        // Signed/raw write detects conflict and leaves origin untouched.
        val signedOutcome = coordinator.writeWorkingCopyToOrigin(session, baselineOriginModifiedMillis = 1_000L).getOrThrow()
        assertTrue(signedOutcome is SaveOriginOutcome.ConflictPreserved)
        assertEquals("colleague-version", origin.readText())

        // Encrypted save also detects conflict, keeps origin untouched, and seals the conflict copy.
        val encryptedOutcome = coordinator.applyPasswordProtectionAndSave(
            session = session,
            password = "Pass#2026",
            baselineOriginModifiedMillis = 1_000L,
        ).getOrThrow()
        assertTrue(encryptedOutcome is SaveOriginOutcome.ConflictPreserved)
        assertEquals("colleague-version", origin.readText())
        val conflictFile = File(java.net.URI((encryptedOutcome as SaveOriginOutcome.ConflictPreserved).conflict.conflictCopyUri.raw))
        assertSealedOdf(conflictFile)
    }

    @Test
    fun preparePrintablePdf_failsInFullLokModeWhenExportFailsOrProducesInvalidPdf() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("printable.odt").apply { writeText("doc") }
        val sessionsDir = tempFolder.newFolder("sessions_print_fail")
        val delegate = FakeLokGateway()
        var failSave = true
        val lok = object : LokEngineGateway by delegate {
            override suspend fun openSession(
                sessionId: SessionId,
                workingFilePath: String,
                displayName: String,
                mimeType: String,
                originUriRaw: String,
                password: String?,
                readOnly: Boolean,
            ): Result<DocumentSession> = delegate.openSession(
                sessionId, workingFilePath, displayName, mimeType, originUriRaw, password, readOnly,
            ).map { it.copy(runtimeMode = com.libreproject.core.model.EngineRuntimeMode.FULL_LIBREOFFICE_KIT) }

            override suspend fun saveWorkingCopy(
                sessionId: SessionId,
                exportFormatFilter: String?,
                targetPath: String?,
            ): Result<Unit> = if (failSave) {
                Result.failure(java.io.IOException("LOK PDF filter failed"))
            } else {
                // Succeeds without writing a valid %PDF- file
                if (targetPath != null) File(targetPath).writeText("NOT-A-PDF")
                Result.success(Unit)
            }
        }
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, origin),
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            lok,
            dispatcher,
        )
        val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session

        assertTrue(coordinator.preparePrintablePdf(session).isFailure)
        failSave = false
        assertTrue(coordinator.preparePrintablePdf(session).isFailure)
    }

    @Test
    fun exportWorkingCopy_failsInsteadOfCopyingWorkingFileWhenEngineProducesNoOutput() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("source.odt").apply { writeText("raw-odt-bytes") }
        val exportTarget = tempFolder.newFile("target.pdf").apply { writeText("existing-target") }
        val sessionsDir = tempFolder.newFolder("sessions_export_missing")
        // FakeLokGateway with writeExportBytes = null returns success without writing targetPath.
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, null),
            InMemoryRecentDocumentDao(),
            InMemorySessionJournalDao(),
            FakeLokGateway(writeExportBytes = null),
            dispatcher,
        )
        val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session

        val result = coordinator.exportWorkingCopy(
            session = session,
            targetUri = DocumentUri(exportTarget.toURI().toString()),
            formatFilter = "pdf",
        )
        assertTrue(result.isFailure)
        assertEquals("existing-target", exportTarget.readText())
    }

    @Test
    fun saveToOriginWithConflictCheck_refreshesRecentDocumentFileSizeWhilePreservingPin() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("notes.odt").apply { writeBytes(ByteArray(600) { 1 }) }
        val originUri = DocumentUri(origin.toURI().toString())
        val sessionsDir = tempFolder.newFolder("sessions_recent_size_save")
        val recentDao = InMemoryRecentDocumentDao()
        val lok = FakeLokGateway().apply {
            onSaveWorkingCopy = { workingFile ->
                workingFile.writeBytes(ByteArray(12_288) { 2 })
            }
        }
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, origin),
            recentDao,
            InMemorySessionJournalDao(),
            lok,
            dispatcher,
        )

        val acquired = coordinator.acquireAndOpenSession(originUri).getOrThrow()
        recentDao.setPinned(originUri.raw, pinned = true)
        assertEquals(600L, recentDao.observeAll().first().single().fileSizeBytes)

        val outcome = coordinator.saveToOriginWithConflictCheck(
            session = acquired.session,
            baselineOriginModifiedMillis = acquired.originBaselineModifiedMillis,
        ).getOrThrow()

        assertTrue(outcome is SaveOriginOutcome.Saved)
        val updatedRecent = recentDao.observeAll().first().single()
        assertEquals(12_288L, updatedRecent.fileSizeBytes)
        assertTrue(updatedRecent.isPinned)
    }

    @Test
    fun flushAndCloseSession_refreshesRecentDocumentFileSizeOnOriginFlush() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("close_flush.odt").apply { writeBytes(ByteArray(512) { 3 }) }
        val originUri = DocumentUri(origin.toURI().toString())
        val sessionsDir = tempFolder.newFolder("sessions_recent_size_close")
        val recentDao = InMemoryRecentDocumentDao()
        val lok = FakeLokGateway().apply {
            onSaveWorkingCopy = { workingFile ->
                workingFile.writeBytes(ByteArray(9_216) { 4 })
            }
        }
        val coordinator = WorkingCopyCoordinator(
            FileOriginConnector(sessionsDir, origin),
            recentDao,
            InMemorySessionJournalDao(),
            lok,
            dispatcher,
        )

        val acquired = coordinator.acquireAndOpenSession(originUri).getOrThrow()
        assertEquals(512L, recentDao.observeAll().first().single().fileSizeBytes)

        coordinator.flushAndCloseSession(
            session = acquired.session,
            flushToOrigin = true,
            hasUnsavedChanges = true,
        ).getOrThrow()

        assertEquals(9_216L, recentDao.observeAll().first().single().fileSizeBytes)
    }

    @Test
    fun removingAnOpenDocumentFromRecents_keepsItsUriPermissionUntilTheSessionClosesCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("open_while_removed.odt").apply { writeText("body") }
        val originUri = DocumentUri(origin.toURI().toString())
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_release"), origin)
        val released = connector.releasedUris
        val recentDao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, FakeLokGateway(), dispatcher)
        val store = RecentDocumentsStore(recentDao, journalDao, connector, dispatcher)
        val session = coordinator.acquireAndOpenSession(originUri).getOrThrow().session

        store.remove(originUri)
        assertTrue("Recents entry removed", recentDao.observeAll().first().isEmpty())
        assertTrue("An open document must keep the permission it needs to save", released.isEmpty())

        coordinator.flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = false).getOrThrow()
        assertEquals(listOf(originUri), released)
    }

    @Test
    fun closingADocumentStillInRecents_keepsItsUriPermission() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("kept.odt").apply { writeText("body") }
        val connector = FileOriginConnector(tempFolder.newFolder("sessions_keep"), origin)
        val released = connector.releasedUris
        val coordinator = WorkingCopyCoordinator(connector, InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), FakeLokGateway(), dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session

        coordinator.flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = false).getOrThrow()
        assertTrue(released.isEmpty())
    }

    @Test
    fun encryptedPdf_isOnlyHandedOverWhenTheEngineEncryptedIt() = runTest {
        val origin = tempFolder.newFile("secret_report.odt").apply { writeText("text") }
        val sessionsDir = tempFolder.newFolder("sessions_pdf_password")
        val target = File(tempFolder.root, "secret_report.pdf")
        suspend fun exportWith(pdf: String): Pair<Result<Unit>, Result<SharedFile>> {
            val coordinator = WorkingCopyCoordinator(
                FileOriginConnector(sessionsDir),
                InMemoryRecentDocumentDao(),
                InMemorySessionJournalDao(),
                FakeLokGateway(writeExportBytes = pdf),
                StandardTestDispatcher(testScheduler),
            )
            val session = coordinator.acquireAndOpenSession(DocumentUri(origin.toURI().toString())).getOrThrow().session
            val options = PdfExportOptions(password = "pw")
            return coordinator.exportWorkingCopy(session, DocumentUri(target.toURI().toString()), "pdf", options) to
                coordinator.prepareSharedPdf(session, options)
        }

        val (plainExport, plainShare) = exportWith("%PDF-1.7 /Encrypt trailer << /Root 1 0 R >> %%EOF")
        assertTrue(plainExport.isFailure)
        assertTrue(plainShare.isFailure)
        assertFalse(target.exists())
        assertTrue("No unprotected copy stays behind", File(sessionsDir, ShareOutbox.DIR).listFiles().isNullOrEmpty())

        val (export, share) = exportWith("%PDF-1.7 trailer << /Root 1 0 R /Encrypt 9 0 R >> %%EOF")
        export.getOrThrow()
        assertTrue(target.isFile)
        assertEquals("secret_report.pdf", share.getOrThrow().file.name)
        assertTrue(share.getOrThrow().needsPassword)
    }

    @Test
    fun acquireAndOpenSession_opensPendingRecoveryReadOnlyWhenOriginPermissionIsLost_andRecoveryInboxCanExportIt() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("sessions_lost_grant")
        val lostOriginUri = DocumentUri("content://com.messenger/attachments/note.odt")
        val recoveryDir = File(sessionsDir, "lost-grant-session").apply { mkdirs() }
        val recoveryFile = File(recoveryDir, "document-lostgran.odt").apply { writeText("unsaved messenger edits") }

        val journalDao = InMemorySessionJournalDao()
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "lost-grant-session",
                originUriRaw = lostOriginUri.raw,
                workingFilePath = recoveryFile.absolutePath,
                displayName = "note.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                originLastModifiedMillis = 123L,
                lastCheckpointMillis = 456L,
                hasUnflushedChanges = true,
            ),
        )

        val exportedTarget = tempFolder.newFile("exported_recovery.odt")
        val deniedConnector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> =
                Result.failure(SecurityException("Permission Denial: reading $uri"))
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> =
                Result.failure(SecurityException("Permission Denial"))
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(File(java.net.URI(targetUri.raw)), overwrite = true)
            }
        }

        val recentDao = InMemoryRecentDocumentDao()
        val coordinator = WorkingCopyCoordinator(deniedConnector, recentDao, journalDao, FakeLokGateway(), dispatcher)

        val acquired = coordinator.acquireAndOpenSession(lostOriginUri).getOrThrow()
        assertTrue(acquired.recoveredFromCrash)
        assertFalse(acquired.isOriginWritable)
        assertTrue(acquired.session.isReadOnly)
        assertEquals("note.odt", acquired.session.displayName)

        val keptStore = KeptDocumentsStore(deniedConnector, recentDao, journalDao, dispatcher)
        assertEquals(1, keptStore.listPendingRecoveries().size)
        keptStore.exportPendingRecovery("lost-grant-session", DocumentUri(exportedTarget.toURI().toString())).getOrThrow()
        assertEquals("unsaved messenger edits", exportedTarget.readText())
        assertTrue(keptStore.listPendingRecoveries().isEmpty())
        assertFalse(recoveryFile.exists())
    }

    private class FakeLokGateway(
        private val writeExportBytes: String? = null,
    ) : LokEngineGateway {
        var lastExportFilter: String? = null
        var lastTargetPath: String? = null

        /** Runs on every working-copy save (no target path), like the engine rewriting the file. */
        var onSaveWorkingCopy: ((File) -> Unit)? = null
        val workingPaths = mutableMapOf<SessionId, String>()

        /** The working copy's bytes as the engine found them when loading it. */
        var bytesAtOpen: ByteArray? = null
        override val events: Flow<LokCallbackEvent> = emptyFlow()

        override suspend fun openSession(
            sessionId: SessionId,
            workingFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> = openSessionFromSource(
            sessionId = sessionId,
            workingFilePath = workingFilePath,
            loadFilePath = workingFilePath,
            displayName = displayName,
            mimeType = mimeType,
            originUriRaw = originUriRaw,
            password = password,
            readOnly = readOnly,
        )

        override suspend fun openSessionFromSource(
            sessionId: SessionId,
            workingFilePath: String,
            loadFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> = Result.success(Unit).map {
            workingPaths[sessionId] = workingFilePath
            bytesAtOpen = File(loadFilePath).readBytes()
        }.map {
            DocumentSession(
                sessionId = sessionId,
                primaryViewId = ViewId(0),
                originUri = DocumentUri(originUriRaw),
                workingFilePath = workingFilePath,
                displayName = displayName,
                mimeType = mimeType,
                family = DocumentFamily.WRITER,
                pageOrPartCount = 1,
                currentPartIndex = 0,
                parts = listOf(DocumentPart(0, "Page 1", "h0")),
                documentSizeTwips = TwipRect.A4_PAGE,
                isReadOnly = readOnly,
                isModified = false,
                signatureState = SignatureState.NONE,
            )
        }

        val closedSessions = mutableListOf<SessionId>()
        var saveWorkingCopyCount = 0
        override suspend fun closeSession(sessionId: SessionId) {
            closedSessions += sessionId
        }
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = Result.success(Unit)
        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: List<TwipRect>) = Unit
        override suspend fun postUnoCommand(sessionId: SessionId, viewId: ViewId, command: UnoCommand, args: Map<String, UnoArgValue>, notifyWhenFinished: Boolean) = Unit
        override suspend fun postTouchEvent(sessionId: SessionId, viewId: ViewId, action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip, clickCount: Int, modifiers: Int) = Unit
        override suspend fun postImeExtTextInput(sessionId: SessionId, viewId: ViewId, phase: LokEngineGateway.ImeCompositionPhase, text: String) = Unit
        override suspend fun postKeyEvent(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.KeyAction, charCode: Int, keyCode: Int) = Unit
        override suspend fun sendJsDialogAction(sessionId: SessionId, viewId: ViewId, dialogId: String, widgetId: String, action: String, data: String?, widgetType: String) = Unit
        override suspend fun saveWorkingCopy(sessionId: SessionId, exportFormatFilter: String?, targetPath: String?): Result<Unit> {
            saveWorkingCopyCount++
            lastExportFilter = exportFormatFilter
            lastTargetPath = targetPath
            if (writeExportBytes != null && targetPath != null) {
                File(targetPath).writeText(writeExportBytes)
            }
            // An engine copy save (no export filter) lands in the working file, or in the sealing
            // staging file when the session is password-sealed.
            if (exportFormatFilter == null) (targetPath ?: workingPaths[sessionId])?.let { onSaveWorkingCopy?.invoke(File(it)) }
            return Result.success(Unit)
        }
        override suspend fun trimNativeMemory(level: Int) = Unit
    }
}
