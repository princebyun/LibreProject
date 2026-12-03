package com.libreproject.core.data

import android.hardware.HardwareBuffer
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.lok.LokCallbackEvent
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentPart
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TileKey
import com.libreproject.core.model.Twip
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkingCopyCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun acquireAndOpenSession_copiesToSandboxAndPersistsRecentAndJournal() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("proposal.odt").apply { writeText("sample payload") }
        val connector = FakeOriginConnector(tempFolder.newFolder("sessions"), sourceFile)
        val recentDao = InMemoryRecentDao()
        val journalDao = InMemoryJournalDao()
        val fakeLok = FakeLokGateway()

        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, fakeLok, dispatcher)

        val acquired = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow()
        assertFalse(acquired.recoveredFromCrash)
        assertTrue(File(acquired.session.workingFilePath).exists())
        assertEquals(1, coordinator.observeRecentDocuments().first().size)
        assertEquals(WorkingCopyCoordinator.STATE_ACTIVE, journalDao.entries.values.first().state)
    }

    @Test
    fun acquireAndOpenSession_resumesUnflushedWorkingCopyAfterProcessDeath() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("notes.odt").apply { writeText("original") }
        val sessionsDir = tempFolder.newFolder("sessions_recover")
        val recoveredWorking = File(sessionsDir, "recovered_doc.odt").apply { writeText("unsaved edits") }

        val connector = FakeOriginConnector(sessionsDir, sourceFile)
        val recentDao = InMemoryRecentDao()
        val journalDao = InMemoryJournalDao()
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
        val connector = FakeOriginConnector(sessionsDir, null)
        val creator = SampleDocumentCreator(connector, dispatcher)
        val odbInspector = OdbArchiveInspector(connector, dispatcher)

        for (family in DocumentFamily.entries) {
            val uri = creator.createNewDocument(family).getOrThrow()
            val file = File(java.net.URI(uri.raw))
            assertTrue("Expected file to exist for $family", file.exists() && file.length() > 0L)
            if (family == DocumentFamily.BASE) {
                val summary = odbInspector.inspect(uri).getOrThrow()
                assertEquals("Embedded Firebird", summary.databaseEngine)
                assertTrue(summary.queryEntries.contains("ActiveInventory"))
            }
        }
    }

    @Test
    fun checkpointAndSaveToOrigin_updatesJournalRecoveryFlagsAndFlushesFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sourceFile = tempFolder.newFile("draft.odt").apply { writeText("v1") }
        val connector = FakeOriginConnector(tempFolder.newFolder("sessions_save"), sourceFile)
        val recentDao = InMemoryRecentDao()
        val journalDao = InMemoryJournalDao()
        val fakeLok = FakeLokGateway()

        val coordinator = WorkingCopyCoordinator(connector, recentDao, journalDao, fakeLok, dispatcher)
        val session = coordinator.acquireAndOpenSession(DocumentUri(sourceFile.toURI().toString())).getOrThrow().session

        // Mutate working copy and checkpoint -> journal flags hasUnflushedChanges = true
        File(session.workingFilePath).writeText("v2 edited")
        assertTrue(coordinator.checkpointWorkingCopy(session).isSuccess)
        assertTrue(journalDao.entries[session.sessionId.value]!!.hasUnflushedChanges)
        assertTrue(coordinator.observeRecentDocuments().first().first().hasPendingRecovery)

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
        val connector = FakeOriginConnector(sessionsDir, null)
        val fakeLok = FakeLokGateway(writeExportBytes = "PDF-1.7-DATA")

        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDao(),
            InMemoryJournalDao(),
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
        val connector = FakeOriginConnector(sessionsDir, null)
        val coordinator = WorkingCopyCoordinator(
            connector,
            InMemoryRecentDao(),
            InMemoryJournalDao(),
            FakeLokGateway(),
            dispatcher,
        )

        val staged = coordinator.stageComparisonFile(DocumentUri(compareSource.toURI().toString())).getOrThrow()
        assertEquals("revised_v2.docx", staged.displayName)
        assertTrue(staged.localFilePath.endsWith(".docx"))
        assertEquals("docx bytes", File(staged.localFilePath).readText())
    }

    private class FakeOriginConnector(
        private val rootDir: File,
        private val fixedSource: File?,
    ) : DocumentOriginConnector {
        override fun workingSessionsRootDir(): File = rootDir

        override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
            val file = fixedSource ?: File(java.net.URI(uri.raw))
            OriginFileMetadata(
                displayName = file.name,
                mimeType = AndroidDocumentOriginConnector.mimeTypeForExtension(file.extension),
                sizeBytes = file.length(),
                lastModifiedMillis = file.lastModified(),
            )
        }

        override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
            val file = fixedSource ?: File(java.net.URI(uri.raw))
            destinationFile.parentFile?.mkdirs()
            file.copyTo(destinationFile, overwrite = true)
            destinationFile.length()
        }

        override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
            val file = fixedSource ?: File(java.net.URI(targetUri.raw))
            sourceFile.copyTo(file, overwrite = true)
        }
    }

    private class InMemoryRecentDao : RecentDocumentDao {
        private val flow = MutableStateFlow<List<RecentDocumentEntity>>(emptyList())
        override fun observeAll(): Flow<List<RecentDocumentEntity>> = flow
        override suspend fun upsert(entity: RecentDocumentEntity) {
            flow.value = (flow.value.filterNot { it.uriRaw == entity.uriRaw } + entity)
        }
        override suspend fun setPinned(uriRaw: String, pinned: Boolean) {
            flow.value = flow.value.map { if (it.uriRaw == uriRaw) it.copy(isPinned = pinned) else it }
        }
        override suspend fun deleteByUri(uriRaw: String) {
            flow.value = flow.value.filterNot { it.uriRaw == uriRaw }
        }
    }

    private class InMemoryJournalDao : SessionJournalDao {
        val entries = linkedMapOf<String, SessionJournalEntity>()
        private val pendingFlow = MutableStateFlow<List<String>>(emptyList())

        override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? =
            entries.values.lastOrNull { it.originUriRaw == originUriRaw && it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN }

        override fun observePendingRecoveryUris(): Flow<List<String>> = pendingFlow

        override suspend fun upsert(entity: SessionJournalEntity) {
            entries[entity.sessionId] = entity
            syncPending()
        }

        override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) {
            entries[sessionId]?.let {
                entries[sessionId] = it.copy(state = state, lastCheckpointMillis = timestamp, hasUnflushedChanges = unflushed)
            }
            syncPending()
        }

        override suspend fun delete(sessionId: String) {
            entries.remove(sessionId)
            syncPending()
        }

        private fun syncPending() {
            pendingFlow.value = entries.values
                .filter { it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN && it.hasUnflushedChanges }
                .map { it.originUriRaw }
        }
    }

    private class FakeLokGateway(
        private val writeExportBytes: String? = null,
    ) : LokEngineGateway {
        var lastExportFilter: String? = null
        var lastTargetPath: String? = null
        override val events: Flow<LokCallbackEvent> = emptyFlow()

        override suspend fun openSession(
            sessionId: SessionId,
            workingFilePath: String,
            displayName: String,
            mimeType: String,
            originUriRaw: String,
            password: String?,
            readOnly: Boolean,
        ): Result<DocumentSession> = Result.success(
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
            ),
        )

        override suspend fun createSecondaryView(sessionId: SessionId): Result<ViewId> = Result.success(ViewId(1))
        override suspend fun closeView(sessionId: SessionId, viewId: ViewId) = Unit
        override suspend fun closeSession(sessionId: SessionId) = Unit
        override suspend fun selectPart(sessionId: SessionId, partIndex: Int): Result<Unit> = Result.success(Unit)
        override suspend fun renderTileToHardwareBuffer(sessionId: SessionId, key: TileKey, buffer: HardwareBuffer, isSpeculativePrefetch: Boolean): Result<Unit> = Result.success(Unit)
        override fun cancelPendingTiles(sessionId: SessionId, keepZoomMilli: Int, visibleBounds: TwipRect) = Unit
        override suspend fun postUnoCommand(sessionId: SessionId, viewId: ViewId, command: UnoCommand, args: Map<String, UnoArgValue>, notifyWhenFinished: Boolean) = Unit
        override suspend fun postTouchEvent(sessionId: SessionId, viewId: ViewId, action: LokEngineGateway.TouchAction, xTwip: Twip, yTwip: Twip, clickCount: Int, modifiers: Int) = Unit
        override suspend fun postImeExtTextInput(sessionId: SessionId, viewId: ViewId, phase: LokEngineGateway.ImeCompositionPhase, text: String) = Unit
        override suspend fun postKeyEvent(sessionId: SessionId, viewId: ViewId, type: LokEngineGateway.KeyAction, charCode: Int, keyCode: Int) = Unit
        override suspend fun sendJsDialogAction(sessionId: SessionId, viewId: ViewId, dialogId: String, widgetId: String, action: String, data: String?) = Unit
        override suspend fun saveWorkingCopy(sessionId: SessionId, exportFormatFilter: String?, targetPath: String?): Result<Unit> {
            lastExportFilter = exportFormatFilter
            lastTargetPath = targetPath
            if (writeExportBytes != null && targetPath != null) {
                File(targetPath).writeText(writeExportBytes)
            }
            return Result.success(Unit)
        }
        override suspend fun trimNativeMemory(level: Int) = Unit
    }
}
