package com.libreproject.core.data.testing

import com.libreproject.core.data.RemoteWebDavMetadata
import com.libreproject.core.data.WebDavCredentialStore
import com.libreproject.core.data.WebDavFolderEntry
import com.libreproject.core.data.WebDavHttpClient
import com.libreproject.core.data.WebDavHttpException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

/** A WebDAV server in memory: every change of a file gives it a new ETag, and `If-Match` is honoured. */
class InMemoryWebDavServer : WebDavHttpClient {
    private class RemoteFile(val content: String, val etag: String?)

    private val files = linkedMapOf<String, RemoteFile>()
    private var version = 0

    /** Like servers that send no ETags at all. */
    var sendsEtags = true

    /** Weak ETags, which never satisfy `If-Match`. */
    var sendsWeakEtags = false

    /** Every request fails with this while it is set. */
    var failure: IOException? = null

    /** Runs before each upload reaches the server. */
    var beforeUpload: suspend (url: String) -> Unit = {}

    /** Runs after each upload reached the server, before its answer. */
    var afterUpload: suspend (url: String) -> Unit = {}

    /** If set, upload stores the file on the server and then fails with this exception (simulating dropped response). */
    var afterUploadFailure: IOException? = null

    /** Runs after each download left the server. */
    var afterDownload: suspend (url: String) -> Unit = {}

    /** Requests as `METHOD url`, in order. */
    val requests = mutableListOf<String>()

    val urls: List<String> get() = files.keys.toList()

    fun content(url: String): String? = files[url]?.content

    fun put(url: String, content: String) {
        val etag = (if (sendsWeakEtags) "W/" else "") + "\"v${++version}\""
        files[url] = RemoteFile(content, etag.takeIf { sendsEtags })
    }

    /** The same content under a new ETag. */
    fun touch(url: String) = put(url, files.getValue(url).content)

    fun delete(url: String) {
        files.remove(url)
    }

    override suspend fun headMetadata(url: String, username: String, password: String) = answer("HEAD", url) {
        val file = files[url]
        RemoteWebDavMetadata(file != null, file?.etag, lastModifiedMillis = 0L, contentLength = file?.content?.length?.toLong() ?: 0L)
    }

    override suspend fun uploadFile(
        url: String,
        username: String,
        password: String,
        sourceFile: File,
        ifMatchEtag: String?,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)?,
    ) =
        answer("PUT", url) {
            val total = sourceFile.length()
            onProgress?.invoke(0L, total)
            beforeUpload(url)
            currentCoroutineContext().ensureActive()
            if (ifMatchEtag != null && (files[url]?.etag != ifMatchEtag || ifMatchEtag.startsWith("W/"))) throw WebDavHttpException(412, "Precondition Failed")
            if (total > 0L) onProgress?.invoke(total / 2L, total)
            put(url, sourceFile.readText())
            onProgress?.invoke(total, total)
            afterUpload(url)
            afterUploadFailure?.let { throw it }
            files.getValue(url).etag
        }

    override suspend fun listFolder(url: String, username: String, password: String) = answer("PROPFIND", url) {
        files.filterKeys { it.substringBeforeLast('/') == url.trimEnd('/') }.map { (fileUrl, file) ->
            WebDavFolderEntry(fileUrl.substringAfterLast('/'), fileUrl, isFolder = false, etag = file.etag)
        }
    }

    override suspend fun downloadFile(
        url: String,
        username: String,
        password: String,
        target: File,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)?,
    ) = answer("GET", url) {
        val file = files[url] ?: throw WebDavHttpException(404, "Not Found")
        val bytes = file.content.toByteArray()
        onProgress?.invoke(0L, bytes.size.toLong())
        currentCoroutineContext().ensureActive()
        target.writeBytes(bytes)
        onProgress?.invoke(bytes.size.toLong(), bytes.size.toLong())
        afterDownload(url)
        file.etag
    }

    private inline fun <T> answer(method: String, url: String, respond: () -> T): Result<T> {
        requests += "$method $url"
        return try {
            failure?.let { throw it }
            Result.success(respond())
        } catch (error: IOException) {
            Result.failure(error)
        }
    }
}

class InMemoryWebDavCredentialStore : WebDavCredentialStore {
    val secrets = linkedMapOf<String, String>()
    override suspend fun save(accountId: String, secret: String) {
        secrets[accountId] = secret
    }
    override suspend fun load(accountId: String): String? = secrets[accountId]
    override suspend fun remove(accountId: String) {
        secrets.remove(accountId)
    }
    override suspend fun accountsWithSecret(): Set<String> = secrets.keys.toSet()
}
