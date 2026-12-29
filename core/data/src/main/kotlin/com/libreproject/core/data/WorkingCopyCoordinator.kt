package com.libreproject.core.data

import com.libreproject.core.common.AppDiagnosticsLog
import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.CsvExportOptions
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.KeptCopyKind
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.ReadingText
import com.libreproject.core.model.SessionId
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.TwipRect
import com.libreproject.core.model.ViewId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class AcquiredDocumentSession(
    val session: DocumentSession,
    val recoveredFromCrash: Boolean,
    val originBaselineModifiedMillis: Long = 0L,
    /**
     * A crash-recovery copy with unsaved edits that could not be reopened (it crashed or failed while
     * opening) was set aside here instead of being deleted; the document opened fresh from its origin.
     */
    val quarantinedRecoveryCopy: DocumentUri? = null,
    /** `true` when quarantining a broken recovery copy failed (e.g. disk full) so it was left untouched. */
    val recoveryQuarantineFailed: Boolean = false,
    /** `false` when the origin rejects writes, which is why [session] is read-only then. */
    val isOriginWritable: Boolean = true,
    /** `true` when the origin supports in-place renaming while open (G10). */
    val isOriginRenameable: Boolean = isOriginWritable,
    /** Security state verified over plaintext during sealed open so encrypted+signed docs verify cleanly (#22). */
    val initialSecurityState: DocumentSecurityState? = null,
)

sealed interface SaveOriginOutcome {
    /**
     * @param originModifiedMillis the origin's modification time read back right after the write;
     * the next conflict check must use it as its baseline (`0L` = provider reports no timestamp).
     */
    data class Saved(val originModifiedMillis: Long) : SaveOriginOutcome
    data class ConflictPreserved(val conflict: CloudSyncConflict) : SaveOriginOutcome
}

/**
 * A closing write-back found the origin changed outside the app since [WorkingCopyCoordinator]'s
 * baseline: the origin was left untouched, the local edits kept as [outcome]'s conflict copy, and
 * the session stays open.
 */
class OriginChangedExternallyException(
    val outcome: SaveOriginOutcome.ConflictPreserved,
) : IllegalStateException("The original file changed outside the app; local edits were kept as a conflict copy")

data class StagedAuxiliaryFile(
    val displayName: String,
    val localFilePath: String,
)

/**
 * Coordinates the persistent SSOT between SAF/local origins, internal NVMe WorkingCopy sandboxes,
 * Room crash-recovery journals, and the native LokEngineGateway.
 *
 * Per-session I/O (save, checkpoint, export, print, password sealing, close) is serialized by a
 * per-session [Mutex] so autosave checkpoints, user saves, and teardown never race on the same
 * working copy file.
 */
@Singleton
class WorkingCopyCoordinator @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    private val lokEngineGateway: LokEngineGateway,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val securityInspector: DocumentSecurityInspector = DocumentSecurityInspector(ioDispatcher),
    private val webDavSaveNotifier: WebDavSaveNotifier = WebDavSaveNotifier.NONE,
    private val originWriteQueue: OriginWriteQueue = OriginWriteQueue.NONE,
    private val webDavUploadQueue: WebDavUploadQueue = WebDavUploadQueue.NONE,
) {
    /**
     * Process-lifetime scope (this class is a @Singleton) for teardown work that must outlive a
     * ViewModel, so `onCleared()` never blocks the main thread on native/Room I/O.
     */
    private val pendingReleases = OriginTaskQueue(CoroutineScope(SupervisorJob() + ioDispatcher))

    /** Journal rows last touched before this belong to an earlier process. */
    private val startedAtMillis = System.currentTimeMillis()

    /** Per-session lock serializing concurrent saves, checkpoints, exports, prints, and close. */
    private val sessionMutexes = ConcurrentHashMap<String, Mutex>()

    /**
     * Sessions opening or open in this process. Their directories may not be in the journal as
     * recoverable yet (a fresh copy is not), so the startup cleanup must skip them explicitly.
     */
    private val liveSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val sealingStore = SessionSealingStore(lokEngineGateway, securityInspector)
    private val originSync = WorkingCopyOriginSync(originConnector, sessionJournalDao, recentDocumentDao)
    private val auxiliaryExporter = WorkingCopyAuxiliaryExporter(originConnector, lokEngineGateway, sealingStore)
    private val sandboxCleaner = WorkingSandboxCleaner(originConnector, sessionJournalDao)
    private val recentDocuments = RecentDocumentsStore(recentDocumentDao, sessionJournalDao, originConnector, ioDispatcher)

    private suspend inline fun <T> withSessionLock(sessionId: SessionId, action: () -> T): T {
        val mutex = sessionMutexes.computeIfAbsent(sessionId.value) { Mutex() }
        return mutex.withLock { action() }
    }

    fun isPasswordSealed(sessionId: SessionId): Boolean = sealingStore.isPasswordSealed(sessionId)

    /**
     * Atomically enables AES-256-GCM password sealing for [session] and saves to origin.
     * Pre-validates that the working copy uses an OpenDocument container and restores the prior
     * sealing state on any failure so non-ODF documents never get stuck failing subsequent saves.
     */
    suspend fun applyPasswordProtectionAndSave(
        session: DocumentSession,
        password: String,
        baselineOriginModifiedMillis: Long,
    ): Result<SaveOriginOutcome> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            require(password.isNotEmpty()) { "Encryption password must not be empty" }
            val workingExt = File(session.workingFilePath).extension.lowercase()
            require(workingExt in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) {
                "Password protection requires an OpenDocument format (.$workingExt is not supported)"
            }
            withSessionLock(session.sessionId) {
                sealingStore.withAppliedPassword(session, password) {
                    sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                    markUnflushedBeforeOriginWrite(session)
                    originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
                }.also { outcome ->
                    if (outcome is SaveOriginOutcome.Saved) {
                        originSync.forgetVersions(session)
                        webDavSaveNotifier.onOriginSaved(session.originUri)
                    }
                }
            }
        }
    }

    /**
     * Atomically removes password protection from [session], saves the plaintext ODF to disk, and
     * writes it back to the origin (G16). Restores prior encryption on any failure.
     */
    suspend fun removePasswordProtectionAndSave(
        session: DocumentSession,
        baselineOriginModifiedMillis: Long,
    ): Result<SaveOriginOutcome> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            withSessionLock(session.sessionId) {
                sealingStore.withRemovedPassword(session) {
                    sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                    markUnflushedBeforeOriginWrite(session)
                    originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
                }.also { outcome ->
                    if (outcome is SaveOriginOutcome.Saved) {
                        webDavSaveNotifier.onOriginSaved(session.originUri)
                    }
                }
            }
        }
    }

    /**
     * Signs [session]'s working copy over plaintext payload entries (keeping encrypted sessions
     * sealed on disk so signatures verify cleanly on reopen, #22) and marks the journal unflushed.
     */
    suspend fun signWorkingCopy(
        session: DocumentSession,
        signPlainFile: suspend (plainFile: File, includeManifest: Boolean) -> DocumentSecurityState,
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be signed" }
            withSessionLock(session.sessionId) {
                val updated = sealingStore.signWorkingCopy(session, signPlainFile)
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = true,
                )
                updated
            }
        }
    }

    /** Inspects signatures of [session] against plaintext payload entries even when sealed (#22). */
    suspend fun inspectSessionSecurity(session: DocumentSession): DocumentSecurityState = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) {
            sealingStore.inspectSessionSecurity(session)
        }
    }

    /** Reads actual Draw layers (name, order, visibility, lock) from an `.odg` working copy (#34). */
    suspend fun readDrawLayers(session: DocumentSession): List<com.libreproject.core.model.DrawLayer>? =
        withContext(ioDispatcher) {
            withSessionLock(session.sessionId) {
                val workingFile = File(session.workingFilePath)
                if (sealingStore.isPasswordSealed(session.sessionId)) null else DrawLayerReader.read(workingFile)
            }
        }

    /** Audits referenced desktop fonts against locally available + custom vault fonts (G15). */
    suspend fun findMissingDocumentFonts(
        session: DocumentSession,
        customFontFamilies: Collection<String>,
    ): List<String> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) {
            val workingFile = File(session.workingFilePath)
            if (sealingStore.isPasswordSealed(session.sessionId)) {
                emptyList()
            } else {
                DocumentFontAuditor.findMissingFonts(workingFile, customFontFamilies)
            }
        }
    }

    /** Whether unencrypted conflict/backup/recovery kept copies exist for a document named [displayName] (#45). */
    suspend fun hasExistingKeptCopies(displayName: String): Boolean = withContext(ioDispatcher) {
        KeptCopyFiles.directory(originConnector)
            .listFiles()
            .orEmpty()
            .mapNotNull(KeptCopyFiles::describe)
            .any { copy -> copy.originalName.equals(displayName, ignoreCase = true) }
    }

    /** Reads small auxiliary bytes (e.g. a `.p12`/`.pfx` certificate file) via [originConnector] (G24). */
    suspend fun readAuxiliaryBytes(uri: DocumentUri, maxBytes: Long = 4L * 1024L * 1024L): Result<ByteArray> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val stagingDir = File(originConnector.workingSessionsRootDir(), NEW_DOC_STAGING_DIR).apply { mkdirs() }
                val temp = File(stagingDir, "aux_${System.nanoTime()}.bin")
                try {
                    val size = originConnector.copyToWorkingFile(uri, temp).getOrThrow()
                    require(size in 1L..maxBytes) { "Certificate file size ($size) exceeds limit" }
                    temp.readBytes()
                } finally {
                    temp.delete()
                }
            }
        }

    /** Reads a dropped text file off the main thread capped at [maxBytes] (256 KiB default, #26). */
    suspend fun readDroppedTextSnippet(uri: DocumentUri, maxBytes: Int = 256 * 1024): Result<String> =
        withContext(ioDispatcher) {
            originConnector.readBoundedUtf8Text(uri, maxBytes)
        }

    suspend fun acquireAndOpenSession(
        originUri: DocumentUri,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<AcquiredDocumentSession> = withContext(ioDispatcher) {
        suspendRunCatching {
            // A previous window may still be checkpointing/closing this document in the background.
            pendingReleases.awaitIdle(originUri)
            // Claimed before it is read, so that no background write starts on it from here on.
            val claimedId = sessionJournalDao.findRecoverableByOrigin(originUri.raw)?.sessionId
                ?.takeIf { liveSessionIds.add(it) }
            if (claimedId != null) pendingReleases.awaitIdle(originUri)
            var keepsClaim = false
            try {
                // Check crash-recovery journals before resolving the origin: an external URI whose temporary
                // grant expired after the window closed can still reopen its unsaved working copy read-only.
                var recoverable = sessionJournalDao.findRecoverableByOrigin(originUri.raw)
                var quarantinedCopy: DocumentUri? = null
                var quarantineFailed = false
                // If the previous attempt crashed while still in STATE_OPENING (before reaching STATE_ACTIVE),
                // quarantine that poisoned working copy so the user is never trapped in an infinite crash loop.
                if (recoverable != null && recoverable.state == STATE_OPENING) {
                    val quarantine = quarantineBrokenRecovery(recoverable)
                    quarantinedCopy = quarantine.preservedCopy
                    quarantineFailed = quarantine.failedToMove
                    recoverable = null
                }
                val recoverableFile = recoverable?.workingFilePath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }
                val originMetaResult = originConnector.resolveMetadata(originUri)
                val originMetadata = originMetaResult.getOrNull()

                if (recoverable != null && recoverableFile != null && recoverable.hasUnflushedChanges) {
                    val effectiveMetadata = originMetadata ?: OriginFileMetadata(
                        displayName = recoverable.displayName,
                        mimeType = recoverable.mimeType,
                        sizeBytes = recoverableFile.length(),
                        lastModifiedMillis = recoverable.originLastModifiedMillis,
                        isWritable = false,
                        isRenameable = false,
                    )
                    val recoveredResult = suspendRunCatching {
                        openPreparedSession(
                            originUri = originUri,
                            metadata = effectiveMetadata,
                            sessionId = SessionId(recoverable.sessionId),
                            workingFile = recoverableFile,
                            recovered = true,
                            originBaseline = recoverable.originLastModifiedMillis,
                            password = password,
                            readOnly = readOnly,
                        )
                    }
                    val failure = recoveredResult.exceptionOrNull()
                    if (failure == null) {
                        keepsClaim = true
                        return@suspendRunCatching recoveredResult.getOrThrow()
                    }
                    // Password prompts must preserve the recovered copy so the user can enter their password.
                    if (failure is DocumentPasswordRequiredException) {
                        throw failure
                    }
                    // Any non-password failure on a recovered copy falls back cleanly to a fresh copy from origin.
                    val quarantine = quarantineBrokenRecovery(recoverable)
                    quarantinedCopy = quarantine.preservedCopy
                    quarantineFailed = quarantine.failedToMove
                } else if (recoverable != null && (recoverable.sessionId == claimedId || recoverable.sessionId !in liveSessionIds)) {
                    // Left by a killed process without unsaved edits (or without the file that held them).
                    suspendRunCatching { sandboxCleaner.forgetSession(recoverable.sessionId, recoverable.workingFilePath) }
                }

                val metadata = originMetaResult.getOrThrow()
                val freshSessionId = SessionId(UUID.randomUUID().toString())
                val safeExt = OfficeFormats.resolveExtension(metadata.displayName, metadata.mimeType)
                // Registered before its directory exists, so a concurrent startup cleanup never deletes it.
                liveSessionIds.add(freshSessionId.value)
                val sessionDir = File(originConnector.workingSessionsRootDir(), freshSessionId.value)
                // Unique per session: Calc finds the target of a sheet move by document title (the file
                // name), so two open spreadsheets must never share one.
                val freshWorkingFile = File(sessionDir, "document-${freshSessionId.value.take(8)}.$safeExt")
                try {
                    sessionDir.mkdirs()
                    originConnector.copyToWorkingFile(originUri, freshWorkingFile).getOrThrow()
                } catch (failure: Throwable) {
                    AppDiagnosticsLog.recordFailure("SESSION", "copyToWorkingFile", failure)
                    liveSessionIds.remove(freshSessionId.value)
                    sandboxCleaner.deleteSessionDirectoryIfOwned(freshSessionId.value, freshWorkingFile.absolutePath)
                    throw failure
                }
                openPreparedSession(
                    originUri = originUri,
                    metadata = metadata,
                    sessionId = freshSessionId,
                    workingFile = freshWorkingFile,
                    recovered = false,
                    originBaseline = metadata.lastModifiedMillis,
                    password = password,
                    readOnly = readOnly,
                ).copy(
                    quarantinedRecoveryCopy = quarantinedCopy,
                    recoveryQuarantineFailed = quarantineFailed,
                )
            } finally {
                if (claimedId != null && !keepsClaim) liveSessionIds.remove(claimedId)
            }
        }
    }

    private suspend fun openPreparedSession(
        originUri: DocumentUri,
        metadata: OriginFileMetadata,
        sessionId: SessionId,
        workingFile: File,
        recovered: Boolean,
        originBaseline: Long,
        password: String?,
        readOnly: Boolean,
    ): AcquiredDocumentSession {
        liveSessionIds.add(sessionId.value)
        // A package sealed by OdfArchiveSealer: decrypt into a sibling .seal_staging_ temp file so
        // the working copy stays encrypted on disk at all times even if the process dies mid-open (#18).
        val unsealedForOpen = try {
            if (securityInspector.isPasswordSealedArchive(workingFile)) {
                sealingStore.unsealToTempForOpening(workingFile, password, discardOnFailure = !recovered)
            } else {
                null
            }
        } catch (failure: Throwable) {
            liveSessionIds.remove(sessionId.value)
            throw failure
        }
        val decryptedStaging = unsealedForOpen?.first
        val sealingMaterial = unsealedForOpen?.second

        val now = System.currentTimeMillis()
        var openedSession: DocumentSession? = null
        try {
            // Write OPENING_IN_PROGRESS before entering native C++ parser to isolate SIGSEGV crashes.
            sessionJournalDao.upsert(
                SessionJournalEntity(
                    sessionId = sessionId.value,
                    originUriRaw = originUri.raw,
                    workingFilePath = workingFile.absolutePath,
                    displayName = metadata.displayName,
                    mimeType = metadata.mimeType,
                    state = STATE_OPENING,
                    originLastModifiedMillis = originBaseline,
                    lastCheckpointMillis = now,
                    hasUnflushedChanges = recovered,
                ),
            )

            val effectiveReadOnly = readOnly || !metadata.isWritable
            val opened = if (decryptedStaging != null) {
                lokEngineGateway.openSessionFromSource(
                    sessionId = sessionId,
                    workingFilePath = workingFile.absolutePath,
                    loadFilePath = decryptedStaging.absolutePath,
                    displayName = metadata.displayName,
                    mimeType = metadata.mimeType,
                    originUriRaw = originUri.raw,
                    password = null,
                    readOnly = effectiveReadOnly,
                )
            } else {
                lokEngineGateway.openSession(
                    sessionId = sessionId,
                    workingFilePath = workingFile.absolutePath,
                    displayName = metadata.displayName,
                    mimeType = metadata.mimeType,
                    originUriRaw = originUri.raw,
                    password = password,
                    readOnly = effectiveReadOnly,
                )
            }
            openedSession = opened.getOrNull()
            var tabColors: Map<String, String>? = null
            var initialSecurity: DocumentSecurityState? = null
            if (sealingMaterial != null && decryptedStaging != null) {
                tabColors = SheetTabColorReader.read(decryptedStaging)
                // Inspect signatures over the decrypted plaintext so signed+encrypted docs verify (#22).
                initialSecurity = securityInspector.inspectSecurity(
                    workingFilePath = decryptedStaging.absolutePath,
                    overrideEncrypted = true,
                    overrideHasUnencryptedEntries = OdfArchiveSealer.hasUnencryptedPayloadEntries(workingFile),
                )
            }
            val session = opened.getOrThrow()
            sealingMaterial?.let { sealingStore.rememberMaterial(sessionId, it, tabColors) }

            sessionJournalDao.updateState(
                sessionId = sessionId.value,
                state = STATE_ACTIVE,
                timestamp = System.currentTimeMillis(),
                unflushed = recovered,
            )

            recentDocuments.recordOpened(
                uri = originUri,
                displayName = metadata.displayName,
                mimeType = metadata.mimeType,
                family = session.family,
                sizeBytes = metadata.sizeBytes.takeIf { it > 0L } ?: workingFile.length(),
            )

            return AcquiredDocumentSession(
                session = session,
                recoveredFromCrash = recovered,
                originBaselineModifiedMillis = originBaseline,
                isOriginWritable = metadata.isWritable,
                isOriginRenameable = metadata.isRenameable,
                initialSecurityState = initialSecurity,
            )
        } catch (failure: Throwable) {
            // Also on cancellation (e.g. back pressed while loading): the engine session and the
            // journal must not stay half-open.
            withContext(NonCancellable) {
                if (openedSession != null) lokEngineGateway.closeSession(sessionId)
                sealingStore.remove(sessionId.value)
                abandonOpening(sessionId, workingFile, recovered)
            }
            throw failure
        } finally {
            decryptedStaging?.delete()
        }
    }

    /**
     * Undoes the [STATE_OPENING] mark of an open that failed without crashing the process so the
     * next open never misidentifies a password prompt or cancelled open as a crash loop.
     */
    private suspend fun abandonOpening(
        sessionId: SessionId,
        workingFile: File,
        recovered: Boolean,
    ) {
        liveSessionIds.remove(sessionId.value)
        if (recovered) {
            sessionJournalDao.updateState(
                sessionId = sessionId.value,
                state = STATE_CLOSED_UNFLUSHED,
                timestamp = System.currentTimeMillis(),
                unflushed = true,
            )
        } else {
            sandboxCleaner.forgetSession(sessionId.value, workingFile.absolutePath)
        }
    }

    private data class QuarantineOutcome(
        val preservedCopy: DocumentUri? = null,
        val failedToMove: Boolean = false,
    )

    /**
     * Retires a recovery copy that crashed or failed while opening, so it is never retried.
     * Moves it into `conflicts/` via same-filesystem rename (requiring zero extra disk space) with
     * an atomic copy fallback. If neither succeeds (e.g. disk full), the recovery file is kept intact
     * instead of deleted and the caller is told so it can warn the user.
     */
    private suspend fun quarantineBrokenRecovery(entry: SessionJournalEntity): QuarantineOutcome {
        val source = File(entry.workingFilePath)
        val hasRecoverableFile = entry.hasUnflushedChanges && source.isFile && source.length() > 0L
        if (!hasRecoverableFile) {
            sealingStore.remove(entry.sessionId)
            sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath)
            return QuarantineOutcome()
        }
        val moved = runCatching {
            val targetDir = KeptCopyFiles.directory(originConnector).apply { mkdirs() }
            val target = File(
                targetDir,
                KeptCopyFiles.nameFor(entry.displayName, KeptCopyKind.RECOVERY, System.currentTimeMillis()),
            )
            // Prefer renameTo on the same filesystem so quarantine still works when storage is full.
            if (!source.renameTo(target)) {
                AtomicFiles.copyFileAtomically(source, target)
            }
            DocumentUri(target.toURI().toString())
        }.getOrNull()
        sealingStore.remove(entry.sessionId)
        if (moved == null) {
            // Preserve the only copy of unsaved edits rather than deleting it on storage failure.
            sessionJournalDao.updateState(
                sessionId = entry.sessionId,
                state = STATE_CLOSED_UNFLUSHED,
                timestamp = System.currentTimeMillis(),
                unflushed = true,
            )
            return QuarantineOutcome(preservedCopy = null, failedToMove = true)
        }
        sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath)
        return QuarantineOutcome(preservedCopy = moved, failedToMove = false)
    }

    /** Marks the working copy recoverable before writing to the origin so a crash mid-write keeps it. */
    private suspend fun markUnflushedBeforeOriginWrite(session: DocumentSession) {
        sessionJournalDao.updateState(
            sessionId = session.sessionId.value,
            state = STATE_ACTIVE,
            timestamp = System.currentTimeMillis(),
            unflushed = true,
        )
    }

    suspend fun checkpointWorkingCopy(session: DocumentSession): Result<Unit> = withContext(ioDispatcher) {
        if (session.isReadOnly) return@withContext Result.success(Unit)
        // Also the journal write: this runs on a timer, where a database error would end the app.
        suspendRunCatching {
            withSessionLock(session.sessionId) {
                val workingFile = File(session.workingFilePath)
                val usable = originConnector.availableStorageBytes()
                val required = workingFile.length() + CHECKPOINT_MIN_HEADROOM_BYTES
                if (usable in 1L until required) {
                    throw InsufficientStorageException(required, usable)
                }
                sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = true,
                )
            }
        }
    }

    /**
     * Persists the active working copy and flushes it back to the original SAF/local URI
     * without closing the active editing session, clearing the pending recovery flag.
     *
     * @return the origin's modification time after the write, to be used as the next conflict baseline.
     */
    suspend fun saveToOrigin(session: DocumentSession): Result<Long> = overwriteOrigin(session, letEngineSave = true)

    /** [saveToOrigin] without letting the engine save first, see [writeWorkingCopyToOrigin]. */
    suspend fun overwriteOriginWithWorkingCopy(session: DocumentSession): Result<Long> =
        overwriteOrigin(session, letEngineSave = false)

    private suspend fun overwriteOrigin(session: DocumentSession, letEngineSave: Boolean): Result<Long> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            withSessionLock(session.sessionId) {
                if (letEngineSave) sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                markUnflushedBeforeOriginWrite(session)
                originSync.writeOrigin(session)
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = false,
                )
                webDavSaveNotifier.onOriginSaved(session.originUri)
                originSync.recordOriginBaseline(session)
            }
        }
    }

    /**
     * Writes the working copy, exactly as it is on disk, to the origin without letting the engine
     * save first. For package-level changes made after the engine's last save (a digital signature).
     */
    suspend fun writeWorkingCopyToOrigin(
        session: DocumentSession,
        baselineOriginModifiedMillis: Long,
    ): Result<SaveOriginOutcome> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            withSessionLock(session.sessionId) {
                markUnflushedBeforeOriginWrite(session)
                originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis).also { outcome ->
                    if (outcome is SaveOriginOutcome.Saved) webDavSaveNotifier.onOriginSaved(session.originUri)
                }
            }
        }
    }

    /**
     * Checks whether the origin file's modification timestamp advanced externally since the
     * session opened. If unchanged, writes directly to origin; if externally modified, preserves
     * local edits in a timestamped Conflict Copy without overwriting the external changes.
     */
    suspend fun saveToOriginWithConflictCheck(
        session: DocumentSession,
        baselineOriginModifiedMillis: Long,
    ): Result<SaveOriginOutcome> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            withSessionLock(session.sessionId) {
                sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                markUnflushedBeforeOriginWrite(session)
                originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis).also { outcome ->
                    if (outcome is SaveOriginOutcome.Saved) webDavSaveNotifier.onOriginSaved(session.originUri)
                }
            }
        }
    }

    /**
     * Renames the origin document of an actively open [session] without closing or restarting the
     * native engine, migrating the active journal row, recent-documents entry (preserving pin),
     * version history, and WebDAV links atomically under the session lock (G10).
     */
    suspend fun renameOpenSessionOrigin(
        session: DocumentSession,
        newBaseName: String,
    ): Result<DocumentSession> = withContext(ioDispatcher) {
        suspendRunCatching {
            withSessionLock(session.sessionId) {
                val currentName = session.displayName
                val ext = currentName.substringAfterLast('.', "").takeIf { '.' in currentName }.orEmpty()
                val currentBase = OfficeFormats.stripKnownOfficeExtension(currentName)
                    .ifBlank { currentName.substringBeforeLast('.', currentName) }
                    .ifBlank { "document" }
                val safeBase = OfficeFormats.sanitizeDocumentBaseName(newBaseName, fallback = currentBase)
                val newFileName = if (ext.isNotEmpty()) "$safeBase.$ext" else safeBase
                if (newFileName == currentName) return@withSessionLock session

                val newUri = originConnector.renameOrigin(session.originUri, newFileName).getOrThrow()
                val updatedMeta = originConnector.resolveMetadata(newUri).getOrNull()
                val finalName = updatedMeta?.displayName ?: newFileName

                if (newUri != session.originUri) {
                    DocumentVersionFiles(originConnector).move(from = session.originUri, to = newUri)
                    if (session.originUri.raw.startsWith("file:") && newUri.raw.startsWith("file:")) {
                        runCatching {
                            val oldFile = File(java.net.URI(session.originUri.raw))
                            val newFile = File(java.net.URI(newUri.raw))
                            val links = WebDavLinkFiles(originConnector)
                            links.linksForDocument(oldFile)
                                .forEach { link -> webDavUploadQueue.cancel(link.accountId, link.remoteUrl) }
                            links.updateLocalPath(oldFile, newFile)
                        }
                    }
                }

                sessionJournalDao.updateOrigin(session.sessionId.value, newUri.raw, finalName)
                val listed = recentDocumentDao.observeAll().first().firstOrNull { it.uriRaw == session.originUri.raw }
                val pinned = listed?.isPinned ?: false
                if (newUri != session.originUri) {
                    recentDocumentDao.deleteByUri(session.originUri.raw)
                }
                val sizeBytes = updatedMeta?.sizeBytes?.takeIf { it > 0L }
                    ?: listed?.fileSizeBytes
                    ?: File(session.workingFilePath).length()
                recentDocumentDao.upsert(
                    com.libreproject.core.data.db.RecentDocumentEntity(
                        uriRaw = newUri.raw,
                        displayName = finalName,
                        mimeType = updatedMeta?.mimeType ?: session.mimeType,
                        familyName = session.family.name,
                        lastOpenedEpochMillis = listed?.lastOpenedEpochMillis ?: System.currentTimeMillis(),
                        fileSizeBytes = sizeBytes,
                        isPinned = pinned,
                    ),
                )
                session.copy(originUri = newUri, displayName = finalName)
            }
        }
    }

    /** Preserves edits made after a save conflict before reloading the origin cleanly. */
    suspend fun preserveAdditionalConflictEdits(session: DocumentSession): Result<DocumentUri> = withContext(ioDispatcher) {
        suspendRunCatching {
            withSessionLock(session.sessionId) {
                sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                val copy = File(
                    KeptCopyFiles.directory(originConnector).apply { mkdirs() },
                    KeptCopyFiles.nameFor(session.displayName, KeptCopyKind.CONFLICT, System.currentTimeMillis()),
                )
                AtomicFiles.copyFileAtomically(File(session.workingFilePath), copy)
                DocumentUri(copy.toURI().toString())
            }
        }
    }

    /** The origin's current modification time; `0L` when the provider reports none. */
    suspend fun originModifiedMillis(uri: DocumentUri): Long = withContext(ioDispatcher) {
        originSync.currentOriginModifiedMillis(uri)
    }

    /**
     * The user took the origin version of [originModifiedMillis] into the working copy:
     * later saves check for external edits made after that version.
     */
    suspend fun acceptOriginBaseline(session: DocumentSession, originModifiedMillis: Long) =
        withContext(ioDispatcher) {
            originSync.acceptOriginBaseline(session, originModifiedMillis)
        }

    /** Renders/exports a printable PDF into the app's print cache for Android `PrintManager`. */
    suspend fun preparePrintablePdf(session: DocumentSession): Result<File> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) {
            auxiliaryExporter.preparePrintablePdf(session)
        }
    }

    /**
     * Closes the native session. With [flushToOrigin] the working copy is first written back to the
     * origin; if that fails the session stays open and the failure is returned. With a
     * [baselineOriginModifiedMillis] (> 0) an origin changed since then is not overwritten: the
     * failure is an [OriginChangedExternallyException] carrying the preserved conflict copy. Without
     * [letEngineSave] the working copy goes there as it is, see [writeWorkingCopyToOrigin].
     *
     * With [mayWriteLater] the session closes once the working copy is safe on this device, and the
     * origin is written after that (G22), if it is one this app can still write to by then.
     */
    suspend fun flushAndCloseSession(
        session: DocumentSession,
        flushToOrigin: Boolean,
        hasUnsavedChanges: Boolean = false,
        baselineOriginModifiedMillis: Long = 0L,
        letEngineSave: Boolean = true,
        mayWriteLater: Boolean = false,
    ): Result<Unit> = withContext(ioDispatcher) {
        val mutex = sessionMutexes.computeIfAbsent(session.sessionId.value) { Mutex() }
        var closed = false
        try {
            mutex.withLock {
                suspendRunCatching {
                    val flushed = flushToOrigin && !session.isReadOnly
                    // An origin that changed meanwhile is written now: the user has to be asked.
                    val writesLater = flushed && mayWriteLater && baselineOriginModifiedMillis > 0L &&
                        originConnector.keepsWriteAccess(session.originUri) &&
                        originSync.looksUnchanged(session, baselineOriginModifiedMillis)
                    if (flushed && letEngineSave) sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                    if (writesLater) {
                        markUnflushedBeforeOriginWrite(session)
                        sessionJournalDao.updateOriginBaseline(session.sessionId.value, baselineOriginModifiedMillis)
                    } else if (flushed) {
                        markUnflushedBeforeOriginWrite(session)
                        if (baselineOriginModifiedMillis > 0L) {
                            val outcome = originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
                            if (outcome is SaveOriginOutcome.ConflictPreserved) throw OriginChangedExternallyException(outcome)
                        } else {
                            originSync.writeOrigin(session)
                        }
                        originSync.refreshRecentFileSize(session)
                        webDavSaveNotifier.onOriginSaved(session.originUri)
                    }
                    lokEngineGateway.closeSession(session.sessionId)
                    sealingStore.remove(session.sessionId.value)
                    if (!writesLater) originSync.forgetSession(session)
                    auxiliaryExporter.cleanupSessionAuxiliaryFiles(session.sessionId)
                    liveSessionIds.remove(session.sessionId.value)
                    // Also for read-only sessions: a crash-recovered copy of a now read-only origin must survive.
                    val keepRecoverable = !flushed && hasUnsavedChanges
                    if (writesLater) {
                        sessionJournalDao.updateState(
                            sessionId = session.sessionId.value,
                            state = STATE_CLOSED_WRITING,
                            timestamp = System.currentTimeMillis(),
                            unflushed = true,
                        )
                        originWriteQueue.enqueue(session.sessionId.value)
                        pendingReleases.enqueue(session.originUri) { writeClosedSession(session.sessionId.value) }
                    } else if (keepRecoverable) {
                        sessionJournalDao.updateState(
                            sessionId = session.sessionId.value,
                            state = STATE_CLOSED_UNFLUSHED,
                            timestamp = System.currentTimeMillis(),
                            unflushed = true,
                        )
                    } else {
                        sandboxCleaner.forgetSession(session.sessionId.value, session.workingFilePath)
                        recentDocuments.releasePermissionIfUnlisted(session.originUri)
                    }
                    closed = true
                }
            }
        } finally {
            if (closed) {
                sessionMutexes.remove(session.sessionId.value, mutex)
            }
        }
    }

    /**
     * Writes the working copy of a session that [flushAndCloseSession] closed to its origin, unless that
     * is done already or the document was opened again: then its window saves the edits.
     */
    suspend fun finishOriginWrite(sessionId: String): OriginWriteResult = withContext(ioDispatcher) {
        val entry = sessionJournalDao.findBySessionId(sessionId) ?: return@withContext OriginWriteResult.Done
        var result: OriginWriteResult = OriginWriteResult.Done
        pendingReleases.enqueue(DocumentUri(entry.originUriRaw)) { result = writeClosedSession(sessionId) }.join()
        result
    }

    /** The write failed for good: from now on its edits count as unsaved ones to recover. */
    suspend fun giveUpOriginWrite(sessionId: String) = withContext(ioDispatcher) {
        val entry = sessionJournalDao.findBySessionId(sessionId)
        if (entry?.state == STATE_CLOSED_WRITING && sessionId !in liveSessionIds) {
            sessionJournalDao.updateState(sessionId, STATE_CLOSED_UNFLUSHED, System.currentTimeMillis(), unflushed = true)
        }
    }

    /** Only ever called on [pendingReleases], one at a time per origin. */
    private suspend fun writeClosedSession(sessionId: String): OriginWriteResult {
        val entry = sessionJournalDao.findBySessionId(sessionId) ?: return OriginWriteResult.Done
        if (entry.state != STATE_CLOSED_WRITING || sessionId in liveSessionIds) return OriginWriteResult.Done
        val session = entry.asClosedSession()
        return suspendRunCatching<OriginWriteResult> {
            val outcome = originSync.writeOriginUnlessChangedExternally(session, entry.originLastModifiedMillis)
            originSync.forgetSession(session)
            sandboxCleaner.forgetSession(sessionId, entry.workingFilePath)
            recentDocuments.releasePermissionIfUnlisted(session.originUri)
            if (outcome is SaveOriginOutcome.Saved) {
                webDavSaveNotifier.onOriginSaved(session.originUri)
                OriginWriteResult.Done
            } else {
                OriginWriteResult.ConflictKept(entry.displayName)
            }
        }.getOrElse { failure ->
            AppDiagnosticsLog.recordFailure("ORIGIN_WRITE", "afterClose", failure)
            OriginWriteResult.Failed(entry.displayName, failure)
        }
    }

    /** What the origin write needs to know of a session the engine has closed. */
    private fun SessionJournalEntity.asClosedSession() = DocumentSession(
        sessionId = SessionId(sessionId),
        primaryViewId = ViewId(0),
        originUri = DocumentUri(originUriRaw),
        workingFilePath = workingFilePath,
        displayName = displayName,
        mimeType = mimeType,
        family = DocumentFamily.WRITER,
        pageOrPartCount = 0,
        currentPartIndex = 0,
        parts = emptyList(),
        documentSizeTwips = TwipRect.EMPTY,
        isReadOnly = false,
        isModified = false,
        signatureState = SignatureState.NONE,
    )

    /**
     * Non-blocking teardown for a session whose owner is going away without saving to the origin
     * (e.g. the task was swiped away from Recents).
     */
    fun releaseSessionInBackground(
        session: DocumentSession,
        checkpointPendingEdits: Boolean,
        hasUnsavedChanges: Boolean,
    ): Job =
        pendingReleases.enqueue(session.originUri) {
            var unsaved = hasUnsavedChanges
            if (checkpointPendingEdits && !session.isReadOnly) {
                // Even if the checkpoint fails, the journal must not be marked clean.
                checkpointWorkingCopy(session)
                unsaved = true
            }
            flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = unsaved)
        }

    suspend fun exportWorkingCopy(
        session: DocumentSession,
        targetUri: DocumentUri,
        formatFilter: String?,
        pdfOptions: PdfExportOptions = PdfExportOptions(),
        csvOptions: CsvExportOptions? = null,
    ): Result<Unit> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) {
            auxiliaryExporter.exportWorkingCopy(session, targetUri, formatFilter, pdfOptions, csvOptions)
        }
    }

    /**
     * Writes the open document to [target] as a template. Fails for a document with a password: the
     * template, and every document made from it, would hold its content without one.
     */
    suspend fun writeTemplate(session: DocumentSession, target: File): Result<Unit> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) { auxiliaryExporter.writeTemplate(session, target) }
    }

    /** The open document as a PDF for another app. */
    suspend fun prepareSharedPdf(session: DocumentSession, options: PdfExportOptions): Result<SharedFile> =
        withContext(ioDispatcher) {
            withSessionLock(session.sessionId) { auxiliaryExporter.prepareSharedPdf(session, options) }
        }

    /** The working copy in its own format for another app; edits have to be checkpointed before. */
    suspend fun prepareSharedDocument(session: DocumentSession): Result<SharedFile> = withContext(ioDispatcher) {
        suspendRunCatching {
            withSessionLock(session.sessionId) { auxiliaryExporter.prepareSharedDocument(session) }
        }
    }

    /**
     * Copies a secondary SAF/local document (e.g., for `.uno:CompareDocuments`) into the
     * app's local sandbox so native LibreOfficeKit receives a standard POSIX file path.
     */
    suspend fun stageComparisonFile(
        originUri: DocumentUri,
        sessionId: SessionId? = null,
    ): Result<StagedAuxiliaryFile> = withContext(ioDispatcher) {
        auxiliaryExporter.stageComparisonFile(originUri, sessionId)
    }

    /**
     * Purges leftover plaintext temporary artifacts (`print_spool/`, `compare_cache/`) and any
     * clean/orphaned session sandbox directories not referenced by a crash-recoverable journal entry.
     */
    suspend fun cleanupStaleTempArtifacts(): Int = withContext(ioDispatcher) {
        suspendRunCatching { recentDocuments.forgetUnlistedVersions() }
        sandboxCleaner.cleanupStaleTempArtifacts(
            liveSessionIds = liveSessionIds,
            sealedSessionIds = sealingStore.sealedSessionIds(),
            startedBefore = startedAtMillis,
        )
    }

    /** Reads authentic slide speaker notes stored inside an `.odp`/`.pptx` working copy off the main thread. */
    suspend fun readPresentationSpeakerNotes(workingFilePath: String): Map<Int, String> =
        withContext(ioDispatcher) {
            PresentationNotesParser.read(File(workingFilePath))
        }

    /** The headings of the open Writer document as it is now, unsaved edits included. */
    suspend fun readHeadings(session: DocumentSession): Result<List<DocumentHeading>> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) { auxiliaryExporter.readHeadings(session) }
    }

    /** The text of the open Writer document as it is now, unsaved edits included. */
    suspend fun readText(session: DocumentSession): Result<ReadingText> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) { auxiliaryExporter.readText(session) }
    }

    /** Each sheet of the working copy and whether it is protected with a password; `null` when unknown. */
    suspend fun readSheetPasswords(workingFilePath: String): Map<String, Boolean>? =
        withContext(ioDispatcher) {
            SheetPasswordReader.read(File(workingFilePath))
        }

    /** The tab color (`#RRGGBB`) of each sheet of the working copy that has one; `null` when unknown. */
    suspend fun readSheetTabColors(session: DocumentSession): Map<String, String>? =
        withContext(ioDispatcher) {
            if (sealingStore.isPasswordSealed(session.sessionId)) {
                sealingStore.sheetTabColors(session.sessionId)
            } else {
                SheetTabColorReader.read(File(session.workingFilePath))
            }
        }

    companion object {
        const val STATE_OPENING = "OPENING_IN_PROGRESS"
        const val STATE_ACTIVE = "ACTIVE"
        const val STATE_CLOSED_CLEAN = "CLOSED_CLEAN"

        /** Closed while the working copy still had edits missing from the origin: recoverable. */
        const val STATE_CLOSED_UNFLUSHED = "CLOSED_UNFLUSHED"

        /** Closed while its edits are being written to the origin, see [finishOriginWrite]. */
        const val STATE_CLOSED_WRITING = "CLOSED_WRITING"

        internal const val PRINT_SPOOL_DIR = "print_spool"
        internal const val COMPARE_CACHE_DIR = "compare_cache"
        internal const val NEW_DOC_STAGING_DIR = ".new_doc_staging"
        internal const val ORIGIN_BACKUP_DIR = ".origin_write_backups"

        /** Where earlier versions of the app kept origin backups; they are moved to [CONFLICTS_DIR]. */
        internal const val PRESERVED_BACKUP_DIR = "preserved_origin_backups"

        /** Every copy put aside for the user, see [KeptCopyFiles]. */
        internal const val CONFLICTS_DIR = "conflicts"

        /** Plaintext engine output being sealed into a password-protected working copy. */
        internal const val SEAL_STAGING_PREFIX = ".seal_staging_"

        /** Plaintext copy the headings are read from. */
        internal const val OUTLINE_PREFIX = ".outline_"

        private const val CHECKPOINT_MIN_HEADROOM_BYTES = 1L * 1024L * 1024L
    }
}
