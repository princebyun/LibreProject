package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class AcquiredDocumentSession(
    val session: DocumentSession,
    val recoveredFromCrash: Boolean,
)

/**
 * Coordinates the persistent SSOT between SAF/local origins, internal NVMe WorkingCopy sandboxes,
 * Room crash-recovery journals, and the native LokEngineGateway.
 */
@Singleton
class WorkingCopyCoordinator @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    private val lokEngineGateway: LokEngineGateway,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    fun observeRecentDocuments(): Flow<List<RecentDocument>> {
        return combine(
            recentDocumentDao.observeAll(),
            sessionJournalDao.observePendingRecoveryUris(),
        ) { recents, pendingRecoveryUris ->
            val pendingSet = pendingRecoveryUris.toSet()
            recents.map { entity ->
                RecentDocument(
                    uri = DocumentUri(entity.uriRaw),
                    displayName = entity.displayName,
                    mimeType = entity.mimeType,
                    family = runCatching { DocumentFamily.valueOf(entity.familyName) }
                        .getOrDefault(DocumentFamily.WRITER),
                    lastOpenedEpochMillis = entity.lastOpenedEpochMillis,
                    fileSizeBytes = entity.fileSizeBytes,
                    isPinned = entity.isPinned,
                    hasPendingRecovery = entity.uriRaw in pendingSet,
                )
            }
        }
    }

    suspend fun togglePinRecent(uri: DocumentUri, pinned: Boolean) = withContext(ioDispatcher) {
        recentDocumentDao.setPinned(uri.raw, pinned)
    }

    suspend fun removeRecent(uri: DocumentUri) = withContext(ioDispatcher) {
        recentDocumentDao.deleteByUri(uri.raw)
    }

    suspend fun acquireAndOpenSession(
        originUri: DocumentUri,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<AcquiredDocumentSession> = withContext(ioDispatcher) {
        runCatching {
            val metadata = originConnector.resolveMetadata(originUri).getOrThrow()
            val recoverable = sessionJournalDao.findRecoverableByOrigin(originUri.raw)
            val recoverableFile = recoverable?.workingFilePath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }

            val sessionId: SessionId
            val workingFile: File
            val recovered: Boolean

            if (recoverable != null && recoverableFile != null && recoverable.hasUnflushedChanges) {
                sessionId = SessionId(recoverable.sessionId)
                workingFile = recoverableFile
                recovered = true
            } else {
                sessionId = SessionId(UUID.randomUUID().toString())
                val safeExt = metadata.displayName.substringAfterLast('.', "odt").lowercase()
                val sessionDir = File(originConnector.workingSessionsRootDir(), sessionId.value).apply { mkdirs() }
                workingFile = File(sessionDir, "document.$safeExt")
                originConnector.copyToWorkingFile(originUri, workingFile).getOrThrow()
                recovered = false
            }

            val now = System.currentTimeMillis()
            // Write OPENING_IN_PROGRESS before entering native C++ parser to isolate SIGSEGV crashes.
            sessionJournalDao.upsert(
                SessionJournalEntity(
                    sessionId = sessionId.value,
                    originUriRaw = originUri.raw,
                    workingFilePath = workingFile.absolutePath,
                    displayName = metadata.displayName,
                    mimeType = metadata.mimeType,
                    state = STATE_OPENING,
                    originLastModifiedMillis = metadata.lastModifiedMillis,
                    lastCheckpointMillis = now,
                    hasUnflushedChanges = recovered,
                ),
            )

            val session = lokEngineGateway.openSession(
                sessionId = sessionId,
                workingFilePath = workingFile.absolutePath,
                displayName = metadata.displayName,
                mimeType = metadata.mimeType,
                originUriRaw = originUri.raw,
                password = password,
                readOnly = readOnly,
            ).getOrThrow()

            sessionJournalDao.updateState(
                sessionId = sessionId.value,
                state = STATE_ACTIVE,
                timestamp = System.currentTimeMillis(),
                unflushed = recovered,
            )

            recentDocumentDao.upsert(
                RecentDocumentEntity(
                    uriRaw = originUri.raw,
                    displayName = metadata.displayName,
                    mimeType = metadata.mimeType,
                    familyName = session.family.name,
                    lastOpenedEpochMillis = now,
                    fileSizeBytes = metadata.sizeBytes.takeIf { it > 0L } ?: workingFile.length(),
                ),
            )

            AcquiredDocumentSession(session = session, recoveredFromCrash = recovered)
        }
    }

    suspend fun checkpointWorkingCopy(session: DocumentSession): Result<Unit> = withContext(ioDispatcher) {
        lokEngineGateway.saveWorkingCopy(session.sessionId).onSuccess {
            sessionJournalDao.updateState(
                sessionId = session.sessionId.value,
                state = STATE_ACTIVE,
                timestamp = System.currentTimeMillis(),
                unflushed = true,
            )
        }
    }

    suspend fun flushAndCloseSession(session: DocumentSession, flushToOrigin: Boolean): Result<Unit> =
        withContext(ioDispatcher) {
            runCatching {
                if (flushToOrigin && !session.isReadOnly) {
                    lokEngineGateway.saveWorkingCopy(session.sessionId).getOrThrow()
                    originConnector.writeFromWorkingFile(File(session.workingFilePath), session.originUri).getOrThrow()
                }
                lokEngineGateway.closeSession(session.sessionId)
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = STATE_CLOSED_CLEAN,
                    timestamp = System.currentTimeMillis(),
                    unflushed = false,
                )
            }
        }

    suspend fun exportWorkingCopy(
        session: DocumentSession,
        targetUri: DocumentUri,
        formatFilter: String?,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val exportTemp = File(File(session.workingFilePath).parentFile, "export_tmp")
            lokEngineGateway.saveWorkingCopy(
                sessionId = session.sessionId,
                exportFormatFilter = formatFilter,
                targetPath = exportTemp.absolutePath,
            ).getOrThrow()
            val source = if (exportTemp.exists()) exportTemp else File(session.workingFilePath)
            originConnector.writeFromWorkingFile(source, targetUri).getOrThrow()
            exportTemp.delete()
            Unit
        }
    }

    companion object {
        const val STATE_OPENING = "OPENING_IN_PROGRESS"
        const val STATE_ACTIVE = "ACTIVE"
        const val STATE_CLOSED_CLEAN = "CLOSED_CLEAN"
    }
}
