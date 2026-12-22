package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OfficeFormats
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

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

data class WebDavUploadOutcome(
    val targetUrl: String,
    val uploadedAsConflictCopy: Boolean,
    val newEtag: String?,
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
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                instanceFollowRedirects = false
                connectTimeout = 10_000
                readTimeout = 15_000
                applyBasicAuth(username, password)
            }
            try {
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
    ): Result<String?> = withContext(ioDispatcher) {
        runCatching {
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
            try {
                sourceFile.inputStream().use { input ->
                    // Sent as it is read; without a known length the whole document is buffered in memory.
                    conn.setFixedLengthStreamingMode(input.channel.size())
                    conn.outputStream.use { output -> input.copyTo(output, UPLOAD_BUFFER_BYTES) }
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw WebDavHttpException(code, "WebDAV PUT failed with HTTP $code")
                }
                conn.getHeaderField("ETag")?.trim()
            } catch (rejected: HttpRetryException) {
                // A streamed body cannot be sent twice: how a 401 surfaces here.
                throw WebDavHttpException(rejected.responseCode(), "WebDAV PUT failed with HTTP ${rejected.responseCode()}")
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun HttpURLConnection.applyBasicAuth(username: String, password: String) {
        if (username.isNotBlank()) {
            val token = Base64.getEncoder().encodeToString("$username:$password".toByteArray(Charsets.UTF_8))
            setRequestProperty("Authorization", "Basic $token")
        }
    }

    private companion object {
        const val UPLOAD_BUFFER_BYTES = 64 * 1024
    }
}

/**
 * WebDAV / Nextcloud URL formatting, ETag conflict check, and conflict-safe upload helpers
 * (`ARCHITECTURE.md` Section 5.3) shared by [WebDavSyncWorker], [WebDavSyncScheduler], and [WorkingCopyCoordinator].
 */
object WebDavSyncEngine {

    /**
     * Uploads [localFile] to [remoteUrl] against [etagStore]'s baseline for [accountId], and stores
     * the version it leaves on the server as the next baseline (not after a conflict copy: the
     * server's original is still someone else's version).
     */
    suspend fun syncWithStoredBaseline(
        httpClient: WebDavHttpClient,
        etagStore: WebDavEtagStore,
        accountId: String,
        remoteUrl: String,
        username: String,
        password: String,
        localFile: File,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Result<WebDavUploadOutcome> = uploadWithConflictCheck(
        httpClient = httpClient,
        remoteUrl = remoteUrl,
        username = username,
        password = password,
        localFile = localFile,
        expectedEtag = etagStore.etag(accountId, remoteUrl),
        nowEpochMillis = nowEpochMillis,
    ).onSuccess { outcome ->
        if (outcome.uploadedAsConflictCopy) return@onSuccess
        // Servers may omit the ETag on PUT: read it back so the next upload still has a baseline.
        val stored = outcome.newEtag
            ?: httpClient.headMetadata(remoteUrl, username, password).getOrNull()?.etag
        if (!stored.isNullOrBlank()) etagStore.remember(accountId, remoteUrl, stored)
    }

    /**
     * Checks the remote ETag before uploading [localFile] to [remoteUrl]. The original is only
     * replaced when it is the version this device knows ([expectedEtag], also sent as `If-Match`)
     * or does not exist yet. A diverged ETag, or an existing remote file with no known baseline,
     * uploads a timestamped conflict copy beside it instead; so does a server that finds the version
     * changed between the check and the upload (HTTP 412).
     */
    suspend fun uploadWithConflictCheck(
        httpClient: WebDavHttpClient,
        remoteUrl: String,
        username: String,
        password: String,
        localFile: File,
        expectedEtag: String?,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Result<WebDavUploadOutcome> {
        val head = httpClient.headMetadata(remoteUrl, username, password).getOrElse { err ->
            return Result.failure(err)
        }
        val etagChanged = head.exists && (
            expectedEtag.isNullOrBlank() ||
                (!head.etag.isNullOrBlank() && head.etag != expectedEtag)
            )

        suspend fun upload(targetUrl: String, ifMatchEtag: String?) = httpClient.uploadFile(
            url = targetUrl,
            username = username,
            password = password,
            sourceFile = localFile,
            ifMatchEtag = ifMatchEtag,
        ).map { newEtag ->
            WebDavUploadOutcome(targetUrl, uploadedAsConflictCopy = targetUrl != remoteUrl, newEtag = newEtag)
        }

        if (!etagChanged) {
            // With no file there, If-Match always fails. A weak ETag never matches either (RFC 9110):
            // for that one the comparison above has to do.
            val ifMatch = expectedEtag?.takeIf { head.exists && !it.startsWith("W/") }
            val uploaded = upload(remoteUrl, ifMatch)
            if ((uploaded.exceptionOrNull() as? WebDavHttpException)?.statusCode != HttpURLConnection.HTTP_PRECON_FAILED) {
                return uploaded
            }
        }
        return upload(buildConflictRemoteUrl(remoteUrl, nowEpochMillis), ifMatchEtag = null)
    }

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
        val conflictLeaf = encodePathSegment(buildConflictCopyName(decodedLeaf, timestampMillis))
        return if (parent.isEmpty()) conflictLeaf else "$parent/$conflictLeaf"
    }

    fun buildConflictCopyName(rawDisplayName: String, timestampMillis: Long): String {
        // The name becomes a file inside the conflicts folder: never a path out of it.
        val displayName = OfficeFormats.safeLeafName(rawDisplayName) ?: "document"
        val base = displayName.substringBeforeLast('.', displayName).ifBlank { "document" }
        val ext = displayName.substringAfterLast('.', "")
        return if (ext.isNotEmpty() && displayName.contains('.')) {
            "${base}_conflict_$timestampMillis.$ext"
        } else {
            "${base}_conflict_$timestampMillis"
        }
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

    private fun decodePathSegment(segment: String): String {
        // URLDecoder turns '+' into space; preserve literal '+' before decoding percent triplets.
        return runCatching {
            URLDecoder.decode(segment.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(segment)
    }

    private val HEX_DIGITS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'A', 'B', 'C', 'D', 'E', 'F')
}
