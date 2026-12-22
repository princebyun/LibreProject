package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.KeptCopyKind
import java.io.File

/**
 * Coordinates origin timestamp conflict detection, durable atomic conflict-copy preservation,
 * recent-document size refresh, and journal baseline tracking for [WorkingCopyCoordinator].
 */
internal class WorkingCopyOriginSync(
    private val originConnector: DocumentOriginConnector,
    private val sessionJournalDao: SessionJournalDao,
    private val recentDocumentDao: RecentDocumentDao,
) {
    private val versions = DocumentVersionFiles(originConnector)

    /** Replaces the origin with the working copy as it is on disk; what it held before becomes a version. */
    fun writeOrigin(session: DocumentSession) {
        versions.keepCurrent(session.originUri)
        originConnector.writeFromWorkingFile(File(session.workingFilePath), session.originUri).getOrThrow()
    }

    /** The document is encrypted from now on: no readable version of it may stay behind. */
    fun forgetVersions(session: DocumentSession) = versions.clear(session.originUri)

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
        if (currentMeta != null && currentMeta.isModifiedSince(baselineOriginModifiedMillis)) {
            val now = System.currentTimeMillis()
            val conflictFile = File(
                KeptCopyFiles.directory(originConnector),
                KeptCopyFiles.nameFor(session.displayName, KeptCopyKind.CONFLICT, now),
            )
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

        writeOrigin(session)
        sessionJournalDao.updateState(
            sessionId = session.sessionId.value,
            state = WorkingCopyCoordinator.STATE_ACTIVE,
            timestamp = System.currentTimeMillis(),
            unflushed = false,
        )
        return SaveOriginOutcome.Saved(originModifiedMillis = recordOriginBaseline(session))
    }

    /**
     * Reads the origin's new metadata after a write, updates the conflict baseline, and refreshes
     * the cached recent-document size so the home list reflects post-save growth immediately.
     */
    suspend fun recordOriginBaseline(session: DocumentSession): Long {
        val meta = originConnector.resolveMetadata(session.originUri).getOrNull()
        val millis = meta?.lastModifiedMillis ?: 0L
        sessionJournalDao.updateOriginBaseline(session.sessionId.value, millis)
        val sizeBytes = meta?.sizeBytes?.takeIf { it > 0L }
            ?: File(session.workingFilePath).length().takeIf { it > 0L }
        if (sizeBytes != null) {
            recentDocumentDao.updateFileSize(session.originUri.raw, sizeBytes)
        }
        return millis
    }

    /** Refreshes the cached recent-document file size after a flush-on-close origin write. */
    suspend fun refreshRecentFileSize(session: DocumentSession) {
        val sizeBytes = originConnector.resolveMetadata(session.originUri).getOrNull()
            ?.sizeBytes
            ?.takeIf { it > 0L }
            ?: File(session.workingFilePath).length().takeIf { it > 0L }
        if (sizeBytes != null) {
            recentDocumentDao.updateFileSize(session.originUri.raw, sizeBytes)
        }
    }

    suspend fun acceptOriginBaseline(session: DocumentSession, originModifiedMillis: Long) {
        sessionJournalDao.updateOriginBaseline(session.sessionId.value, originModifiedMillis)
    }

    /** `0L` when unknown, which disables timestamp conflict detection rather than raising false conflicts. */
    fun currentOriginModifiedMillis(uri: DocumentUri): Long =
        originConnector.resolveMetadata(uri).getOrNull()?.lastModifiedMillis ?: 0L
}
