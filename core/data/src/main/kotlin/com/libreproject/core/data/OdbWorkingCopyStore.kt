package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight studio-editable working draft persisted atomically under
 * `working_sessions/<sessionId>/base_draft.json` so Base Studio edits survive OS process death
 * without copying multi-megabyte embedded Firebird/HSQLDB databases on every checkpoint.
 */
data class OdbWorkingDraft(
    val tables: List<OdbTableData>,
    val savedQueries: List<OdbSavedQuery>,
    val selectedTableName: String = "",
    val sqlDraft: String = "",
    val selectedFormId: String? = null,
    val activeFormRecordIndex: Int = 0,
    val formFieldDraft: List<String>? = null,
    /** The table [formFieldDraft] was typed for; `null` in drafts of earlier versions. */
    val formDraftTable: String? = null,
    val selectedReportId: String? = null,
)

data class AcquiredOdbSession(
    val sessionId: SessionId,
    val document: OdbDatabaseDocument,
    val recoveredDraft: OdbWorkingDraft? = null,
    val originBaselineModifiedMillis: Long = 0L,
    val recoveredFromCrash: Boolean = false,
    /** True when a previously stored recovery draft was unreadable and quarantined before opening origin. */
    val corruptDraftQuarantined: Boolean = false,
)

/** What [OdbWorkingCopyStore.markSavedToOrigin] recorded after a save. */
data class SavedOrigin(
    val originModifiedMillis: Long,
    /** Whether the edits made during the save are recoverable; `false` when there were none. */
    val remainingDraftStored: Boolean,
)

/**
 * Manages crash-recoverable Base Studio working drafts, Room [SessionJournalDao] entries,
 * [RecentDocumentDao] registration, and SAF URI grant release.
 *
 * Uses the shared `session_journals` table so [WorkingSandboxCleaner], [RecentDocumentsStore.remove],
 * and Home's pending-recovery indicator automatically coordinate with Base Studio sessions.
 */
@OptIn(ExperimentalSerializationApi::class)
@Singleton
class OdbWorkingCopyStore @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Process-lifetime scope for background `ON_STOP` / `onCleared` checkpoints and cleanups. */
    private val pendingOps = OriginTaskQueue(CoroutineScope(SupervisorJob() + ioDispatcher))

    /** Serializes open, checkpoint, save, and close I/O per origin URI. */
    private val originMutexes = ConcurrentHashMap<String, Mutex>()

    /** Sessions marked cleanly closed; stale background checkpoints for them become no-ops. */
    private val closedSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val sandboxCleaner = WorkingSandboxCleaner(originConnector, sessionJournalDao)
    private val recentDocuments = RecentDocumentsStore(recentDocumentDao, sessionJournalDao, originConnector, ioDispatcher)

    private suspend inline fun <T> withOriginLock(originUri: DocumentUri, action: () -> T): T {
        val mutex = originMutexes.computeIfAbsent(originUri.raw) { Mutex() }
        return mutex.withLock { action() }
    }

    /**
     * Registers [originUri] in Recent Documents and either recovers an unflushed working draft
     * left by a killed process or opens a clean journaled Base Studio session.
     */
    suspend fun openOrRecoverSession(
        originUri: DocumentUri,
        originDocument: OdbDatabaseDocument,
    ): AcquiredOdbSession = withContext(ioDispatcher) {
        pendingOps.awaitIdle(originUri)
        withOriginLock(originUri) {
            val meta = originConnector.resolveMetadata(originUri).getOrNull()
            val now = System.currentTimeMillis()
            suspendRunCatching {
                recentDocuments.recordOpened(
                    uri = originUri,
                    displayName = meta?.displayName ?: originDocument.summary.displayName,
                    mimeType = meta?.mimeType?.takeIf { it.isNotBlank() } ?: OdbDatabaseRepository.ODB_MIME_TYPE,
                    family = DocumentFamily.BASE,
                    sizeBytes = meta?.sizeBytes ?: 0L,
                )
            }

            val existing = runCatching { sessionJournalDao.findRecoverableByOrigin(originUri.raw) }.getOrNull()
            var corruptQuarantined = false

            if (existing != null && existing.hasUnflushedChanges) {
                val draftFile = File(existing.workingFilePath)
                val owned = isOwnedDraftFile(existing.sessionId, draftFile)
                if (owned && draftFile.isFile && draftFile.length() in 1L..MAX_DRAFT_MANIFEST_BYTES) {
                    val decoded = runCatching { readDraft(draftFile) }.getOrNull()

                    if (decoded != null) {
                        val merged = mergeDraftIntoDocument(originDocument, decoded)
                        sessionJournalDao.updateState(
                            sessionId = existing.sessionId,
                            state = WorkingCopyCoordinator.STATE_ACTIVE,
                            timestamp = now,
                            unflushed = true,
                        )
                        return@withOriginLock AcquiredOdbSession(
                            sessionId = SessionId(existing.sessionId),
                            document = merged,
                            recoveredDraft = decoded,
                            originBaselineModifiedMillis = existing.originLastModifiedMillis,
                            recoveredFromCrash = true,
                        )
                    }
                }
                // Corrupt, oversized, or missing draft file: quarantine if present and open origin cleanly.
                if (owned && draftFile.isFile) {
                    quarantineCorruptDraft(existing.sessionId, draftFile)
                    corruptQuarantined = true
                }
                forgetJournaledSession(existing)
            } else if (existing != null) {
                forgetJournaledSession(existing)
            }

            val freshSessionId = SessionId("$BASE_SESSION_PREFIX${UUID.randomUUID()}")
            val draftFile = draftFileFor(freshSessionId)
            // The time the content was read, not now: a change in between must still count as external.
            val baseline = originDocument.originModifiedMillis.takeIf { it > 0L } ?: meta?.lastModifiedMillis ?: 0L
            sessionJournalDao.upsert(
                SessionJournalEntity(
                    sessionId = freshSessionId.value,
                    originUriRaw = originUri.raw,
                    workingFilePath = draftFile.absolutePath,
                    displayName = originDocument.summary.displayName,
                    mimeType = OdbDatabaseRepository.ODB_MIME_TYPE,
                    state = WorkingCopyCoordinator.STATE_ACTIVE,
                    originLastModifiedMillis = baseline,
                    lastCheckpointMillis = now,
                    hasUnflushedChanges = false,
                ),
            )
            AcquiredOdbSession(
                sessionId = freshSessionId,
                document = originDocument,
                originBaselineModifiedMillis = baseline,
                recoveredFromCrash = false,
                corruptDraftQuarantined = corruptQuarantined,
            )
        }
    }

    /**
     * Atomically writes [draft] to `working_sessions/<sessionId>/base_draft.json` and marks the
     * Room journal recoverable. Updates the journal before creating the session directory so a
     * concurrent [WorkingSandboxCleaner] run never treats the new directory as orphaned.
     */
    suspend fun checkpointDraft(
        sessionId: SessionId,
        originUri: DocumentUri,
        displayName: String,
        originBaselineModifiedMillis: Long,
        draft: OdbWorkingDraft,
        journalState: String = WorkingCopyCoordinator.STATE_ACTIVE,
    ): Result<Unit> = withContext(ioDispatcher) {
        pendingOps.awaitIdle(originUri)
        withOriginLock(originUri) {
            suspendRunCatching {
                if (sessionId.value in closedSessionIds) return@suspendRunCatching
                writeDraftLocked(
                    sessionId = sessionId,
                    originUri = originUri,
                    displayName = displayName,
                    originBaselineModifiedMillis = originBaselineModifiedMillis,
                    draft = draft,
                    journalState = journalState,
                )
            }
        }
    }

    /**
     * Process-scoped checkpoint for `ON_STOP`: completes even if the ViewModel is cleared right
     * after backgrounding, and serializes ahead of any subsequent reopen of [originUri]. Completes
     * with whether the draft is stored.
     */
    fun checkpointDraftInBackground(
        sessionId: SessionId,
        originUri: DocumentUri,
        displayName: String,
        originBaselineModifiedMillis: Long,
        draft: OdbWorkingDraft,
    ): Deferred<Boolean> {
        val stored = CompletableDeferred<Boolean>()
        val job = pendingOps.enqueue(originUri) {
            withOriginLock(originUri) {
                if (sessionId.value in closedSessionIds) return@withOriginLock
                val written = suspendRunCatching {
                    writeDraftLocked(
                        sessionId = sessionId,
                        originUri = originUri,
                        displayName = displayName,
                        originBaselineModifiedMillis = originBaselineModifiedMillis,
                        draft = draft,
                        journalState = WorkingCopyCoordinator.STATE_ACTIVE,
                    )
                }
                stored.complete(written.isSuccess)
            }
        }
        job.invokeOnCompletion { stored.complete(false) }
        return stored
    }

    /** Clears an existing draft checkpoint when the user reverts all edits back to clean while open. */
    suspend fun clearDraftWhileOpen(
        sessionId: SessionId,
        originUri: DocumentUri,
    ) = withContext(ioDispatcher) {
        pendingOps.awaitIdle(originUri)
        withOriginLock(originUri) {
            if (sessionId.value in closedSessionIds) return@withOriginLock
            runCatching {
                sessionJournalDao.updateState(
                    sessionId = sessionId.value,
                    state = WorkingCopyCoordinator.STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = false,
                )
                sandboxCleaner.deleteSessionDirectoryIfOwned(
                    sessionId.value,
                    draftFileFor(sessionId).absolutePath,
                )
            }
        }
    }

    /**
     * Records a successful save to the origin `.odb`, refreshing Recent Documents file size and
     * either clearing the draft (if clean) or immediately re-checkpointing edits made while saving.
     */
    suspend fun markSavedToOrigin(
        sessionId: SessionId,
        originUri: DocumentUri,
        displayName: String,
        remainingUnsavedDraft: OdbWorkingDraft?,
    ): SavedOrigin = withContext(ioDispatcher) {
        pendingOps.awaitIdle(originUri)
        withOriginLock(originUri) {
            val meta = originConnector.resolveMetadata(originUri).getOrNull()
            val newBaseline = meta?.lastModifiedMillis ?: 0L
            if (meta != null && meta.sizeBytes > 0L) {
                runCatching { recentDocumentDao.updateFileSize(originUri.raw, meta.sizeBytes) }
            }
            if (newBaseline > 0L) {
                runCatching { sessionJournalDao.updateOriginBaseline(sessionId.value, newBaseline) }
            }
            if (sessionId.value in closedSessionIds) return@withOriginLock SavedOrigin(newBaseline, remainingDraftStored = false)
            val stored = if (remainingUnsavedDraft != null) {
                suspendRunCatching {
                    writeDraftLocked(
                        sessionId = sessionId,
                        originUri = originUri,
                        displayName = displayName,
                        originBaselineModifiedMillis = newBaseline,
                        draft = remainingUnsavedDraft,
                        journalState = WorkingCopyCoordinator.STATE_ACTIVE,
                    )
                }
            } else {
                suspendRunCatching {
                    sessionJournalDao.updateState(
                        sessionId = sessionId.value,
                        state = WorkingCopyCoordinator.STATE_ACTIVE,
                        timestamp = System.currentTimeMillis(),
                        unflushed = false,
                    )
                    sandboxCleaner.deleteSessionDirectoryIfOwned(
                        sessionId.value,
                        draftFileFor(sessionId).absolutePath,
                    )
                }
            }
            SavedOrigin(newBaseline, remainingDraftStored = remainingUnsavedDraft != null && stored.isSuccess)
        }
    }

    /** Marks the session cleanly closed, deletes any draft directory, and drops unused URI grants. */
    suspend fun closeSessionClean(
        sessionId: SessionId,
        originUri: DocumentUri,
    ) = withContext(ioDispatcher) {
        closedSessionIds.add(sessionId.value)
        pendingOps.awaitIdle(originUri)
        withOriginLock(originUri) {
            closeSessionCleanLocked(sessionId, originUri)
        }
    }

    /**
     * Process-scoped teardown for `BaseStudioViewModel.onCleared()` or clean/discard close:
     * preserves [unsavedDraft] as `STATE_CLOSED_UNFLUSHED` when dirty, or marks [sessionId]
     * cleanly closed synchronously and deletes any draft directory on the background I/O scope.
     */
    fun releaseSessionInBackground(
        sessionId: SessionId,
        originUri: DocumentUri,
        displayName: String,
        originBaselineModifiedMillis: Long,
        unsavedDraft: OdbWorkingDraft?,
    ): Job {
        if (unsavedDraft == null) {
            closedSessionIds.add(sessionId.value)
        }
        return pendingOps.enqueue(originUri) {
            withOriginLock(originUri) {
                if (unsavedDraft != null && sessionId.value !in closedSessionIds) {
                    runCatching {
                        writeDraftLocked(
                            sessionId = sessionId,
                            originUri = originUri,
                            displayName = displayName,
                            originBaselineModifiedMillis = originBaselineModifiedMillis,
                            draft = unsavedDraft,
                            journalState = WorkingCopyCoordinator.STATE_CLOSED_UNFLUSHED,
                        )
                    }
                } else {
                    closeSessionCleanLocked(sessionId, originUri)
                }
            }
        }
    }

    private suspend fun writeDraftLocked(
        sessionId: SessionId,
        originUri: DocumentUri,
        displayName: String,
        originBaselineModifiedMillis: Long,
        draft: OdbWorkingDraft,
        journalState: String,
    ) {
        val draftFile = draftFileFor(sessionId)
        val sessionDir = draftFile.parentFile!!
        val now = System.currentTimeMillis()
        // Register recoverable journal before mkdirs/write so startup cleanup never races it.
        sessionJournalDao.upsert(
            SessionJournalEntity(
                sessionId = sessionId.value,
                originUriRaw = originUri.raw,
                workingFilePath = draftFile.absolutePath,
                displayName = displayName,
                mimeType = OdbDatabaseRepository.ODB_MIME_TYPE,
                state = journalState,
                originLastModifiedMillis = originBaselineModifiedMillis,
                lastCheckpointMillis = now,
                hasUnflushedChanges = true,
            ),
        )
        try {
            // Write each table into its own streamed per-table file (v2) so large multi-table databases
            // never fail a single 16 MiB blob cap or allocate one huge serialized String (#38).
            val generation = System.nanoTime().toString(36).replace("-", "n")
            val tableFiles = mutableListOf<String>()
            draft.tables.forEachIndexed { idx, table ->
                val tableFileName = "$TABLE_DRAFT_PREFIX${generation}_$idx.json"
                val tableFile = File(sessionDir, tableFileName)
                AtomicFiles.writeAtomically(tableFile) { fos ->
                    val out = BufferedOutputStream(fos)
                    json.encodeToStream(SerializedOdbTable.serializer(), table.toSerialized(), out)
                    out.flush()
                }
                tableFiles += tableFileName
            }
            val manifest = draft.toManifestSerialized(tableFiles)
            AtomicFiles.writeAtomically(draftFile) { fos ->
                val out = BufferedOutputStream(fos)
                json.encodeToStream(SerializedOdbWorkingDraft.serializer(), manifest, out)
                out.flush()
            }
            // Only now: until the new manifest is there, the previous one still names its own files.
            sessionDir.listFiles()
                .orEmpty()
                .filter { it.name.startsWith(TABLE_DRAFT_PREFIX) && it.name.endsWith(".json") && it.name !in tableFiles }
                .forEach { it.delete() }
        } catch (failure: Throwable) {
            val hasValidDraft = draftFile.isFile && draftFile.length() > 0L
            runCatching {
                sessionJournalDao.updateState(
                    sessionId = sessionId.value,
                    state = WorkingCopyCoordinator.STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = hasValidDraft,
                )
            }
            throw failure
        }
    }

    private fun readDraft(draftFile: File): OdbWorkingDraft {
        val payload = draftFile.inputStream().buffered().use { input ->
            json.decodeFromStream(SerializedOdbWorkingDraft.serializer(), input)
        }
        return when (payload.version) {
            DRAFT_SCHEMA_VERSION_V1 -> payload.toDomain()
            DRAFT_SCHEMA_VERSION_V2 -> {
                val sessionDir = draftFile.parentFile!!
                val loadedTables = payload.tableFiles.map { fileName ->
                    require(fileName.startsWith(TABLE_DRAFT_PREFIX) && fileName.endsWith(".json") && '/' !in fileName && '\\' !in fileName) {
                        "Invalid table draft file name: $fileName"
                    }
                    val tableFile = File(sessionDir, fileName)
                    require(tableFile.isFile && tableFile.length() in 1L..MAX_SINGLE_TABLE_DRAFT_BYTES) {
                        "Missing or oversized table draft file: $fileName"
                    }
                    tableFile.inputStream().buffered().use { input ->
                        json.decodeFromStream(SerializedOdbTable.serializer(), input).toDomain()
                    }
                }
                payload.toDomain(loadedTables)
            }
            else -> throw IllegalArgumentException("Unsupported Base draft version: ${payload.version}")
        }
    }

    private suspend fun closeSessionCleanLocked(sessionId: SessionId, originUri: DocumentUri) {
        suspendRunCatching {
            sandboxCleaner.forgetSession(sessionId.value, draftFileFor(sessionId).absolutePath)
            recentDocuments.releasePermissionIfUnlisted(originUri)
        }
    }

    private suspend fun forgetJournaledSession(entry: SessionJournalEntity) {
        suspendRunCatching { sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath) }
    }

    private fun quarantineCorruptDraft(sessionId: String, draftFile: File) {
        runCatching {
            val conflictsDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.CONFLICTS_DIR)
                .apply { mkdirs() }
            val safeId = sessionId.replace(Regex("""[^A-Za-z0-9._-]"""), "_").take(48)
            val target = File(conflictsDir, "corrupt_base_${System.currentTimeMillis()}_$safeId.json")
            AtomicFiles.copyFileAtomically(draftFile, target)
        }
    }

    private fun draftFileFor(sessionId: SessionId): File =
        File(File(originConnector.workingSessionsRootDir(), sessionId.value), DRAFT_FILE_NAME)

    private fun isOwnedDraftFile(sessionId: String, file: File): Boolean {
        val rootCanonical = runCatching { originConnector.workingSessionsRootDir().canonicalFile }.getOrNull()
            ?: return false
        val fileCanonical = runCatching { file.canonicalFile }.getOrNull() ?: return false
        val parent = fileCanonical.parentFile ?: return false
        return parent.parentFile == rootCanonical &&
            parent.name == sessionId &&
            fileCanonical.name == DRAFT_FILE_NAME
    }

    private fun mergeDraftIntoDocument(
        origin: OdbDatabaseDocument,
        draft: OdbWorkingDraft,
    ): OdbDatabaseDocument {
        val tables = draft.tables
        val queries = draft.savedQueries
        val refreshedForms = origin.forms.map { form ->
            val bound = tables.firstOrNull { it.name.equals(form.boundTable, ignoreCase = true) }
                ?: tables.firstOrNull()
            if (bound != null) form.copy(fields = bound.columns.map { it.name }) else form
        }
        val refreshedReports = origin.reports.map { report ->
            val bound = tables.firstOrNull { it.name.equals(report.sourceTableOrQuery, ignoreCase = true) }
                ?: tables.firstOrNull()
            if (bound != null) report.copy(summaryColumns = bound.columns.map { it.name }) else report
        }
        return origin.copy(
            summary = origin.summary.copy(
                tableEntries = tables.map { it.name },
                queryEntries = queries.map { it.name },
            ),
            tables = tables,
            savedQueries = queries,
            forms = refreshedForms,
            reports = refreshedReports,
        )
    }

    companion object {
        const val DRAFT_FILE_NAME = "base_draft.json"
        private const val TABLE_DRAFT_PREFIX = "table_"
        private const val BASE_SESSION_PREFIX = "base-"
        private const val DRAFT_SCHEMA_VERSION_V1 = 1
        private const val DRAFT_SCHEMA_VERSION_V2 = 2

        /** Upper bound for reading legacy v1 draft or v2 manifest. */
        private const val MAX_DRAFT_MANIFEST_BYTES = 16L * 1024L * 1024L

        /** Per-table streamed draft ceiling so multi-table databases do not hit one global 16 MiB cap (#38). */
        private const val MAX_SINGLE_TABLE_DRAFT_BYTES = 64L * 1024L * 1024L
    }
}

@Serializable
private data class SerializedOdbSavedQuery(
    val name: String,
    val sql: String,
    val folder: String = "",
)

@Serializable
private data class SerializedOdbWorkingDraft(
    val version: Int = 1,
    val tables: List<SerializedOdbTable> = emptyList(),
    val tableFiles: List<String> = emptyList(),
    val savedQueries: List<SerializedOdbSavedQuery> = emptyList(),
    val selectedTableName: String = "",
    val sqlDraft: String = "",
    val selectedFormId: String? = null,
    val activeFormRecordIndex: Int = 0,
    val formFieldDraft: List<String>? = null,
    val formDraftTable: String? = null,
    val selectedReportId: String? = null,
) {
    fun toDomain(overrideTables: List<OdbTableData>? = null): OdbWorkingDraft = OdbWorkingDraft(
        tables = overrideTables ?: tables.map { it.toDomain() },
        savedQueries = savedQueries.map { OdbSavedQuery(it.name, it.sql, it.folder) },
        selectedTableName = selectedTableName,
        sqlDraft = sqlDraft,
        selectedFormId = selectedFormId,
        activeFormRecordIndex = activeFormRecordIndex.coerceAtLeast(0),
        formFieldDraft = formFieldDraft,
        formDraftTable = formDraftTable,
        selectedReportId = selectedReportId,
    )
}

private fun OdbWorkingDraft.toManifestSerialized(tableFiles: List<String>): SerializedOdbWorkingDraft =
    SerializedOdbWorkingDraft(
        version = 2,
        tables = emptyList(),
        tableFiles = tableFiles,
        savedQueries = savedQueries.map { SerializedOdbSavedQuery(it.name, it.sql, it.folder) },
        selectedTableName = selectedTableName,
        sqlDraft = sqlDraft,
        selectedFormId = selectedFormId,
        activeFormRecordIndex = activeFormRecordIndex.coerceAtLeast(0),
        formFieldDraft = formFieldDraft,
        formDraftTable = formDraftTable,
        selectedReportId = selectedReportId,
    )
