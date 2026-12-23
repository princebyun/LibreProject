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
import com.libreproject.core.model.RecentDocument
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
 * Expedited WorkManager worker syncing one document with its file on a WebDAV/Nextcloud server
 * whenever network connectivity is available (see [WebDavDocuments.sync]).
 */
@HiltWorker
class WebDavSyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val documents: WebDavDocuments,
    private val preferencesStore: UserPreferencesStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val remoteUrl = inputData.getString(KEY_REMOTE_URL).orEmpty()
        val localPath = inputData.getString(KEY_LOCAL_FILE_PATH).orEmpty()
        val username = inputData.getString(KEY_USERNAME).orEmpty()
        val accountId = inputData.getString(KEY_ACCOUNT_ID).orEmpty()
        val localFile = File(localPath)
        if (remoteUrl.isBlank() || !localFile.exists()) return failed(WebDavUploadFailure.FILE_MISSING)

        return documents.sync(accountId, username, remoteUrl, localFile).fold(
            onSuccess = { result ->
                val now = System.currentTimeMillis()
                suspendRunCatching { preferencesStore.setWebDavLastSync(accountId, now) }
                Result.success(
                    workDataOf(KEY_FINISHED_AT to now, KEY_RESULT to result.name, KEY_DOCUMENT_NAME to localFile.name),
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
            KEY_DOCUMENT_NAME to File(inputData.getString(KEY_LOCAL_FILE_PATH).orEmpty()).name,
        ),
    )

    companion object {
        const val KEY_REMOTE_URL = "remote_url"
        const val KEY_LOCAL_FILE_PATH = "local_file_path"
        const val KEY_USERNAME = "username"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_FINISHED_AT = "finished_at"
        const val KEY_RESULT = "result"
        const val KEY_DOCUMENT_NAME = "document_name"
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
        error is WebDavSecretUnreadableException ||
        error is DeviceStorageFullException ||
        error is SecurityException
}

/** Why a transfer was given up. */
enum class WebDavUploadFailure {
    AUTHENTICATION,
    INSECURE_ADDRESS,
    /** The server answered, but refused (e.g. the remote folder does not exist). */
    REJECTED,
    UNREACHABLE,
    FILE_MISSING,
    DEVICE_STORAGE_FULL,
}

fun webDavUploadFailureOf(error: Throwable): WebDavUploadFailure = when {
    error is WebDavHttpException && error.statusCode in setOf(401, 403) -> WebDavUploadFailure.AUTHENTICATION
    error is WebDavHttpException -> WebDavUploadFailure.REJECTED
    error is WebDavSecretUnreadableException -> WebDavUploadFailure.AUTHENTICATION
    error is UnknownServiceException -> WebDavUploadFailure.INSECURE_ADDRESS
    error is DeviceStorageFullException -> WebDavUploadFailure.DEVICE_STORAGE_FULL
    else -> WebDavUploadFailure.UNREACHABLE
}

/** Where the last sync with an account stands. */
sealed interface WebDavUploadStatus {
    /** Queued, running or waiting for the next try. */
    data object Pending : WebDavUploadStatus
    data class Done(
        val finishedAtMillis: Long,
        val result: WebDavSyncResult,
        val documentName: String? = null,
    ) : WebDavUploadStatus
    data class Failed(
        val finishedAtMillis: Long,
        val failure: WebDavUploadFailure,
        val httpStatus: Int?,
        val documentName: String? = null,
    ) : WebDavUploadStatus

    /** Whether the user should hear of it even when other documents were synced later. */
    val needsAttention: Boolean
        get() = this is Failed ||
            this is Done && result in setOf(WebDavSyncResult.CONFLICT_COPY, WebDavSyncResult.DOCUMENT_OPEN, WebDavSyncResult.REMOTE_MISSING)
}

/** One status out of the last one of each document: a pending one, else one that needs attention, else the one that ended last. */
internal fun latestUploadStatus(uploads: List<WebDavUploadStatus>): WebDavUploadStatus? =
    uploads.firstOrNull { it is WebDavUploadStatus.Pending }
        ?: uploads.filter { it.needsAttention }.ifEmpty { uploads }.maxByOrNull {
            when (it) {
                WebDavUploadStatus.Pending -> Long.MAX_VALUE
                is WebDavUploadStatus.Done -> it.finishedAtMillis
                is WebDavUploadStatus.Failed -> it.finishedAtMillis
            }
        }

/** Where background WebDAV uploads are queued; a fake in tests, WorkManager in the app. */
interface WebDavUploadQueue {
    /** With [restart] a sync of the same file that still waits, perhaps for a later retry, starts over. */
    fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String, restart: Boolean)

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

    override fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String, restart: Boolean) {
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
            if (restart) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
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
            WorkInfo.State.SUCCEEDED -> WebDavUploadStatus.Done(
                finishedAtMillis = finishedAt,
                result = WebDavSyncResult.entries.firstOrNull { it.name == output.getString(WebDavSyncWorker.KEY_RESULT) }
                    ?: WebDavSyncResult.UP_TO_DATE,
                documentName = output.getString(WebDavSyncWorker.KEY_DOCUMENT_NAME),
            )
            WorkInfo.State.FAILED -> WebDavUploadStatus.Failed(
                finishedAtMillis = finishedAt,
                failure = WebDavUploadFailure.entries.firstOrNull { it.name == output.getString(WebDavSyncWorker.KEY_FAILURE) }
                    ?: WebDavUploadFailure.UNREACHABLE,
                httpStatus = output.getInt(WebDavSyncWorker.KEY_HTTP_STATUS, 0).takeIf { it > 0 },
                documentName = output.getString(WebDavSyncWorker.KEY_DOCUMENT_NAME)?.ifEmpty { null },
            )
            WorkInfo.State.CANCELLED -> null
        }
    }

    private companion object {
        const val UPLOAD_TAG = "webdav_upload"
        const val ACCOUNT_TAG_PREFIX = "webdav_account:"
    }
}

/** What [WebDavSyncScheduler.syncAccount] did. */
sealed interface WebDavSyncRequest {
    /** [documentCount] documents were queued, [displayName] among them. */
    data class Scheduled(val displayName: String, val documentCount: Int) : WebDavSyncRequest

    /** No document belongs to the account and no recent one is a local file (SAF documents are not). */
    data object NothingToSync : WebDavSyncRequest
}

/**
 * Decides what is synced with an account and queues it, keeping file-system and WorkManager access
 * out of the UI layer.
 */
class WebDavSyncScheduler @Inject constructor(
    private val recentDocumentsStore: RecentDocumentsStore,
    private val documents: WebDavDocuments,
    private val uploadQueue: WebDavUploadQueue,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    fun observeStatus(): Flow<Map<String, WebDavUploadStatus>> = uploadQueue.observeStatus()

    /**
     * Queues every document that belongs to a file of [account], and the most recent local
     * (`file:`) document, which is uploaded to the account's folder if it does not belong to one yet.
     */
    suspend fun syncAccount(account: WebDavAccount): WebDavSyncRequest {
        val linked = documents.linksOf(account.id)
        linked.forEach { uploadQueue.enqueue(account, it.localPath, it.remoteUrl, restart = true) }

        val recent = mostRecentLocalDocument()
        val isNew = recent != null && linked.none { it.localPath == recent.second.absolutePath }
        if (recent != null && isNew) {
            val remoteUrl = WebDavSyncEngine.buildRemoteUrl(account.serverBaseUrl, account.remoteRootPath, recent.first.displayName)
            uploadQueue.enqueue(account, recent.second.absolutePath, remoteUrl, restart = true)
        }
        val count = linked.size + if (isNew) 1 else 0
        val name = recent?.first?.displayName ?: linked.firstOrNull()?.let { File(it.localPath).name }
        return if (count == 0 || name == null) WebDavSyncRequest.NothingToSync else WebDavSyncRequest.Scheduled(name, count)
    }

    /** Queues the documents of [accounts] saved since their last sync; one already waiting stays as it is. */
    suspend fun queueChangedDocuments(accounts: List<WebDavAccount>) {
        val byId = accounts.associateBy { it.id }
        documents.changedDocuments(byId.keys).forEach { link ->
            uploadQueue.enqueue(byId.getValue(link.accountId), link.localPath, link.remoteUrl, restart = false)
        }
    }

    private suspend fun mostRecentLocalDocument(): Pair<RecentDocument, File>? {
        val recents = recentDocumentsStore.observeRecentDocuments().first()
        return withContext(ioDispatcher) {
            // Not the list's own order, which puts pinned documents first.
            recents.sortedByDescending { it.lastOpenedEpochMillis }.asSequence()
                .filter { it.uri.raw.startsWith("file:") }
                .mapNotNull { doc ->
                    runCatching { File(URI(doc.uri.raw)) }.getOrNull()
                        ?.takeIf { it.isFile }
                        ?.let { doc to it }
                }
                .firstOrNull()
        }
    }
}
