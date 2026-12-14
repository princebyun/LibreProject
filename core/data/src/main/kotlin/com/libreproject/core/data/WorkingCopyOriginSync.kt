package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import java.io.File

/**
 * Coordinates origin timestamp conflict detection, durable atomic conflict-copy preservation,
 * and journal baseline tracking for [WorkingCopyCoordinator].
 */
internal class WorkingCopyOriginSync(
    private val originConnector: DocumentOriginConnector,
    private val sessionJournalDao: SessionJournalDao,
) {
    /**
     * Writes the working copy, as it is on disk, to the origin unless the origin changed after
     * [baselineOriginModifiedMillis]; then the working copy is preserved atomically as a conflict
     * copy instead and the external changes stay untouched.
     */
    suspend fun writeOriginUnlessChangedExternally(
        session: DocumentSession,
        baselineOriginModifiedMillis: Long,
    ): SaveOriginOutcome {
        val currentMeta = originConnector.resolveMetadata(session.originUri).getOrNull()
        // Providers without COLUMN_LAST_MODIFIED report 0L, which keeps the baseline at 0L and skips this check.
        val externallyChanged = currentMeta != null &&
            baselineOriginModifiedMillis > 0L &&
            currentMeta.lastModifiedMillis > baselineOriginModifiedMillis

        if (externallyChanged) {
            val now = System.currentTimeMillis()
            val conflictDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.CONFLICTS_DIR)
                .apply { mkdirs() }
            val conflictName = WebDavSyncEngine.buildConflictCopyName(session.displayName, now)
            val conflictFile = File(conflictDir, conflictName)
            AtomicFiles.copyFileAtomically(File(session.workingFilePath), conflictFile)
            return SaveOriginOutcome.ConflictPreserved(
                CloudSyncConflict(
                    originUri = session.originUri,
                    conflictCopyUri = DocumentUri(conflictFile.toURI().toString()),
                    remoteDisplayName = session.displayName,
                    detectedAtEpochMillis = now,
                ),
            )
        }

        originConnector.writeFromWorkingFile(File(session.workingFilePath), session.originUri).getOrThrow()
        sessionJournalDao.updateState(
            sessionId = session.sessionId.value,
            state = WorkingCopyCoordinator.STATE_ACTIVE,
            timestamp = System.currentTimeMillis(),
            unflushed = false,
        )
        return SaveOriginOutcome.Saved(originModifiedMillis = recordOriginBaseline(session))
    }

    /** Reads the origin's new modification time after a write and stores it as the conflict baseline. */
    suspend fun recordOriginBaseline(session: DocumentSession): Long {
        val millis = currentOriginModifiedMillis(session.originUri)
        sessionJournalDao.updateOriginBaseline(session.sessionId.value, millis)
        return millis
    }

    suspend fun acceptOriginBaseline(session: DocumentSession, originModifiedMillis: Long) {
        sessionJournalDao.updateOriginBaseline(session.sessionId.value, originModifiedMillis)
    }

    /** `0L` when unknown, which disables timestamp conflict detection rather than raising false conflicts. */
    fun currentOriginModifiedMillis(uri: DocumentUri): Long =
        originConnector.resolveMetadata(uri).getOrNull()?.lastModifiedMillis ?: 0L
}
