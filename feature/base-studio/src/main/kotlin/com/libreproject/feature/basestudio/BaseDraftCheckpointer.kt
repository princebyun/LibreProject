package com.libreproject.feature.basestudio

import com.libreproject.core.data.AcquiredOdbSession
import com.libreproject.core.data.OdbWorkingCopyStore
import com.libreproject.core.data.OdbWorkingDraft
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the recoverable working draft of the open Base session in step with [currentState]: the
 * debounced checkpoint, the immediate one when the app is backgrounded, and the final release.
 */
internal class BaseDraftCheckpointer(
    private val store: OdbWorkingCopyStore,
    private val scope: CoroutineScope,
    private val currentState: () -> BaseStudioUiState,
) {
    private class Session(val id: SessionId, val originUri: DocumentUri)

    private var session: Session? = null

    /** The origin version the open edits are based on; a newer origin is a conflict. */
    var originBaselineModifiedMillis: Long = 0L
        private set
    private var idleCheckpointJob: Job? = null
    private var lastCheckpointedDraft: OdbWorkingDraft? = null
    private var closedCleanly: Boolean = false

    /** A database is about to be opened: no draft is written until [attach]. */
    fun prepareForOpening() {
        cancelIdleCheckpoint()
        closedCleanly = false
    }

    fun attach(originUri: DocumentUri, acquired: AcquiredOdbSession) {
        session = Session(acquired.sessionId, originUri)
        originBaselineModifiedMillis = acquired.originBaselineModifiedMillis
        lastCheckpointedDraft = acquired.recoveredDraft
    }

    fun cancelIdleCheckpoint() {
        idleCheckpointJob?.cancel()
        idleCheckpointJob = null
    }

    /** Schedules a checkpoint of unsaved edits, or drops the stored draft once everything was reverted. */
    fun syncSchedule() {
        val loaded = currentState() as? BaseStudioUiState.Loaded ?: return
        val active = session ?: return
        cancelIdleCheckpoint()
        if (!loaded.hasUnsavedChanges) {
            if (lastCheckpointedDraft != null) {
                lastCheckpointedDraft = null
                scope.launch { store.clearDraftWhileOpen(active.id, active.originUri) }
            }
            return
        }
        idleCheckpointJob = scope.launch {
            delay(BaseStudioViewModel.AUTO_CHECKPOINT_IDLE_DELAY_MS)
            val current = currentState() as? BaseStudioUiState.Loaded ?: return@launch
            if (!current.hasUnsavedChanges || closedCleanly) return@launch
            val draft = current.toWorkingDraft()
            if (draft == lastCheckpointedDraft) return@launch
            store.checkpointDraft(
                sessionId = active.id,
                originUri = active.originUri,
                displayName = current.document.summary.displayName,
                originBaselineModifiedMillis = originBaselineModifiedMillis,
                draft = draft,
            ).onSuccess {
                lastCheckpointedDraft = draft
            }
        }
    }

    /** The app left the foreground: checkpoint now, in the process scope, instead of waiting. */
    fun checkpointInBackground() {
        cancelIdleCheckpoint()
        if (closedCleanly) return
        val loaded = currentState() as? BaseStudioUiState.Loaded ?: return
        val active = session ?: return
        if (!loaded.hasUnsavedChanges) return
        val draft = loaded.toWorkingDraft()
        if (draft == lastCheckpointedDraft) return
        lastCheckpointedDraft = draft
        store.checkpointDraftInBackground(
            sessionId = active.id,
            originUri = active.originUri,
            displayName = loaded.document.summary.displayName,
            originBaselineModifiedMillis = originBaselineModifiedMillis,
            draft = draft,
        )
    }

    /** [savedDocument] was written to the origin; [remainingDraft] holds edits made during the write. */
    suspend fun onSavedToOrigin(savedDocument: OdbDatabaseDocument, remainingDraft: OdbWorkingDraft?) {
        session?.let { active ->
            originBaselineModifiedMillis = store.markSavedToOrigin(
                sessionId = active.id,
                originUri = savedDocument.uri,
                displayName = savedDocument.summary.displayName,
                remainingUnsavedDraft = remainingDraft,
            )
        }
        lastCheckpointedDraft = remainingDraft
    }

    /** The user gave up the unsaved edits for the origin's version: nothing may be recovered from them. */
    suspend fun discardDraft() {
        cancelIdleCheckpoint()
        lastCheckpointedDraft = null
        session?.let { store.clearDraftWhileOpen(it.id, it.originUri) }
    }

    /** Ends the session with nothing left to recover (saved, unchanged or discarded). */
    fun closeClean() {
        cancelIdleCheckpoint()
        lastCheckpointedDraft = null
        closedCleanly = true
        release(unsavedDraft = null)
    }

    /**
     * Hands the Base session to [OdbWorkingCopyStore]'s process-scoped teardown instead of blocking
     * the main thread. Unsaved edits are checkpointed as `STATE_CLOSED_UNFLUSHED` for recovery.
     */
    fun releaseOnTeardown() {
        cancelIdleCheckpoint()
        if (closedCleanly) return
        val loaded = currentState() as? BaseStudioUiState.Loaded
        release(unsavedDraft = loaded?.takeIf { it.hasUnsavedChanges }?.toWorkingDraft())
    }

    private fun release(unsavedDraft: OdbWorkingDraft?) {
        val active = session ?: return
        store.releaseSessionInBackground(
            sessionId = active.id,
            originUri = active.originUri,
            displayName = (currentState() as? BaseStudioUiState.Loaded)?.document?.summary?.displayName.orEmpty(),
            originBaselineModifiedMillis = originBaselineModifiedMillis,
            unsavedDraft = unsavedDraft,
        )
    }
}
