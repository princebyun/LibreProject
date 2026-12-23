package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** The stored password cannot be read (the device's key store refused it). */
class WebDavSecretUnreadableException(cause: Throwable) : IOException("The stored password cannot be read", cause)

/** The file on the server does not fit on the device. */
class DeviceStorageFullException : IOException("Not enough free space for the file")

/** What one sync of a document did. */
enum class WebDavSyncResult {
    UP_TO_DATE,
    UPLOADED,
    DOWNLOADED,

    /** Both sides changed: the document went to the server as a file of its own and belongs to that one now. */
    CONFLICT_COPY,

    /** The server has a newer version, but the document is open or has unsaved edits. */
    DOCUMENT_OPEN,

    /** The file is gone from the server; the document in the app was not changed since. */
    REMOTE_MISSING,
}

/**
 * Documents on WebDAV servers: lists folders, brings files into the app and keeps both sides the
 * same. A file on the server is only replaced by a document based on that very version, and a
 * document in the app only while it holds nothing the server has not had.
 */
@Singleton
class WebDavDocuments @Inject constructor(
    private val httpClient: WebDavHttpClient,
    private val credentialStore: WebDavCredentialStore,
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private class Login(val username: String, val password: String)
    private class Downloaded(val file: File, val etag: String?, val contentHash: String)

    private val links = WebDavLinkFiles(originConnector)
    private val versions = DocumentVersionFiles(originConnector)

    /** One transfer at a time per server file: a sync in the background and an open may meet. */
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** The folder [account] starts in. */
    fun rootFolder(account: WebDavAccount) = WebDavFolderEntry(
        name = "",
        url = WebDavSyncEngine.buildRemoteUrl(account.serverBaseUrl, account.remoteRootPath, ""),
        isFolder = true,
    )

    suspend fun listFolder(account: WebDavAccount, folder: WebDavFolderEntry): Result<List<WebDavFolderEntry>> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val login = login(account.id, account.username)
                httpClient.listFolder(folder.url, login.username, login.password).getOrThrow()
            }
        }

    /**
     * The document in the app for [entry]: downloaded the first time, afterwards the same document,
     * brought up to date unless it is open or has changes the server does not have yet.
     */
    suspend fun open(account: WebDavAccount, entry: WebDavFolderEntry): Result<DocumentUri> = withContext(ioDispatcher) {
        suspendRunCatching {
            withLock(account.id, entry.url) {
                val login = login(account.id, account.username)
                val link = links.find(account.id, entry.url)
                val existing = link?.let { File(it.localPath) }?.takeIf { it.isFile }
                if (link != null && existing != null) {
                    val mayReplace = !isSameVersion(link.etag, entry.etag) && !isInUse(existing) &&
                        LocalFileState.of(existing).contentHash == link.contentHash
                    if (mayReplace) withDownload(entry.url, login) { replaceDocument(link, existing, it) }
                    return@withLock uriOf(existing)
                }
                withDownload(entry.url, login) { downloaded ->
                    val document = createDocumentFile(entry.name)
                    try {
                        AtomicFiles.replaceAtomically(downloaded.file, document)
                        remember(account.id, entry.url, document, downloaded.etag ?: entry.etag, LocalFileState.of(document))
                    } catch (failure: Exception) {
                        document.delete()
                        throw failure
                    }
                    uriOf(document)
                }
            }
        }
    }

    /** Makes [localFile] and the file at [remoteUrl] the same, whichever of them changed. */
    suspend fun sync(
        accountId: String,
        username: String,
        remoteUrl: String,
        localFile: File,
    ): Result<WebDavSyncResult> = withContext(ioDispatcher) {
        suspendRunCatching {
            withLock(accountId, remoteUrl) {
                val login = login(accountId, username)
                // Queued before the document moved on to a conflict copy: that one is its file now.
                val current = links.list()
                    .firstOrNull { it.accountId == accountId && it.localPath == localFile.absolutePath }?.remoteUrl
                if (current == null || current == remoteUrl) {
                    syncLocked(accountId, login, remoteUrl, localFile)
                } else {
                    withLock(accountId, current) { syncLocked(accountId, login, current, localFile) }
                }
            }
        }
    }

    private suspend fun syncLocked(accountId: String, login: Login, remoteUrl: String, localFile: File): WebDavSyncResult {
        if (!localFile.isFile) throw FileNotFoundException(localFile.name)
        val known = links.find(accountId, remoteUrl)
        val link = known?.takeIf { it.localPath == localFile.absolutePath }
        val local = LocalFileState.of(localFile)
        val target = UploadTarget(accountId, login, remoteUrl, localFile, local)
        // The server file belongs to another document in the app.
        if (known != null && link == null && File(known.localPath).isFile) return uploadCopy(target)

        val head = httpClient.headMetadata(remoteUrl, login.username, login.password).getOrThrow()
        val changedHere = link == null || link.contentHash != local.contentHash
        if (!head.exists) return if (changedHere) uploadInPlace(target, ifMatch = null) else WebDavSyncResult.REMOTE_MISSING
        if (link != null && isSameVersion(link.etag, head.etag)) {
            return if (changedHere) uploadInPlace(target, head.etag) else WebDavSyncResult.UP_TO_DATE
        }

        // Another version, or none to compare (no link yet, a server without ETags): the content decides.
        return withDownload(remoteUrl, login) { remote ->
            when {
                remote.contentHash == local.contentHash -> {
                    remember(accountId, remoteUrl, localFile, remote.etag ?: head.etag, local)
                    WebDavSyncResult.UP_TO_DATE
                }
                link != null && remote.contentHash == link.contentHash -> uploadInPlace(target, remote.etag ?: head.etag)
                link == null || changedHere -> uploadCopy(target)
                else -> replaceDocument(link, localFile, remote)
            }
        }
    }

    private class UploadTarget(
        val accountId: String,
        val login: Login,
        val remoteUrl: String,
        val localFile: File,
        val local: LocalFileState,
    )

    /** Replaces the server file if it still is version [ifMatch]; a changed one gets a copy beside it. */
    private suspend fun uploadInPlace(target: UploadTarget, ifMatch: String?): WebDavSyncResult {
        // A weak ETag never satisfies If-Match (RFC 9110): for that one the comparison before has to do.
        val uploaded = upload(target, target.remoteUrl, ifMatch?.takeUnless { it.startsWith("W/") })
        val failure = uploaded.exceptionOrNull() ?: return WebDavSyncResult.UPLOADED
        if ((failure as? WebDavHttpException)?.statusCode == HttpURLConnection.HTTP_PRECON_FAILED) return uploadCopy(target)
        throw failure
    }

    /** Puts the document beside the server file. It belongs to that copy from now on, so further saves update it. */
    private suspend fun uploadCopy(target: UploadTarget): WebDavSyncResult {
        upload(target, WebDavSyncEngine.buildConflictRemoteUrl(target.remoteUrl, System.currentTimeMillis()), null).getOrThrow()
        if (links.find(target.accountId, target.remoteUrl)?.localPath == target.localFile.absolutePath) {
            links.remove(target.accountId, target.remoteUrl)
        }
        return WebDavSyncResult.CONFLICT_COPY
    }

    /** Sent and remembered in one go: a sync stopped in between would take its own upload for someone else's. */
    private suspend fun upload(target: UploadTarget, url: String, ifMatch: String?): Result<Unit> = withContext(NonCancellable) {
        val login = target.login
        httpClient.uploadFile(url, login.username, login.password, target.localFile, ifMatch).map { newEtag ->
            // Servers may omit the ETag on PUT.
            val etag = newEtag ?: httpClient.headMetadata(url, login.username, login.password).getOrNull()?.etag
            remember(target.accountId, url, target.localFile, etag, target.local)
        }
    }

    /** Puts the server's version into [document]; what it held becomes a version of it. */
    private suspend fun replaceDocument(link: WebDavLink, document: File, remote: Downloaded): WebDavSyncResult {
        if (remote.contentHash == link.contentHash) {
            links.save(link.copy(etag = remote.etag))
            return WebDavSyncResult.UP_TO_DATE
        }
        // Opened or saved while the file was on its way.
        if (isInUse(document) || LocalFileState.of(document).contentHash != link.contentHash) return WebDavSyncResult.DOCUMENT_OPEN
        val uri = uriOf(document)
        versions.keepCurrent(uri)
        originConnector.writeFromWorkingFile(remote.file, uri).getOrThrow()
        remember(link.accountId, link.remoteUrl, document, remote.etag, LocalFileState.of(document))
        recentDocumentDao.updateFileSize(uri.raw, document.length())
        return WebDavSyncResult.DOWNLOADED
    }

    /** The documents saved since they were last the same as on their server, of the accounts [accountIds]. */
    internal suspend fun changedDocuments(accountIds: Set<String>): List<WebDavLink> = withContext(ioDispatcher) {
        links.list().filter { link ->
            val file = File(link.localPath)
            val untouched = file.length() == link.sizeBytes && file.lastModified() == link.lastModifiedMillis
            link.accountId in accountIds && !untouched && LocalFileState.of(file).contentHash != link.contentHash
        }
    }

    internal suspend fun linksOf(accountId: String): List<WebDavLink> =
        withContext(ioDispatcher) { links.list().filter { it.accountId == accountId } }

    /** The documents of a removed account stay in the app, on their own. */
    suspend fun forgetAccount(accountId: String) = withContext(ioDispatcher) { links.removeAccount(accountId) }

    private suspend fun <T> withLock(accountId: String, remoteUrl: String, action: suspend () -> T): T =
        locks.computeIfAbsent(webDavWorkName(accountId, remoteUrl)) { Mutex() }.withLock { action() }

    private suspend fun login(accountId: String, username: String): Login {
        val password = suspendRunCatching { credentialStore.load(accountId) }.getOrElse { throw WebDavSecretUnreadableException(it) }
        return Login(username, password.orEmpty())
    }

    private suspend fun <T> withDownload(url: String, login: Login, action: suspend (Downloaded) -> T): T {
        val stagingDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.NEW_DOC_STAGING_DIR)
        stagingDir.mkdirs()
        val file = File(stagingDir, "webdav_${System.nanoTime()}")
        try {
            val etag = httpClient.downloadFile(url, login.username, login.password, file).getOrThrow()
            return action(Downloaded(file, etag, LocalFileState.of(file).contentHash))
        } finally {
            file.delete()
        }
    }

    private fun remember(accountId: String, remoteUrl: String, document: File, etag: String?, state: LocalFileState) = links.save(
        WebDavLink(
            accountId = accountId,
            remoteUrl = remoteUrl,
            localPath = document.absolutePath,
            etag = etag,
            contentHash = state.contentHash,
            sizeBytes = state.sizeBytes,
            lastModifiedMillis = state.lastModifiedMillis,
        ),
    )

    /** An empty file for a new document called [remoteName], or numbered when there already is one. */
    private fun createDocumentFile(remoteName: String): File {
        val dir = originConnector.appDocumentsDir().apply { mkdirs() }
        // A leading dot would hide the document like a half-written file.
        val name = OfficeFormats.safeLeafName(remoteName)?.trimStart('.')?.ifBlank { null } ?: "document"
        val extension = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        val base = with(KeptCopyFiles) { name.removeSuffix(extension).takeUtf8Bytes(MAX_BASE_BYTES) }
        return generateSequence(1) { it + 1 }
            .map { File(dir, if (it == 1) "$base$extension" else "$base ($it)$extension") }
            .first { it.createNewFile() }
    }

    private suspend fun isInUse(document: File): Boolean =
        sessionJournalDao.findRecoverableByOrigin(uriOf(document).raw) != null

    private fun uriOf(document: File) = DocumentUri(document.toURI().toString())

    internal companion object {
        /** Whether both name the same version; servers send some ETags as weak right after a change. */
        fun isSameVersion(first: String?, second: String?): Boolean {
            fun normalized(etag: String?) = etag?.trim()?.removePrefix("W/")?.trim('"')?.takeIf { it.isNotEmpty() }
            return normalized(first)?.let { it == normalized(second) } ?: false
        }
    }
}
