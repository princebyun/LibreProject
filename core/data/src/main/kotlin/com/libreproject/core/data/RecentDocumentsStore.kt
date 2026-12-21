package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decoupled store for recent document queries and pinning so :feature:home never
 * transitively depends on native engine types (:core:lok-engine).
 */
@Singleton
class RecentDocumentsStore @Inject constructor(
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    private val originConnector: DocumentOriginConnector,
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

    suspend fun togglePin(uri: DocumentUri, pinned: Boolean) = withContext(ioDispatcher) {
        recentDocumentDao.setPinned(uri.raw, pinned)
    }

    suspend fun remove(uri: DocumentUri) = withContext(ioDispatcher) {
        recentDocumentDao.deleteByUri(uri.raw)
        // An open window or a crash-recovery copy still has to write this origin back: releasing
        // the permission now would make that save fail. The session's clean close releases it.
        val stillInUse = runCatching { sessionJournalDao.findRecoverableByOrigin(uri.raw) != null }
            .getOrDefault(true)
        if (!stillInUse) originConnector.releasePersistableUriPermission(uri)
    }
}
