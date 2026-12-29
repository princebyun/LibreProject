package com.libreproject.core.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "recent_documents")
data class RecentDocumentEntity(
    @PrimaryKey val uriRaw: String,
    val displayName: String,
    val mimeType: String,
    val familyName: String,
    val lastOpenedEpochMillis: Long,
    val fileSizeBytes: Long,
    val isPinned: Boolean = false,
)

@Entity(tableName = "session_journals")
data class SessionJournalEntity(
    @PrimaryKey val sessionId: String,
    val originUriRaw: String,
    val workingFilePath: String,
    val displayName: String,
    val mimeType: String,
    val state: String, // WorkingCopyCoordinator.STATE_*
    val originLastModifiedMillis: Long,
    val lastCheckpointMillis: Long,
    val hasUnflushedChanges: Boolean,
)

@Dao
interface RecentDocumentDao {
    @Query("SELECT * FROM recent_documents ORDER BY isPinned DESC, lastOpenedEpochMillis DESC")
    fun observeAll(): Flow<List<RecentDocumentEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecentDocumentEntity)

    /** Whether [uriRaw] is pinned; `null` when it is not listed. */
    @Query("SELECT isPinned FROM recent_documents WHERE uriRaw = :uriRaw")
    suspend fun findPinned(uriRaw: String): Boolean?

    /** [upsert] for a document that was just opened: a pin set earlier, or meanwhile, stays. */
    @Transaction
    suspend fun upsertKeepingPin(entity: RecentDocumentEntity) =
        upsert(entity.copy(isPinned = findPinned(entity.uriRaw) ?: entity.isPinned))

    @Query("UPDATE recent_documents SET isPinned = :pinned WHERE uriRaw = :uriRaw")
    suspend fun setPinned(uriRaw: String, pinned: Boolean)

    @Query("UPDATE recent_documents SET fileSizeBytes = :fileSizeBytes WHERE uriRaw = :uriRaw")
    suspend fun updateFileSize(uriRaw: String, fileSizeBytes: Long)

    @Query("DELETE FROM recent_documents WHERE uriRaw = :uriRaw")
    suspend fun deleteByUri(uriRaw: String)
}

@Dao
interface SessionJournalDao {
    @Query("SELECT * FROM session_journals WHERE originUriRaw = :originUriRaw AND state != 'CLOSED_CLEAN' ORDER BY lastCheckpointMillis DESC LIMIT 1")
    suspend fun findRecoverableByOrigin(originUriRaw: String): SessionJournalEntity?

    /** Not those of closed windows whose edits are still on their way to the origin. */
    @Query("SELECT originUriRaw FROM session_journals WHERE state NOT IN ('CLOSED_CLEAN', 'CLOSED_WRITING') AND hasUnflushedChanges = 1")
    fun observePendingRecoveryUris(): Flow<List<String>>

    @Query("SELECT sessionId FROM session_journals WHERE state != 'CLOSED_CLEAN' AND hasUnflushedChanges = 1")
    suspend fun findRecoverableSessionIds(): List<String>

    /** The same sessions as [observePendingRecoveryUris]. */
    @Query("SELECT * FROM session_journals WHERE state NOT IN ('CLOSED_CLEAN', 'CLOSED_WRITING') AND hasUnflushedChanges = 1 ORDER BY lastCheckpointMillis DESC")
    suspend fun listPendingRecoveries(): List<SessionJournalEntity>

    @Query("SELECT * FROM session_journals WHERE sessionId = :sessionId LIMIT 1")
    suspend fun findBySessionId(sessionId: String): SessionJournalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SessionJournalEntity)

    @Query("UPDATE session_journals SET state = :state, lastCheckpointMillis = :timestamp, hasUnflushedChanges = :unflushed WHERE sessionId = :sessionId")
    suspend fun updateState(sessionId: String, state: String, timestamp: Long, unflushed: Boolean)

    /** The origin modification time the working copy is known to be based on (conflict baseline). */
    @Query("UPDATE session_journals SET originLastModifiedMillis = :originModifiedMillis WHERE sessionId = :sessionId")
    suspend fun updateOriginBaseline(sessionId: String, originModifiedMillis: Long)

    /** Updates the origin URI and display name when an open session is renamed in place (G10). */
    @Query("UPDATE session_journals SET originUriRaw = :originUriRaw, displayName = :displayName WHERE sessionId = :sessionId")
    suspend fun updateOrigin(sessionId: String, originUriRaw: String, displayName: String)

    @Query("DELETE FROM session_journals WHERE sessionId = :sessionId")
    suspend fun delete(sessionId: String)

    /**
     * Deletes what no session needs any more: cleanly closed ones, and those without unsaved edits
     * last touched before [startedBefore] (their process is gone), except [liveSessionIds].
     */
    @Query(
        "DELETE FROM session_journals WHERE sessionId NOT IN (:liveSessionIds) AND " +
            "(state = 'CLOSED_CLEAN' OR (hasUnflushedChanges = 0 AND lastCheckpointMillis < :startedBefore))",
    )
    suspend fun deleteFinished(startedBefore: Long, liveSessionIds: Set<String>)
}

@Database(
    entities = [RecentDocumentEntity::class, SessionJournalEntity::class],
    version = LibreDatabase.CURRENT_VERSION,
    exportSchema = true,
)
abstract class LibreDatabase : RoomDatabase() {
    abstract fun recentDocumentDao(): RecentDocumentDao
    abstract fun sessionJournalDao(): SessionJournalDao

    companion object {
        const val CURRENT_VERSION = 1
    }
}

/**
 * Registered Room migrations for [LibreDatabase] (G8).
 * Every future version bump must append its `Migration(n, n + 1)` here and add a matching
 * migration verification case in `LibreDatabaseMigrationTest`.
 */
object LibreDatabaseMigrations {
    val ALL: Array<Migration> = emptyArray()
}
