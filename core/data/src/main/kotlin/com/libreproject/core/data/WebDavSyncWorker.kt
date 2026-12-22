package com.libreproject.core.data

import android.content.Context
import android.os.Build
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.WebDavAccount
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.net.MalformedURLException
import java.net.URI
import java.net.UnknownServiceException
import java.security.MessageDigest
import javax.inject.Inject

/**
 * Expedited WorkManager worker uploading a local working file to a WebDAV/Nextcloud endpoint
 * whenever network connectivity is available. Built by Hilt's worker factory, so the HTTP client
 * and the Keystore-backed secret store come from the graph (with their injected dispatchers).
 */
@HiltWorker
class WebDavSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val httpClient: WebDavHttpClient,
    private val credentialStore: WebDavCredentialStore,
    private val etagStore: WebDavEtagStore,
    private val preferencesStore: UserPreferencesStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val remoteUrl = inputData.getString(KEY_REMOTE_URL).orEmpty()
        val localPath = inputData.getString(KEY_LOCAL_FILE_PATH).orEmpty()
        val username = inputData.getString(KEY_USERNAME).orEmpty()
        val accountId = inputData.getString(KEY_ACCOUNT_ID).orEmpty()
        // Read from the Keystore-backed store: WorkManager keeps input data in plain text on disk.
        val password = suspendRunCatching { accountId.takeIf { it.isNotEmpty() }?.let { credentialStore.load(it) }.orEmpty() }
            .getOrElse { return failed(WebDavUploadFailure.AUTHENTICATION) }

        val localFile = File(localPath)
        if (remoteUrl.isBlank() || !localFile.exists()) return failed(WebDavUploadFailure.FILE_MISSING)

        return WebDavSyncEngine.syncWithStoredBaseline(
            httpClient = httpClient,
            etagStore = etagStore,
            accountId = accountId,
            remoteUrl = remoteUrl,
            username = username,
            password = password,
            localFile = localFile,
        ).fold(
            onSuccess = { outcome ->
                val now = System.currentTimeMillis()
                suspendRunCatching { preferencesStore.setWebDavLastSync(accountId, now) }
                Result.success(
                    workDataOf(KEY_FINISHED_AT to now, KEY_CONFLICT_COPY to outcome.uploadedAsConflictCopy),
                )
            },
            onFailure = { err ->
                if (isPermanentWebDavFailure(err, runAttemptCount)) {
                    failed(webDavUploadFailureOf(err), (err as? WebDavHttpException)?.statusCode)
                } else {
                    Result.retry()
                }
            },
        )
    }

    /** Ends the upload with a reason the account list can show. */
    private fun failed(failure: WebDavUploadFailure, httpStatus: Int? = null): Result = Result.failure(
        workDataOf(
            KEY_FINISHED_AT to System.currentTimeMillis(),
            KEY_FAILURE to failure.name,
            KEY_HTTP_STATUS to (httpStatus ?: 0),
        ),
    )

    companion object {
        const val KEY_REMOTE_URL = "remote_url"
        const val KEY_LOCAL_FILE_PATH = "local_file_path"
        const val KEY_USERNAME = "username"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_FINISHED_AT = "finished_at"
        const val KEY_CONFLICT_COPY = "conflict_copy"
        const val KEY_FAILURE = "failure"
        const val KEY_HTTP_STATUS = "http_status"
        const val MAX_RETRY_ATTEMPTS = 5
    }
}

/**
 * Classifies whether a WebDAV upload failure is permanent (auth/4xx/invalid URL or retry budget
 * exhausted) so WorkManager fails cleanly instead of looping forever on 401/403/404 responses.
 */
internal fun isPermanentWebDavFailure(
    error: Throwable,
    runAttemptCount: Int,
    maxRetryAttempts: Int = WebDavSyncWorker.MAX_RETRY_ATTEMPTS,
): Boolean {
    if (runAttemptCount >= maxRetryAttempts) return true
    if (error is WebDavHttpException) {
        return when (error.statusCode) {
            408, 429 -> false
            // Redirects are not followed: the account needs the address they lead to.
            in 300..499 -> true
            else -> false
        }
    }
    return error is IllegalArgumentException ||
        error is MalformedURLException ||
        // Android refuses to send anything over plain http.
        error is UnknownServiceException ||
        error is SecurityException
}

/** Why an upload was given up. */
enum class WebDavUploadFailure {
    AUTHENTICATION,
    INSECURE_ADDRESS,
    /** The server answered, but did not take the file (e.g. the remote folder does not exist). */
    REJECTED,
    UNREACHABLE,
    FILE_MISSING,
}

internal fun webDavUploadFailureOf(error: Throwable): WebDavUploadFailure = when {
    error is WebDavHttpException && error.statusCode in setOf(401, 403) -> WebDavUploadFailure.AUTHENTICATION
    error is WebDavHttpException -> WebDavUploadFailure.REJECTED
    error is UnknownServiceException -> WebDavUploadFailure.INSECURE_ADDRESS
    else -> WebDavUploadFailure.UNREACHABLE
}

/** Where the last upload to an account stands. */
sealed interface WebDavUploadStatus {
    /** Queued, running or waiting for the next try. */
    data object Pending : WebDavUploadStatus
    data class Done(val finishedAtMillis: Long, val asConflictCopy: Boolean) : WebDavUploadStatus
    data class Failed(
        val finishedAtMillis: Long,
        val failure: WebDavUploadFailure,
        val httpStatus: Int?,
    ) : WebDavUploadStatus
}

/** One status out of all uploads to an account: a pending one, else the one that ended last. */
internal fun latestUploadStatus(uploads: List<WebDavUploadStatus>): WebDavUploadStatus? =
    uploads.firstOrNull { it is WebDavUploadStatus.Pending }
        ?: uploads.maxByOrNull {
            when (it) {
                WebDavUploadStatus.Pending -> Long.MAX_VALUE
                is WebDavUploadStatus.Done -> it.finishedAtMillis
                is WebDavUploadStatus.Failed -> it.finishedAtMillis
            }
        }

/** Where background WebDAV uploads are queued; a fake in tests, WorkManager in the app. */
interface WebDavUploadQueue {
    fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String)

    /** The [latestUploadStatus] by account id. */
    fun observeStatus(): Flow<Map<String, WebDavUploadStatus>>
}

/** One queued upload per account and remote file: a new one only replaces the same file's. */
internal fun webDavWorkName(accountId: String, remoteUrl: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(remoteUrl.toByteArray(Charsets.UTF_8))
    return "webdav_${accountId}_" + digest.take(8).joinToString("") { "%02x".format(it) }
}

class WorkManagerWebDavUploadQueue @Inject constructor(
    @ApplicationContext private val context: Context,
) : WebDavUploadQueue {

    override fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String) {
        // Only the account id travels in the request: the worker loads the secret from the Keystore.
        val input = Data.Builder()
            .putString(WebDavSyncWorker.KEY_REMOTE_URL, remoteUrl)
            .putString(WebDavSyncWorker.KEY_LOCAL_FILE_PATH, localFilePath)
            .putString(WebDavSyncWorker.KEY_USERNAME, account.username)
            .putString(WebDavSyncWorker.KEY_ACCOUNT_ID, account.id)
            .build()
        val requestBuilder = OneTimeWorkRequestBuilder<WebDavSyncWorker>()
            .setInputData(input)
            .addTag(UPLOAD_TAG)
            .addTag(ACCOUNT_TAG_PREFIX + account.id)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Expedited work on API 26-30 requires overriding getForegroundInfo(); restrict to API 31+.
            requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        val request = requestBuilder.build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            webDavWorkName(account.id, remoteUrl),
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    override fun observeStatus(): Flow<Map<String, WebDavUploadStatus>> =
        WorkManager.getInstance(context).getWorkInfosByTagFlow(UPLOAD_TAG).map { works ->
            works.groupBy { work -> work.tags.firstOrNull { it.startsWith(ACCOUNT_TAG_PREFIX) }?.removePrefix(ACCOUNT_TAG_PREFIX) }
                .mapNotNull { (accountId, uploads) ->
                    val status = latestUploadStatus(uploads.mapNotNull(::statusOf))
                    if (accountId != null && status != null) accountId to status else null
                }
                .toMap()
        }

    private fun statusOf(work: WorkInfo): WebDavUploadStatus? {
        val output = work.outputData
        val finishedAt = output.getLong(WebDavSyncWorker.KEY_FINISHED_AT, 0L)
        return when (work.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> WebDavUploadStatus.Pending
            WorkInfo.State.SUCCEEDED ->
                WebDavUploadStatus.Done(finishedAt, output.getBoolean(WebDavSyncWorker.KEY_CONFLICT_COPY, false))
            WorkInfo.State.FAILED -> WebDavUploadStatus.Failed(
                finishedAtMillis = finishedAt,
                failure = WebDavUploadFailure.entries.firstOrNull { it.name == output.getString(WebDavSyncWorker.KEY_FAILURE) }
                    ?: WebDavUploadFailure.UNREACHABLE,
                httpStatus = output.getInt(WebDavSyncWorker.KEY_HTTP_STATUS, 0).takeIf { it > 0 },
            )
            WorkInfo.State.CANCELLED -> null
        }
    }

    private companion object {
        const val UPLOAD_TAG = "webdav_upload"
        const val ACCOUNT_TAG_PREFIX = "webdav_account:"
    }
}

/** What [WebDavSyncScheduler.syncMostRecentLocalDocument] did. */
sealed interface WebDavSyncRequest {
    data class Scheduled(val displayName: String, val localFilePath: String, val remoteUrl: String) : WebDavSyncRequest

    /** No recent document is a local file the worker can read by path (SAF documents are not). */
    data object NothingToSync : WebDavSyncRequest
}

/**
 * Decides what an account sync uploads and queues it, keeping file-system and WorkManager access
 * out of the UI layer.
 */
class WebDavSyncScheduler @Inject constructor(
    private val recentDocumentsStore: RecentDocumentsStore,
    private val uploadQueue: WebDavUploadQueue,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    fun observeStatus(): Flow<Map<String, WebDavUploadStatus>> = uploadQueue.observeStatus()

    /** Queues the most recent local (`file:`) document for upload to [account]. */
    suspend fun syncMostRecentLocalDocument(account: WebDavAccount): WebDavSyncRequest {
        val recents = recentDocumentsStore.observeRecentDocuments().first()
        val local = withContext(ioDispatcher) {
            // Not the list's own order, which puts pinned documents first.
            recents.sortedByDescending { it.lastOpenedEpochMillis }.asSequence()
                .filter { it.uri.raw.startsWith("file:") }
                .mapNotNull { doc ->
                    runCatching { File(URI(doc.uri.raw)) }.getOrNull()
                        ?.takeIf { it.isFile }
                        ?.let { doc to it }
                }
                .firstOrNull()
        } ?: return WebDavSyncRequest.NothingToSync
        val (doc, file) = local
        val remoteUrl = WebDavSyncEngine.buildRemoteUrl(account.serverBaseUrl, account.remoteRootPath, doc.displayName)
        uploadQueue.enqueue(account, file.absolutePath, remoteUrl)
        return WebDavSyncRequest.Scheduled(doc.displayName, file.absolutePath, remoteUrl)
    }
}
