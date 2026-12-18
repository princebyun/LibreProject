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
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.model.WebDavAccount
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.net.MalformedURLException
import java.net.URI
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
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val remoteUrl = inputData.getString(KEY_REMOTE_URL).orEmpty()
        val localPath = inputData.getString(KEY_LOCAL_FILE_PATH).orEmpty()
        val username = inputData.getString(KEY_USERNAME).orEmpty()
        val accountId = inputData.getString(KEY_ACCOUNT_ID).orEmpty()
        // Read from the Keystore-backed store: WorkManager keeps input data in plain text on disk.
        val password = accountId.takeIf { it.isNotEmpty() }?.let { credentialStore.load(it) }.orEmpty()

        val localFile = File(localPath)
        if (remoteUrl.isBlank() || !localFile.exists()) return Result.failure()

        return WebDavSyncEngine.syncWithStoredBaseline(
            httpClient = httpClient,
            etagStore = etagStore,
            accountId = accountId,
            remoteUrl = remoteUrl,
            username = username,
            password = password,
            localFile = localFile,
        ).fold(
            onSuccess = { Result.success() },
            onFailure = { err ->
                if (isPermanentWebDavFailure(err, runAttemptCount)) Result.failure() else Result.retry()
            },
        )
    }

    companion object {
        const val KEY_REMOTE_URL = "remote_url"
        const val KEY_LOCAL_FILE_PATH = "local_file_path"
        const val KEY_USERNAME = "username"
        const val KEY_ACCOUNT_ID = "account_id"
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
            in 400..499 -> true
            else -> false
        }
    }
    return error is IllegalArgumentException ||
        error is MalformedURLException ||
        error is SecurityException
}

/** Where background WebDAV uploads are queued; a fake in tests, WorkManager in the app. */
interface WebDavUploadQueue {
    fun enqueue(account: WebDavAccount, localFilePath: String, remoteUrl: String)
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
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Expedited work on API 26-30 requires overriding getForegroundInfo(); restrict to API 31+.
            requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        val request = requestBuilder.build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            "webdav_${account.id}",
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }
}

/** What [WebDavSyncScheduler.syncMostRecentLocalDocument] did. */
sealed interface WebDavSyncRequest {
    data class Scheduled(val localFilePath: String, val remoteUrl: String) : WebDavSyncRequest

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

    /** Queues the most recent local (`file:`) document for upload to [account]. */
    suspend fun syncMostRecentLocalDocument(account: WebDavAccount): WebDavSyncRequest {
        val recents = recentDocumentsStore.observeRecentDocuments().first()
        val local = withContext(ioDispatcher) {
            recents.asSequence()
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
        return WebDavSyncRequest.Scheduled(file.absolutePath, remoteUrl)
    }
}
