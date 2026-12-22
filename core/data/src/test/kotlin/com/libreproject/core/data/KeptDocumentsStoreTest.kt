package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.KeptCopyKind
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class KeptDocumentsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val recentDao = InMemoryRecentDocumentDao()
    private val journalDao = InMemorySessionJournalDao()
    private lateinit var sessionsDir: File
    private lateinit var connector: FileOriginConnector
    private lateinit var versions: DocumentVersionFiles

    @Before
    fun setUp() {
        sessionsDir = tempFolder.newFolder("files", "working_sessions")
        connector = FileOriginConnector(sessionsDir)
        versions = DocumentVersionFiles(connector)
    }

    @Test
    fun copyNames_keepTheOriginalNameAndNeverGetTooLong() {
        val name = KeptCopyFiles.nameFor("보고서.v2.odt", KeptCopyKind.CONFLICT, 1_700_000_000_000L)
        assertEquals("보고서.v2_conflict_1700000000000.odt", name)
        assertEquals("보고서.v2.odt", described(name)!!.originalName)
        assertEquals(1_700_000_000_000L, described(name)!!.savedAtEpochMillis)

        // A copy of a copy comes from the copy, not from the first document.
        val nested = KeptCopyFiles.nameFor(name, KeptCopyKind.RECOVERY, 1_700_000_000_001L)
        assertEquals(name to KeptCopyKind.RECOVERY, described(nested)!!.let { it.originalName to it.kind })

        val long = KeptCopyFiles.nameFor("가".repeat(84) + ".xlsx", KeptCopyKind.CONFLICT, 1_700_000_000_000L)
        assertTrue(long, long.toByteArray().size < 200 && long.endsWith("_conflict_1700000000000.xlsx"))
        assertEquals("document_conflict_1", KeptCopyFiles.nameFor("..", KeptCopyKind.CONFLICT, 1L))
        assertFalse(KeptCopyFiles.nameFor(".hidden.odt", KeptCopyKind.CONFLICT, 1L).startsWith("."))
    }

    @Test
    fun keptCopies_areListedNewestFirstWithWhatTheyAre() = runTest {
        copy("Plan_conflict_1700000000000.odt")
        copy("Budget_recovered_1700000000005.xlsx")
        copy("corrupt_base_1700000000001_abc.json")
        copy(".Plan_conflict_9.odt.123.tmp")

        val copies = store().listKeptCopies()

        assertEquals(
            setOf(KeptCopyKind.CONFLICT, KeptCopyKind.RECOVERY, KeptCopyKind.DAMAGED_DRAFT),
            copies.mapTo(HashSet()) { it.kind },
        )
        assertEquals(copies.sortedByDescending { it.savedAtEpochMillis }, copies)
        assertEquals(DocumentFamily.CALC, copies.first { it.originalName == "Budget.xlsx" }.family)
        assertNull("a draft cannot be opened", copies.first { it.kind == KeptCopyKind.DAMAGED_DRAFT }.family)
    }

    @Test
    fun backupsOfEarlierAppVersions_getATypeFromTheirContent() {
        val backup = File(sessionsDir, "origin_12.bak")
        ZipOutputStream(backup.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("xl/workbook.xml"))
            zip.closeEntry()
        }
        val kept = KeptCopyFiles.keepBackup(backup, KeptCopyFiles.directory(connector))
        assertFalse(backup.exists())
        assertEquals("document.xlsx", KeptCopyFiles.describe(kept)!!.originalName)
    }

    @Test
    fun keptCopy_canBeMovedToTheDeviceOrDeletedLikeAnAppDocument() = runTest {
        val recents = RecentDocumentsStore(recentDao, journalDao, connector, StandardTestDispatcher(testScheduler))
        val conflict = copy("Plan_conflict_1700000000000.odt", "mine")
        val target = File(tempFolder.root, "Plan.odt")
        recents.moveAppDocumentTo(uriOf(conflict), uriOf(target)).getOrThrow()
        assertEquals("mine", target.readText())
        assertFalse(conflict.exists())

        val other = copy("Plan_conflict_1700000000001.odt")
        recentDao.upsert(RecentDocumentEntity(uriOf(other).raw, other.name, "", "WRITER", 1L, 1L))
        recents.deleteAppDocument(uriOf(other)).getOrThrow()
        assertTrue(recentDao.observeAll().first().isEmpty())
        assertTrue(store().listKeptCopies().isEmpty())
    }

    @Test
    fun versions_restoreKeepsWhatWasThereAndRefusesUnsavedEdits() = runTest {
        val document = document("Plan.odt", "first", savedAt = 1_000L)
        versions.keepCurrent(uriOf(document))
        // Saved again without a change in between: nothing new to keep.
        versions.keepCurrent(uriOf(document))
        write(document, "second", savedAt = 2_000L)

        val store = store()
        val first = store.listVersions(uriOf(document)).single()
        assertEquals(1_000L, first.savedAtEpochMillis)

        journal(document)
        assertTrue(store.restoreVersion(uriOf(document), first).exceptionOrNull() is UnsavedEditsPendingException)
        assertEquals("second", document.readText())

        journalDao.delete("s1")
        store.restoreVersion(uriOf(document), first).getOrThrow()
        assertEquals("first", document.readText())
        assertEquals(listOf(2_000L, 1_000L), store.listVersions(uriOf(document)).map { it.savedAtEpochMillis })
        assertTrue(File(sessionsDir, WorkingCopyCoordinator.NEW_DOC_STAGING_DIR).listFiles().isNullOrEmpty())
    }

    @Test
    fun versionCopy_opensOnItsOwn() = runTest {
        val document = document("Plan.odt", "first", savedAt = 1_000L)
        versions.keepCurrent(uriOf(document))
        val store = store()
        val version = store.listVersions(uriOf(document)).single()

        val copy = store.copyOfVersion(uriOf(document), "Plan.odt", version).getOrThrow()

        assertEquals("first", File(URI(copy.raw)).readText())
        assertEquals(KeptCopyKind.OLDER_VERSION, store.listKeptCopies().single().kind)
    }

    @Test
    fun versions_keepTheOldestWhenManySavesFollowQuickly() {
        val document = document("Plan.odt", "v0", savedAt = 1_000L)
        (1..8).forEach { save ->
            versions.keepCurrent(uriOf(document))
            write(document, "v$save", savedAt = 10_000_000L + save * 1_000L)
        }
        versions.keepCurrent(uriOf(document))

        val kept = versions.list(uriOf(document))
        assertEquals(DocumentVersionFiles.MAX_VERSIONS, kept.size)
        assertEquals("v8", versions.file(uriOf(document), kept.first()).readText())
        assertEquals("v0", versions.file(uriOf(document), kept.last()).readText())
    }

    @Test
    fun versions_respectSizeLimitsAndFollowTheirDocument() {
        val limited = DocumentVersionFiles(connector, maxFileBytes = 10L, maxTotalBytes = 12L)
        val big = document("Big.odt", "12345678901", savedAt = 1_000L)
        limited.keepCurrent(uriOf(big))
        assertTrue(limited.list(uriOf(big)).isEmpty())

        val older = document("Older.odt", "12345678", savedAt = 1_000L)
        val newer = document("Newer.odt", "12345678", savedAt = 2_000L)
        limited.keepCurrent(uriOf(older))
        limited.keepCurrent(uriOf(newer))
        assertTrue("the oldest version makes room", limited.list(uriOf(older)).isEmpty())
        assertEquals(1, limited.list(uriOf(newer)).size)

        val moved = DocumentUri("content://provider/moved")
        limited.move(uriOf(newer), moved)
        assertEquals(1, limited.list(moved).size)
        limited.retainOnly(emptyList())
        assertTrue(limited.list(moved).isEmpty())
    }

    private fun described(name: String) = KeptCopyFiles.describe(copy(name))

    private fun copy(name: String, content: String = "x"): File =
        File(sessionsDir, "conflicts/$name").apply { parentFile!!.mkdirs(); writeText(content) }

    private fun document(name: String, content: String, savedAt: Long): File =
        File(tempFolder.root, name).also { write(it, content, savedAt) }

    private fun write(file: File, content: String, savedAt: Long) {
        file.writeText(content)
        file.setLastModified(savedAt)
    }

    private fun uriOf(file: File) = DocumentUri(file.toURI().toString())

    private suspend fun journal(document: File) = journalDao.upsert(
        SessionJournalEntity(
            sessionId = "s1",
            originUriRaw = uriOf(document).raw,
            workingFilePath = "",
            displayName = document.name,
            mimeType = "",
            state = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
            originLastModifiedMillis = 0L,
            lastCheckpointMillis = 1L,
            hasUnflushedChanges = true,
        ),
    )

    private fun TestScope.store() =
        KeptDocumentsStore(connector, recentDao, journalDao, StandardTestDispatcher(testScheduler))
}
