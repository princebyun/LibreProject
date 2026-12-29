package com.libreproject.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** How [WorkingCopyCoordinator.finishOriginWrite] ended. */
sealed interface OriginWriteResult {
    /** Written, or nothing left to write: the document was opened again and its window saves it now. */
    data object Done : OriginWriteResult

    /** The origin changed elsewhere meanwhile; the edits are a kept copy. */
    data class ConflictKept(val displayName: String) : OriginWriteResult

    /** The edits stay in the working copy. */
    data class Failed(val displayName: String, val cause: Throwable) : OriginWriteResult
}

/** Makes sure that an origin write goes on when the process ends before it is done. */
fun interface OriginWriteQueue {
    fun enqueue(sessionId: String)

    companion object {
        val NONE = OriginWriteQueue { }
    }
}

class WorkManagerOriginWriteQueue @Inject constructor(
    @ApplicationContext private val context: Context,
) : OriginWriteQueue {
    override fun enqueue(sessionId: String) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            "origin_write_$sessionId",
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<OriginWriteWorker>()
                .setInputData(workDataOf(OriginWriteWorker.KEY_SESSION_ID to sessionId))
                .build(),
        )
    }
}

/**
 * Finishes writing the working copy of a closed window to its origin (G22). The write itself runs in
 * [WorkingCopyCoordinator]: this keeps the process alive for it and repeats it after a failure.
 */
@HiltWorker
class OriginWriteWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val coordinator: WorkingCopyCoordinator,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val sessionId = inputData.getString(KEY_SESSION_ID) ?: return Result.failure()
        return when (val result = coordinator.finishOriginWrite(sessionId)) {
            OriginWriteResult.Done -> Result.success()
            is OriginWriteResult.ConflictKept -> {
                SaveNotifier.notifySaveConflict(applicationContext, result.displayName)
                Result.success()
            }
            is OriginWriteResult.Failed -> {
                val worthRetrying = result.cause !is OriginNotWritableException && result.cause !is SecurityException
                if (worthRetrying && runAttemptCount < MAX_RETRIES) return Result.retry()
                coordinator.giveUpOriginWrite(sessionId)
                SaveNotifier.notifySaveFailed(applicationContext, result.displayName)
                Result.failure()
            }
        }
    }

    companion object {
        const val KEY_SESSION_ID = "session_id"
        private const val MAX_RETRIES = 3
    }
}
