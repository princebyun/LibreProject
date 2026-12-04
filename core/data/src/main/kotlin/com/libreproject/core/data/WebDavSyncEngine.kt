package com.libreproject.core.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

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
    ): Result<String?>
    suspend fun downloadFile(url: String, username: String, password: String, destinationFile: File): Result<Unit>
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
                    else -> error("WebDAV HEAD failed with HTTP $code")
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
                sourceFile.inputStream().buffered().use { input ->
                    conn.outputStream.buffered().use { output -> input.copyTo(output) }
                }
                val code = conn.responseCode
                check(code in 200..299) { "WebDAV PUT failed with HTTP $code" }
                conn.getHeaderField("ETag")?.trim()
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun downloadFile(
        url: String,
        username: String,
        password: String,
        destinationFile: File,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 30_000
                applyBasicAuth(username, password)
            }
            try {
                val code = conn.responseCode
                check(code in 200..299) { "WebDAV GET failed with HTTP $code" }
                destinationFile.parentFile?.mkdirs()
                conn.inputStream.buffered().use { input ->
                    destinationFile.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                Unit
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
}

sealed interface WebDavSyncResult {
    data class Uploaded(val newEtag: String?, val syncedAtEpochMillis: Long) : WebDavSyncResult
    data class ConflictDetected(val conflict: CloudSyncConflict) : WebDavSyncResult
    data class Failed(val reason: String) : WebDavSyncResult
}

/**
 * Coordinates WebDAV / Nextcloud ETag conflict detection and safe Conflict Copy preservation
 * (`ARCHITECTURE.md` Section 5.3). Remote files modified externally while offline are never
 * overwritten — local edits are preserved in a timestamped conflict copy for `.uno:CompareDocuments`.
 */
@Singleton
class WebDavSyncEngine @Inject constructor(
    private val httpClient: WebDavHttpClient,
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun syncWorkingCopy(
        account: WebDavAccount,
        remoteRelativePath: String,
        localWorkingFile: File,
        expectedEtag: String?,
        baselineOriginModifiedMillis: Long,
        password: String = "",
    ): WebDavSyncResult = withContext(ioDispatcher) {
        val remoteUrl = buildRemoteUrl(account.serverBaseUrl, account.remoteRootPath, remoteRelativePath)
        val displayName = remoteRelativePath.substringAfterLast('/').ifBlank { localWorkingFile.name }

        val headRes = httpClient.headMetadata(remoteUrl, account.username, password)
        if (headRes.isFailure) {
            return@withContext WebDavSyncResult.Failed(headRes.exceptionOrNull()?.message ?: "WebDAV unreachable")
        }
        val remoteMeta = headRes.getOrThrow()

        val etagChanged = !expectedEtag.isNullOrBlank() &&
            !remoteMeta.etag.isNullOrBlank() &&
            remoteMeta.etag != expectedEtag
        val timestampAdvanced = remoteMeta.exists &&
            baselineOriginModifiedMillis > 0L &&
            remoteMeta.lastModifiedMillis > baselineOriginModifiedMillis

        if (etagChanged || timestampAdvanced) {
            val now = System.currentTimeMillis()
            val conflictName = buildConflictCopyName(displayName, now)
            val conflictsDir = File(originConnector.workingSessionsRootDir(), "conflicts").apply { mkdirs() }
            val localConflictFile = File(conflictsDir, conflictName)
            localWorkingFile.copyTo(localConflictFile, overwrite = true)

            // Also stage the remote copy locally so `.uno:CompareDocuments` can diff offline
            val remoteStagedFile = File(conflictsDir, "remote_${now}_$displayName")
            httpClient.downloadFile(remoteUrl, account.username, password, remoteStagedFile)

            // Upload local conflict copy under distinct conflict filename (never overwriting remote original)
            val conflictParent = remoteRelativePath.substringBeforeLast('/', "")
            val conflictRemoteRel = if (conflictParent.isBlank()) conflictName else "$conflictParent/$conflictName"
            val conflictRemoteUrl = buildRemoteUrl(account.serverBaseUrl, account.remoteRootPath, conflictRemoteRel)
            httpClient.uploadFile(conflictRemoteUrl, account.username, password, localConflictFile, ifMatchEtag = null)

            val originForCompare = if (remoteStagedFile.exists() && remoteStagedFile.length() > 0L) {
                DocumentUri(remoteStagedFile.toURI().toString())
            } else {
                DocumentUri(remoteUrl)
            }
            return@withContext WebDavSyncResult.ConflictDetected(
                CloudSyncConflict(
                    originUri = originForCompare,
                    conflictCopyUri = DocumentUri(localConflictFile.toURI().toString()),
                    remoteDisplayName = displayName,
                    detectedAtEpochMillis = now,
                ),
            )
        }

        val uploadRes = httpClient.uploadFile(
            url = remoteUrl,
            username = account.username,
            password = password,
            sourceFile = localWorkingFile,
            ifMatchEtag = expectedEtag,
        )
        uploadRes.fold(
            onSuccess = { newEtag -> WebDavSyncResult.Uploaded(newEtag, System.currentTimeMillis()) },
            onFailure = { err -> WebDavSyncResult.Failed(err.message ?: "WebDAV upload failed") },
        )
    }

    companion object {
        fun buildRemoteUrl(baseUrl: String, rootPath: String, relativePath: String): String {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val cleanRoot = rootPath.trim().trim('/')
            val cleanRel = relativePath.trim().trimStart('/')
            return buildString {
                append(cleanBase)
                if (cleanRoot.isNotEmpty()) {
                    append('/')
                    append(cleanRoot)
                }
                if (cleanRel.isNotEmpty()) {
                    append('/')
                    append(cleanRel)
                }
            }
        }

        fun buildConflictCopyName(displayName: String, timestampMillis: Long): String {
            val base = displayName.substringBeforeLast('.', displayName).ifBlank { "document" }
            val ext = displayName.substringAfterLast('.', "")
            return if (ext.isNotEmpty() && displayName.contains('.')) {
                "${base}_conflict_$timestampMillis.$ext"
            } else {
                "${base}_conflict_$timestampMillis"
            }
        }
    }
}

/**
 * Expedited WorkManager worker synchronizing queued local WorkingCopy edits back to a
 * WebDAV/Nextcloud endpoint whenever network connectivity is available.
 */
class WebDavSyncWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val remoteUrl = inputData.getString(KEY_REMOTE_URL).orEmpty()
        val localPath = inputData.getString(KEY_LOCAL_FILE_PATH).orEmpty()
        val username = inputData.getString(KEY_USERNAME).orEmpty()
        // Read from the Keystore-backed store: WorkManager keeps input data in plain text on disk.
        val password = inputData.getString(KEY_ACCOUNT_ID)
            ?.let { KeystoreWebDavCredentialStore(applicationContext, kotlinx.coroutines.Dispatchers.IO).load(it) }
            .orEmpty()
        val expectedEtag = inputData.getString(KEY_EXPECTED_ETAG)

        val localFile = File(localPath)
        if (remoteUrl.isBlank() || !localFile.exists()) return Result.failure()

        val client = HttpUrlConnectionWebDavClient(kotlinx.coroutines.Dispatchers.IO)
        val head = client.headMetadata(remoteUrl, username, password).getOrNull()
            ?: return Result.retry()

        val etagChanged = !expectedEtag.isNullOrBlank() &&
            !head.etag.isNullOrBlank() &&
            head.etag != expectedEtag

        val targetUrl = if (etagChanged) {
            val name = remoteUrl.substringAfterLast('/')
            val parent = remoteUrl.substringBeforeLast('/')
            "$parent/${WebDavSyncEngine.buildConflictCopyName(name, System.currentTimeMillis())}"
        } else {
            remoteUrl
        }

        return client.uploadFile(
            url = targetUrl,
            username = username,
            password = password,
            sourceFile = localFile,
            ifMatchEtag = if (etagChanged) null else expectedEtag,
        ).fold(
            onSuccess = { Result.success() },
            onFailure = { Result.retry() },
        )
    }

    companion object {
        const val KEY_REMOTE_URL = "remote_url"
        const val KEY_LOCAL_FILE_PATH = "local_file_path"
        const val KEY_USERNAME = "username"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_EXPECTED_ETAG = "expected_etag"

        fun enqueueExpeditedSync(
            context: Context,
            uniqueWorkName: String,
            remoteUrl: String,
            localFilePath: String,
            username: String,
            accountId: String,
            expectedEtag: String? = null,
        ) {
            val input = Data.Builder()
                .putString(KEY_REMOTE_URL, remoteUrl)
                .putString(KEY_LOCAL_FILE_PATH, localFilePath)
                .putString(KEY_USERNAME, username)
                .putString(KEY_ACCOUNT_ID, accountId)
                .putString(KEY_EXPECTED_ETAG, expectedEtag)
                .build()
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = OneTimeWorkRequestBuilder<WebDavSyncWorker>()
                .setInputData(input)
                .setConstraints(constraints)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName,
                ExistingWorkPolicy.REPLACE,
                request,
            )
        }
    }
}
