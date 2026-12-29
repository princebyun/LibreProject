package com.libreproject.core.data.testing

import com.libreproject.core.data.WorkingCopyCoordinator
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

/** In-memory [RecentDocumentDao]; rows keep insertion order (the SQL ordering is not reproduced). */
class InMemoryRecentDocumentDao(
    initial: List<RecentDocumentEntity> = emptyList(),
) : RecentDocumentDao {
    private val rows = MutableStateFlow(initial)

    override fun observeAll(): Flow<List<RecentDocumentEntity>> = rows

    override suspend fun upsert(entity: RecentDocumentEntity) {
        rows.value = rows.value.filterNot { it.uriRaw == entity.uriRaw } + entity
    }

    override suspend fun findPinned(uriRaw: String): Boolean? =
        rows.value.firstOrNull { it.uriRaw == uriRaw }?.isPinned

    override suspend fun setPinned(uriRaw: String, pinned: Boolean) =
        updateRow(uriRaw) { it.copy(isPinned = pinned) }

    override suspend fun updateFileSize(uriRaw: String, fileSizeBytes: Long) =
        updateRow(uriRaw) { it.copy(fileSizeBytes = fileSizeBytes) }

    override suspend fun deleteByUri(uriRaw: String) {
        rows.value = rows.value.filterNot { it.uriRaw == uriRaw }
    }

    private fun updateRow(uriRaw: String, transform: (RecentDocumentEntity) -> RecentDocumentEntity) {
        rows.value = rows.value.map { if (it.uriRaw == uriRaw) transform(it) else it }
    }
}

/** In-memory [SessionJournalDao] with the same row selection as the Room queries. */
class InMemorySessionJournalDao : SessionJournalDao {
    private val rows = MutableStateFlow<Map<String, SessionJournalEntity>>(emptyMap())

    /** Journal rows by session id, in insertion order. */
    val entries: Map<String, SessionJournalEntity> get() = rows.value

    override suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity? = entries.values
        .filter { it.originUriRaw == originUriRaw && it.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN }
        .maxByOrNull { it.lastCheckpointMillis }

    override fun observePendingRecoveryUris(): Flow<List<String>> =
        rows.map { current -> current.values.filter(::isShownRecovery).map { it.originUriRaw } }

    override suspend fun findRecoverableSessionIds(): List<String> =
        entries.values.filter(::isPendingRecovery).map { it.sessionId }

    override suspend fun listPendingRecoveries(): List<SessionJournalEntity> =
        entries.values.filter(::isShownRecovery).sortedByDescending { it.lastCheckpointMillis }

    override suspend fun findBySessionId(sessionId: String): SessionJournalEntity? = entries[sessionId]

    override suspend fun upsert(entity: SessionJournalEntity) {
        rows.value = rows.value + (entity.sessionId to entity)
    }

    override suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean) =
        updateRow(sessionId) { it.copy(state = state, lastCheckpointMillis = timestamp, hasUnflushedChanges = unflushed) }

    override suspend fun updateOriginBaseline(sessionId: String, originModifiedMillis: Long) =
        updateRow(sessionId) { it.copy(originLastModifiedMillis = originModifiedMillis) }

    override suspend fun updateOrigin(sessionId: String, originUriRaw: String, displayName: String) =
        updateRow(sessionId) { it.copy(originUriRaw = originUriRaw, displayName = displayName) }

    override suspend fun delete(sessionId: String) {
        rows.value = rows.value - sessionId
    }

    override suspend fun deleteFinished(startedBefore: Long, liveSessionIds: Set<String>) {
        rows.value = rows.value.filterValues { row ->
            row.sessionId in liveSessionIds || row.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN &&
                (row.hasUnflushedChanges || row.lastCheckpointMillis >= startedBefore)
        }
    }

    private fun isPendingRecovery(row: SessionJournalEntity): Boolean =
        row.state != WorkingCopyCoordinator.STATE_CLOSED_CLEAN && row.hasUnflushedChanges

    private fun isShownRecovery(row: SessionJournalEntity): Boolean =
        isPendingRecovery(row) && row.state != WorkingCopyCoordinator.STATE_CLOSED_WRITING

    private fun updateRow(sessionId: String, transform: (SessionJournalEntity) -> SessionJournalEntity) {
        val current = rows.value[sessionId] ?: return
        rows.value = rows.value + (sessionId to transform(current))
    }
}
