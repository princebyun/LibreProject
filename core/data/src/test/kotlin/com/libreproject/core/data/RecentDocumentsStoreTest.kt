package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.URI

class RecentDocumentsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val recentDao = InMemoryRecentDocumentDao()
    private val journalDao = InMemorySessionJournalDao()
    private lateinit var appDocuments: File
    private var writeFailure: IOException? = null

    @Before
    fun setUp() {
        appDocuments = tempFolder.newFolder("files", "local_documents")
    }

    @Test
    fun restore_listsOnlyMissingFinishedFilesAndKeepsExistingEntries() = runTest {
        val listed = appDocument("My plan.odt")
        recentDao.upsert(entry(listed).copy(isPinned = true, lastOpenedEpochMillis = 7L))
        appDocument("발표.pptx")
        appDocument(".발표.pptx.123.tmp")

        store().restoreAppDocuments().getOrThrow()

        val rows = recentDao.observeAll().first().associateBy { it.displayName }
        assertEquals(setOf("My plan.odt", "발표.pptx"), rows.keys)
        assertTrue(rows.getValue("My plan.odt").isPinned)
        assertEquals(7L, rows.getValue("My plan.odt").lastOpenedEpochMillis)
        assertEquals("IMPRESS", rows.getValue("발표.pptx").familyName)
    }

    @Test
    fun onlyFilesInTheAppFolderCountAsStoredInTheApp() = runTest {
        recentDao.upsert(entry(appDocument("My plan.odt")))
        recentDao.upsert(entry(tempFolder.newFile("outside.odt")))

        val stored = store().observeRecentDocuments().first().associate { it.displayName to it.isStoredInApp }
        assertEquals(mapOf("My plan.odt" to true, "outside.odt" to false), stored)
    }

    @Test
    fun move_writesTheTargetBeforeDeletingAndKeepsTheDocumentWhenThatFails() = runTest {
        val file = appDocument("report.odt", "body")
        recentDao.upsert(entry(file))
        val target = File(tempFolder.root, "saved.odt")

        writeFailure = IOException("disk full")
        assertTrue(store().moveAppDocumentTo(uriOf(file), uriOf(target)).isFailure)
        assertEquals("body", file.readText())
        assertEquals(1, recentDao.observeAll().first().size)

        writeFailure = null
        store().moveAppDocumentTo(uriOf(file), uriOf(target)).getOrThrow()
        assertEquals("body", target.readText())
        assertFalse(file.exists())
        assertTrue(recentDao.observeAll().first().isEmpty())
    }

    @Test
    fun documentWithUnsavedEdits_isNeitherDeletedNorMoved() = runTest {
        val file = appDocument("draft.odt")
        recentDao.upsert(entry(file))
        journalDao.upsert(
            SessionJournalEntity(
                sessionId = "s1",
                originUriRaw = uriOf(file).raw,
                workingFilePath = "unused",
                displayName = file.name,
                mimeType = "",
                state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                originLastModifiedMillis = 0L,
                lastCheckpointMillis = 0L,
                hasUnflushedChanges = true,
            ),
        )

        val target = File(tempFolder.root, "saved.odt")
        assertTrue(store().deleteAppDocument(uriOf(file)).exceptionOrNull() is UnsavedEditsPendingException)
        assertTrue(store().moveAppDocumentTo(uriOf(file), uriOf(target)).exceptionOrNull() is UnsavedEditsPendingException)
        assertTrue(file.exists())
        assertFalse(target.exists())
    }

    @Test
    fun filesOutsideTheAppFolder_areNeverDeleted() = runTest {
        val outside = tempFolder.newFile("outside.odt")
        val sneaky = DocumentUri(appDocuments.toURI().toString().trimEnd('/') + "/../../outside.odt")

        assertTrue(store().deleteAppDocument(uriOf(outside)).isFailure)
        assertTrue(store().deleteAppDocument(sneaky).isFailure)
        assertTrue(outside.exists())
    }

    private fun appDocument(name: String, content: String = "x") = File(appDocuments, name).apply { writeText(content) }

    private fun uriOf(file: File) = DocumentUri(file.toURI().toString())

    private fun entry(file: File) = RecentDocumentEntity(uriOf(file).raw, file.name, "", "WRITER", 1L, 1L)

    private fun TestScope.store(): RecentDocumentsStore {
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = File(appDocuments.parentFile, "working_sessions")
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> =
                Result.failure(UnsupportedOperationException())
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> =
                Result.failure(UnsupportedOperationException())
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                writeFailure?.let { throw it }
                sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
            }
        }
        return RecentDocumentsStore(recentDao, journalDao, connector, StandardTestDispatcher(testScheduler))
    }
}
