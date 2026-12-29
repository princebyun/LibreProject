package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.KeptCopyKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/** Direction of an active WebDAV file transfer (G12). */
enum class WebDavTransferDirection {
    UPLOAD,
    DOWNLOAD,
}

/** Progress snapshot emitted during a WebDAV upload or download (`percent` is `null` when size is unknown, G12). */
data class WebDavTransferProgress(
    val direction: WebDavTransferDirection,
    val percent: Int?,
)

/** HTTP status failure returned by a WebDAV endpoint so callers can distinguish permanent 4xx from transient 5xx. */
class WebDavHttpException(
    val statusCode: Int,
    message: String,
) : IOException(message)

data class RemoteWebDavMetadata(
    val exists: Boolean,
    val etag: String?,
    val lastModifiedMillis: Long,
    val contentLength: Long,
)

/**
 * Pure HTTP transport boundary for WebDAV / Nextcloud synchronization so offline conflict
 * detection and atomic uploads are 100% unit-testable without network calls.
 */
interface WebDavHttpClient {
    suspend fun headMetadata(url: String, username: String, password: String): Result<RemoteWebDavMetadata>
    suspend fun uploadFile(
        url: String,
        username: String,
        password: String,
        sourceFile: File,
        ifMatchEtag: String? = null,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Result<String?>

    /** What is directly in the folder at [url]. */
    suspend fun listFolder(url: String, username: String, password: String): Result<List<WebDavFolderEntry>>

    /** Writes the file at [url] to [target], replacing it, and returns its ETag. */
    suspend fun downloadFile(
        url: String,
        username: String,
        password: String,
        target: File,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Result<String?>
}

@Singleton
class HttpUrlConnectionWebDavClient @Inject constructor(
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : WebDavHttpClient {

    override suspend fun headMetadata(
        url: String,
        username: String,
        password: String,
    ): Result<RemoteWebDavMetadata> = withContext(ioDispatcher) {
        suspendRunCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                applyBasicAuth(username, password)
                requestUncompressed()
            }
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) runCatching { conn.disconnect() }
            }
            try {
                ensureActive()
                val code = conn.responseCode
                when {
                    code == HttpURLConnection.HTTP_NOT_FOUND -> {
                        RemoteWebDavMetadata(exists = false, etag = null, lastModifiedMillis = 0L, contentLength = 0L)
                    }
                    code in 200..299 -> {
                        RemoteWebDavMetadata(
                            exists = true,
                            etag = conn.getHeaderField("ETag")?.trim(),
                            lastModifiedMillis = conn.lastModified,
                            contentLength = conn.contentLengthLong.coerceAtLeast(0L),
                        )
                    }
                    else -> throw WebDavHttpException(code, "WebDAV HEAD failed with HTTP $code")
                }
            } finally {
                cancelHook?.dispose()
                conn.disconnect()
            }
        }
    }

    override suspend fun uploadFile(
        url: String,
        username: String,
        password: String,
        sourceFile: File,
        ifMatchEtag: String?,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)?,
    ): Result<String?> = withContext(ioDispatcher) {
        suspendRunCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "PUT"
                // Following one would repeat the request elsewhere, as a GET after a 301/302.
                instanceFollowRedirects = false
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                applyBasicAuth(username, password)
                setRequestProperty("Content-Type", "application/octet-stream")
                if (!ifMatchEtag.isNullOrBlank()) {
                    setRequestProperty("If-Match", ifMatchEtag)
                }
            }
            // Disconnect immediately on coroutine cancellation so an in-flight transfer stops promptly (G12).
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) runCatching { conn.disconnect() }
            }
            try {
                sourceFile.inputStream().use { input ->
                    val totalBytes = input.channel.size()
                    // Sent as it is read; without a known length the whole document is buffered in memory.
                    conn.setFixedLengthStreamingMode(totalBytes)
                    onProgress?.invoke(0L, totalBytes)
                    var sent = 0L
                    conn.outputStream.use { output ->
                        val buffer = ByteArray(TRANSFER_BUFFER_BYTES)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            sent += read
                            onProgress?.invoke(sent, totalBytes)
                        }
                        ensureActive()
                        output.flush()
                    }
                }
                ensureActive()
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw WebDavHttpException(code, "WebDAV PUT failed with HTTP $code")
                }
                conn.getHeaderField("ETag")?.trim()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: HttpRetryException) {
                // A streamed body cannot be sent twice: how a 401 surfaces here.
                throw WebDavHttpException(rejected.responseCode(), "WebDAV PUT failed with HTTP ${rejected.responseCode()}")
            } catch (io: IOException) {
                // Disconnecting the socket on cancel unblocks read/write with an IOException; rethrow as cancellation.
                ensureActive()
                throw io
            } finally {
                cancelHook?.dispose()
                conn.disconnect()
            }
        }
    }

    override suspend fun listFolder(
        url: String,
        username: String,
        password: String,
    ): Result<List<WebDavFolderEntry>> = withContext(ioDispatcher) {
        suspendRunCatching { WebDavPropfind.parse(url, WebDavPropfind.send(url, basicAuth(username, password))) }
    }

    override suspend fun downloadFile(
        url: String,
        username: String,
        password: String,
        target: File,
        onProgress: (suspend (transferredBytes: Long, totalBytes: Long) -> Unit)?,
    ): Result<String?> = withContext(ioDispatcher) {
        suspendRunCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                applyBasicAuth(username, password)
                requestUncompressed()
            }
            val cancelHook = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause is CancellationException) runCatching { conn.disconnect() }
            }
            try {
                ensureActive()
                val code = conn.responseCode
                if (code != HttpURLConnection.HTTP_OK) throw WebDavHttpException(code, "WebDAV GET failed with HTTP $code")
                val expected = conn.contentLengthLong
                if (expected > 0 && target.absoluteFile.parentFile?.let { it.usableSpace < expected * SPACE_FACTOR } == true) {
                    throw DeviceStorageFullException()
                }
                onProgress?.invoke(0L, expected)
                var received = 0L
                FileOutputStream(target).use { output ->
                    conn.inputStream.use { input ->
                        val buffer = ByteArray(TRANSFER_BUFFER_BYTES)
                        while (true) {
                            ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            received += read
                            onProgress?.invoke(received, expected)
                        }
                    }
                    ensureActive()
                    output.fd.sync()
                }
                if (expected >= 0 && received != expected) throw EOFException("The connection closed early")
                conn.getHeaderField("ETag")?.trim()
            } catch (cancelled: CancellationException) {
                target.delete()
                throw cancelled
            } catch (io: IOException) {
                ensureActive()
                throw io
            } finally {
                cancelHook?.dispose()
                conn.disconnect()
            }
        }
    }

    private fun HttpURLConnection.applyBasicAuth(username: String, password: String) {
        basicAuth(username, password)?.let { setRequestProperty("Authorization", it) }
    }

    /** Some servers give the compressed form of a file, which Android asks for by itself, another ETag. */
    private fun HttpURLConnection.requestUncompressed() = setRequestProperty("Accept-Encoding", "identity")

    private fun basicAuth(username: String, password: String): String? {
        if (username.isBlank()) return null
        return "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
    }

    private companion object {
        const val TRANSFER_BUFFER_BYTES = 64 * 1024

        /** The download, then its copy into the document. */
        const val SPACE_FACTOR = 2
    }
}

/** WebDAV / Nextcloud URL formatting shared by [WebDavDocuments], [WebDavPropfind] and [WebDavSyncScheduler]. */
object WebDavSyncEngine {

    fun buildRemoteUrl(baseUrl: String, rootPath: String, relativePath: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val encodedRoot = encodePathSegments(rootPath)
        val encodedRel = encodePathSegments(relativePath)
        return buildString {
            append(cleanBase)
            if (encodedRoot.isNotEmpty()) {
                append('/')
                append(encodedRoot)
            }
            if (encodedRel.isNotEmpty()) {
                append('/')
                append(encodedRel)
            }
        }
    }

    /**
     * Derives a conflict-copy WebDAV URL in the same parent collection as [remoteUrl],
     * decoding and re-encoding the leaf segment once so UTF-8/space names never double-encode.
     */
    fun buildConflictRemoteUrl(remoteUrl: String, timestampMillis: Long): String {
        val parent = remoteUrl.substringBeforeLast('/', "")
        val rawLeaf = remoteUrl.substringAfterLast('/')
        val decodedLeaf = decodePathSegment(rawLeaf)
        val conflictLeaf = encodePathSegment(KeptCopyFiles.nameFor(decodedLeaf, KeptCopyKind.CONFLICT, timestampMillis))
        return if (parent.isEmpty()) conflictLeaf else "$parent/$conflictLeaf"
    }

    private fun encodePathSegments(rawPath: String): String {
        return rawPath.trim()
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { encodePathSegment(it) }
    }

    /** RFC-3986 path-segment UTF-8 percent-encoding (spaces -> `%20`, `#` -> `%23`, Hangul -> UTF-8 hex). */
    internal fun encodePathSegment(segment: String): String {
        val bytes = segment.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val u = b.toInt() and 0xFF
            val unreserved = (u in 'A'.code..'Z'.code) ||
                (u in 'a'.code..'z'.code) ||
                (u in '0'.code..'9'.code) ||
                u == '-'.code || u == '.'.code || u == '_'.code || u == '~'.code
            if (unreserved) {
                out.append(u.toChar())
            } else {
                out.append('%')
                out.append(HEX_DIGITS[u ushr 4])
                out.append(HEX_DIGITS[u and 0x0F])
            }
        }
        return out.toString()
    }

    internal fun decodePathSegment(segment: String): String {
        // URLDecoder turns '+' into space; preserve literal '+' before decoding percent triplets.
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(segment)
    }

    private val HEX_DIGITS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')
}
