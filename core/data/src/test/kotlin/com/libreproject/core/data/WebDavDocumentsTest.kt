package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.data.testing.InMemoryWebDavCredentialStore
import com.libreproject.core.data.testing.InMemoryWebDavServer
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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

class WebDavDocumentsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val account = WebDavAccount("acc", "Team", "https://cloud.example.com/dav", "alice", "/Docs")
    private val url = "https://cloud.example.com/dav/Docs/Plan.odt"
    private val server = InMemoryWebDavServer()
    private val recentDao = InMemoryRecentDocumentDao()
    private val journalDao = InMemorySessionJournalDao()
    private lateinit var connector: FileOriginConnector
    private lateinit var documentsDir: File

    @Before
    fun setUp() {
        connector = FileOriginConnector(tempFolder.newFolder("files", "working_sessions"))
        documentsDir = connector.appDocumentsDir().apply { mkdirs() }
    }

    @Test
    fun openingAFile_downloadsItOnce_andBringsItUpToDateLater() = runTest {
        server.put(url, "v1")
        val first = open()
        assertEquals("Plan.odt", first.name)
        assertEquals(documentsDir.canonicalFile, first.parentFile!!.canonicalFile)
        assertEquals("v1", first.readText())

        // Nothing changed: the same document, no second download.
        assertEquals(first, open())
        assertEquals(1, server.requests.count { it.startsWith("GET") })

        server.put(url, "v2")
        assertEquals(first, open())
        assertEquals("v2", first.readText())
        assertEquals("v1", versionTexts(first).single())
        assertEquals(1, documentsDir.listFiles()!!.size)
    }

    @Test
    fun openingAFile_neverReplacesUnsentChangesOrAnOpenDocument() = runTest {
        server.put(url, "v1")
        val document = open()

        journalOpen(document)
        server.put(url, "v2")
        open()
        assertEquals("v1", document.readText())

        journalDao.delete("s1")
        document.writeText("mine")
        open()
        assertEquals("mine", document.readText())
    }

    @Test
    fun openingAFile_doesNotTouchAnotherDocumentOfThatName_andLeavesNothingBehindWhenItFails() = runTest {
        File(documentsDir, "Plan.odt").writeText("made here")
        server.put(url, "theirs")
        val document = open()
        assertEquals("Plan (2).odt", document.name)
        assertEquals("made here", File(documentsDir, "Plan.odt").readText())

        server.failure = WebDavHttpException(401, "Unauthorized")
        val entry = WebDavFolderEntry("Other.odt", "https://cloud.example.com/dav/Docs/Other.odt", isFolder = false)
        val failure = documents().open(account, entry).exceptionOrNull()!!
        assertEquals(WebDavUploadFailure.AUTHENTICATION, webDavUploadFailureOf(failure))
        assertEquals(2, documentsDir.listFiles()!!.size)
        assertTrue(stagedFiles().isEmpty())
    }

    @Test
    fun sync_goesInTheDirectionOfTheChange() = runTest {
        server.put(url, "v1")
        val document = open()
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))

        document.writeText("mine")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("mine", server.content(url))
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))

        server.put(url, "theirs, longer")
        recentDao.upsert(recent(document))
        assertEquals(WebDavSyncResult.DOWNLOADED, sync(document))
        assertEquals("theirs, longer", document.readText())
        assertEquals("mine", versionTexts(document).first())
        assertEquals(document.length(), recentDao.observeAll().first().single().fileSizeBytes)
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))
        assertEquals(listOf(url), server.urls)
        assertTrue(stagedFiles().isEmpty())
    }

    @Test
    fun sync_whenBothChanged_keepsBothAndFollowsTheCopyFromThenOn() = runTest {
        server.put(url, "v1")
        val document = open()
        document.writeText("mine")
        server.put(url, "theirs")

        assertEquals(WebDavSyncResult.CONFLICT_COPY, sync(document))
        assertEquals("theirs", server.content(url))
        assertEquals("mine", document.readText())
        val copyUrl = server.urls.single { it != url }
        assertEquals("mine", server.content(copyUrl))
        assertTrue(copyUrl, copyUrl.matches(Regex(".*/Docs/Plan_conflict_\\d+\\.odt")))

        // A sync still queued for the first address.
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))
        assertEquals(2, server.urls.size)

        // The next save updates that copy instead of making another one.
        document.writeText("mine again")
        val link = documents().linksOf("acc").single()
        assertEquals(copyUrl, link.remoteUrl)
        assertEquals(WebDavSyncResult.UPLOADED, sync(document, link.remoteUrl))
        assertEquals(setOf(url, copyUrl), server.urls.toSet())
        assertEquals("mine again", server.content(copyUrl))
    }

    @Test
    fun sync_whenTheServerFileChangesDuringTheUpload_keepsBoth() = runTest {
        server.put(url, "v1")
        val document = open()
        document.writeText("mine")
        server.beforeUpload = {
            server.beforeUpload = {}
            server.put(url, "theirs")
        }
        assertEquals(WebDavSyncResult.CONFLICT_COPY, sync(document))
        assertEquals("theirs", server.content(url))
        assertEquals(2, server.urls.size)
    }

    @Test
    fun sync_leavesADocumentAloneThatIsOpenOrSavedMeanwhile() = runTest {
        server.put(url, "v1")
        val document = open()
        server.put(url, "v2")
        journalOpen(document)
        assertEquals(WebDavSyncResult.DOCUMENT_OPEN, sync(document))
        assertEquals("v1", document.readText())

        journalDao.delete("s1")
        server.afterDownload = { document.writeText("saved meanwhile") }
        assertEquals(WebDavSyncResult.DOCUMENT_OPEN, sync(document))
        assertEquals("saved meanwhile", document.readText())
    }

    @Test
    fun sync_ofADocumentWithoutALink_neverReplacesWhatItDoesNotKnow() = runTest {
        val document = File(documentsDir, "Plan.odt").apply { writeText("local") }

        // Nothing there yet: uploaded in place.
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("local", server.content(url))

        // The very same content is no conflict, only a link that was lost.
        documents().forgetAccount("acc")
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))
        document.writeText("local 2")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))

        // Another document in the app belongs to that file.
        val other = File(documentsDir, "Other.odt").apply { writeText("other") }
        assertEquals(WebDavSyncResult.CONFLICT_COPY, sync(other))
        assertEquals("local 2", server.content(url))
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))

        // Deleted in the app, then made again under the same name: not the same document.
        recentDao.upsert(recent(document))
        val recents = RecentDocumentsStore(recentDao, journalDao, connector, StandardTestDispatcher(testScheduler))
        recents.deleteAppDocument(uriOf(document)).getOrThrow()
        assertEquals("local 2", server.content(url))
        document.writeText("unrelated")
        assertEquals(WebDavSyncResult.CONFLICT_COPY, sync(document))
        assertEquals("local 2", server.content(url))
    }

    @Test
    fun sync_withoutUsableEtags_comparesTheContents() = runTest {
        server.put(url, "v1")
        val document = open()
        // Only a new ETag (a comment, a tag, a restored backup): still our version.
        server.touch(url)
        document.writeText("mine")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("mine", server.content(url))

        server.sendsEtags = false
        server.put(url, "theirs")
        assertEquals(WebDavSyncResult.DOWNLOADED, sync(document))
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))
        document.writeText("mine 2")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("mine 2", server.content(url))

        server.sendsEtags = true
        server.sendsWeakEtags = true
        server.touch(url)
        assertEquals(WebDavSyncResult.UP_TO_DATE, sync(document))
        document.writeText("mine 3")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals(listOf(url), server.urls)

        assertTrue(WebDavDocuments.isSameVersion("W/\"a\"", "\"a\""))
        assertFalse(WebDavDocuments.isSameVersion("\"a\"", "\"b\""))
        assertFalse(WebDavDocuments.isSameVersion(null, null))
    }

    @Test
    fun sync_whenTheServerFileIsGone_keepsTheDocumentAndPutsItBackOnlyWhenItChanged() = runTest {
        server.put(url, "v1")
        val document = open()
        server.delete(url)
        assertEquals(WebDavSyncResult.REMOTE_MISSING, sync(document))
        assertEquals("v1", document.readText())
        assertTrue(server.urls.isEmpty())

        document.writeText("mine")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("mine", server.content(url))
    }

    @Test
    fun scheduler_queuesLinkedDocumentsAndTheLatestOne_andSavedOnesOnTheirOwn() = runTest {
        server.put(url, "v1")
        val linked = open()
        val made = File(documentsDir, "Note 1.odt").apply { writeText("note") }
        recentDao.upsert(recent(linked, openedAt = 1L))
        val queue = RecordingQueue()
        val recents = RecentDocumentsStore(recentDao, journalDao, connector, StandardTestDispatcher(testScheduler))
        val scheduler = WebDavSyncScheduler(recents, documents(), queue, StandardTestDispatcher(testScheduler))

        assertEquals(WebDavSyncRequest.Scheduled("Plan.odt", 1), scheduler.syncAccount(account))
        assertEquals(listOf(Triple(linked.absolutePath, url, true)), queue.requests)

        queue.requests.clear()
        recentDao.upsert(recent(made, openedAt = 2L))
        assertEquals(WebDavSyncRequest.Scheduled("Note 1.odt", 2), scheduler.syncAccount(account))
        assertEquals("https://cloud.example.com/dav/Docs/Note%201.odt", queue.requests.last().second)

        // Saved since: queued without disturbing one that already waits. Others stay out of it.
        queue.requests.clear()
        scheduler.queueChangedDocuments(listOf(account))
        assertTrue(queue.requests.isEmpty())
        linked.writeText("edited")
        scheduler.queueChangedDocuments(listOf(account.copy(id = "another")))
        assertTrue(queue.requests.isEmpty())
        scheduler.queueChangedDocuments(listOf(account))
        assertEquals(listOf(Triple(linked.absolutePath, url, false)), queue.requests)
    }

    @Test
    fun links_surviveDamagedFiles() {
        val links = WebDavLinkFiles(connector)
        val document = File(documentsDir, "a.odt").apply { writeText("a") }
        val link = WebDavLink("acc", url, document.absolutePath, "\"1\"", "hash", 1L, 2L)
        links.save(link)
        assertEquals(link, links.find("acc", url))
        assertNull(links.find("other", url))
        File(connector.workingSessionsRootDir(), WebDavLinkFiles.DIR).listFiles()!!.single().writeText("{")
        assertNull(links.find("acc", url))
        assertTrue(links.list().isEmpty())
    }

    @Test
    fun syncAccount_excludesDocumentLinkedToAnotherAccount_andPendingUploadHashPreventsConflict() = runTest {
        val accountB = WebDavAccount("accB", "Personal", "https://personal.example.com/dav", "bob", "/Docs")
        server.put(url, "v1")
        val linkedToA = open()
        recentDao.upsert(recent(linkedToA, openedAt = 10L))

        val queue = RecordingQueue()
        val recents = RecentDocumentsStore(recentDao, journalDao, connector, StandardTestDispatcher(testScheduler), queue)
        val scheduler = WebDavSyncScheduler(recents, documents(), queue, StandardTestDispatcher(testScheduler))

        // Account B must NOT upload a recent document that already belongs to Account A (#16).
        assertEquals(WebDavSyncPreview(linkedCount = 0, unlinkedRecentName = null), scheduler.previewSyncAccount(accountB))
        assertEquals(WebDavSyncRequest.NothingToSync, scheduler.syncAccount(accountB))
        assertTrue(queue.requests.isEmpty())

        // Dropped PUT response (#24): server received v2, client got network error, user edits to v3 -> uploads in place without conflict.
        linkedToA.writeText("v2")
        server.afterUploadFailure = java.io.IOException("Connection reset after write")
        assertTrue(documents().sync("acc", "alice", url, linkedToA).isFailure)
        assertEquals("v2", server.content(url))
        server.afterUploadFailure = null

        linkedToA.writeText("v3")
        assertEquals(WebDavSyncResult.UPLOADED, sync(linkedToA))
        assertEquals("v3", server.content(url))
        assertEquals(listOf(url), server.urls)

        // Deleting a linked local document cancels its queued WebDAV upload (#49).
        recents.deleteAppDocument(uriOf(linkedToA)).getOrThrow()
        assertEquals(listOf("acc" to url), queue.cancelled)
    }

    @Test
    fun aSaveDuringTheUpload_isSentByTheSameSync() = runTest {
        server.put(url, "v1")
        val document = open()
        document.writeText("v2")
        var saves = 0
        server.afterUpload = { if (saves++ == 0) document.writeText("v3 saved meanwhile") }

        assertEquals(WebDavSyncResult.UPLOADED, documents().syncUntilSettled("acc", "alice", url, document).getOrThrow())
        assertEquals("v3 saved meanwhile", server.content(url))
        assertEquals(listOf(url), server.urls)
    }

    @Test
    fun everyUploadWithoutAnAnswer_isRecognizedAsOwn() = runTest {
        server.put(url, "v1")
        val document = open()
        // The first upload arrives and its answer does not; the second does not even arrive.
        document.writeText("v2")
        server.afterUploadFailure = java.io.IOException("reset")
        assertTrue(documents().sync("acc", "alice", url, document).isFailure)
        server.afterUploadFailure = null
        document.writeText("v3")
        server.beforeUpload = { throw java.io.IOException("no route") }
        assertTrue(documents().sync("acc", "alice", url, document).isFailure)
        assertEquals("v2", server.content(url))
        server.beforeUpload = {}

        document.writeText("v4")
        assertEquals(WebDavSyncResult.UPLOADED, sync(document))
        assertEquals("v4", server.content(url))
        assertEquals(listOf(url), server.urls)
    }

    @Test
    fun aConflictCopyWithoutAnAnswer_isWrittenAgainInsteadOfTwice() = runTest {
        server.put(url, "v1")
        val document = open()
        document.writeText("mine")
        server.put(url, "theirs")
        server.afterUploadFailure = java.io.IOException("reset")
        repeat(2) { assertTrue(documents().sync("acc", "alice", url, document).isFailure) }
        server.afterUploadFailure = null
        assertEquals(1, WebDavLinkFiles(connector).list().size)

        assertEquals(WebDavSyncResult.CONFLICT_COPY, sync(document))
        assertEquals("theirs", server.content(url))
        assertEquals(2, server.urls.size)
        assertEquals(1, WebDavLinkFiles(connector).list().size)
    }

    @Test
    fun keystoreTransientIllegalBlockSize_isRetriedInsteadOfErasingCredential() {
        assertFalse(KeystoreErrorPolicy.isPermanentCiphertextFailure(javax.crypto.IllegalBlockSizeException("TEE busy")))
        assertFalse(isPermanentWebDavFailure(WebDavSecretTransientException(RuntimeException("TEE busy")), runAttemptCount = 0))
        assertTrue(isPermanentWebDavFailure(WebDavSecretUnreadableException(RuntimeException("corrupt")), runAttemptCount = 0))
    }

    private class RecordingQueue : WebDavUploadQueue {
        val requests = mutableListOf<Triple<String, String, Boolean>>()
        val cancelled = mutableListOf<Pair<String, String>>()
        override fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String, restart: Boolean) {
            requests += Triple(localFilePath, remoteUrl, restart)
        }
        override fun cancel(accountId: String, remoteUrl: String) {
            cancelled += accountId to remoteUrl
        }
        override fun observeStatus() = flowOf(emptyMap<String, WebDavUploadStatus>())
    }

    private fun TestScope.documents() = WebDavDocuments(
        server,
        InMemoryWebDavCredentialStore(),
        connector,
        recentDao,
        journalDao,
        StandardTestDispatcher(testScheduler),
    )

    private suspend fun TestScope.open(): File {
        val entry = documents().listFolder(account, documents().rootFolder(account)).getOrThrow().single { it.url == url }
        return File(URI(documents().open(account, entry).getOrThrow().raw))
    }

    private suspend fun TestScope.sync(document: File, remoteUrl: String = url) =
        documents().sync("acc", "alice", remoteUrl, document).getOrThrow()

    private fun uriOf(file: File) = DocumentUri(file.toURI().toString())

    private fun versionTexts(document: File): List<String> {
        val versions = DocumentVersionFiles(connector)
        return versions.list(uriOf(document)).map { versions.file(uriOf(document), it).readText() }
    }

    private fun stagedFiles() =
        File(connector.workingSessionsRootDir(), WorkingCopyCoordinator.NEW_DOC_STAGING_DIR).listFiles().orEmpty().toList()

    private fun recent(file: File, openedAt: Long = 1L) =
        RecentDocumentEntity(uriOf(file).raw, file.name, "", "WRITER", openedAt, file.length())

    private suspend fun journalOpen(document: File) = journalDao.upsert(
        SessionJournalEntity("s1", uriOf(document).raw, "", document.name, "", WorkingCopyCoordinator.STATE_ACTIVE, 0L, 1L, false),
    )
}
