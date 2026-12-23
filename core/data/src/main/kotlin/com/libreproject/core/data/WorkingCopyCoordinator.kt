package com.libreproject.core.data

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
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.KeptCopyKind
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.ReadingText
import com.libreproject.core.model.SessionId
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
    /** `false` when the origin rejects writes, which is why [session] is read-only then. */
    val isOriginWritable: Boolean = true,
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
    recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    private val lokEngineGateway: LokEngineGateway,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val securityInspector: DocumentSecurityInspector = DocumentSecurityInspector(ioDispatcher),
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

    /** From now on, every save of [sessionId] is encrypted with [password] (AES-256-GCM package). */
    fun enablePasswordSealing(sessionId: SessionId, password: String) {
        sealingStore.enablePasswordSealing(sessionId, password)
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
                    originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
                }.also { outcome ->
                    if (outcome is SaveOriginOutcome.Saved) originSync.forgetVersions(session)
                }
            }
        }
    }

    suspend fun acquireAndOpenSession(
        originUri: DocumentUri,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<AcquiredDocumentSession> = withContext(ioDispatcher) {
        suspendRunCatching {
            // A previous window may still be checkpointing/closing this document in the background.
            pendingReleases.awaitIdle(originUri)
            val metadata = originConnector.resolveMetadata(originUri).getOrThrow()
            var recoverable = sessionJournalDao.findRecoverableByOrigin(originUri.raw)
            var quarantinedCopy: DocumentUri? = null
            // If the previous attempt crashed while still in STATE_OPENING (before reaching STATE_ACTIVE),
            // quarantine that poisoned working copy so the user is never trapped in an infinite crash loop.
            if (recoverable != null && recoverable.state == STATE_OPENING) {
                quarantinedCopy = quarantineBrokenRecovery(recoverable)
                recoverable = null
            }
            val recoverableFile = recoverable?.workingFilePath?.let(::File)?.takeIf { it.exists() && it.length() > 0L }

            if (recoverable != null && recoverableFile != null && recoverable.hasUnflushedChanges) {
                val recoveredResult = suspendRunCatching {
                    openPreparedSession(
                        originUri = originUri,
                        metadata = metadata,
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
                    return@suspendRunCatching recoveredResult.getOrThrow()
                }
                // Password prompts must preserve the recovered copy so the user can enter their password.
                if (failure is DocumentPasswordRequiredException) {
                    throw failure
                }
                // Any non-password failure on a recovered copy falls back cleanly to a fresh copy from origin.
                quarantinedCopy = quarantineBrokenRecovery(recoverable)
            } else if (recoverable != null && recoverable.sessionId !in liveSessionIds) {
                // Left by a killed process without unsaved edits (or without the file that held them).
                suspendRunCatching { sandboxCleaner.forgetSession(recoverable.sessionId, recoverable.workingFilePath) }
            }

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
            ).copy(quarantinedRecoveryCopy = quarantinedCopy)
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
        // A package this app sealed with a password: the engine cannot read it, so it is decrypted
        // for the engine to load and re-sealed with the cached key material right after loading.
        val sealingMaterial = try {
            if (securityInspector.isPasswordSealedArchive(workingFile)) {
                sealingStore.unsealForOpening(workingFile, password, discardOnFailure = !recovered)
            } else {
                null
            }
        } catch (failure: Throwable) {
            liveSessionIds.remove(sessionId.value)
            throw failure
        }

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

            val opened = lokEngineGateway.openSession(
                sessionId = sessionId,
                workingFilePath = workingFile.absolutePath,
                displayName = metadata.displayName,
                mimeType = metadata.mimeType,
                originUriRaw = originUri.raw,
                password = password.takeIf { sealingMaterial == null },
                // An origin that rejects writes (SAF doc without FLAG_SUPPORTS_WRITE) opens read-only
                // instead of letting the user edit and only fail at save time.
                readOnly = readOnly || !metadata.isWritable,
            )
            openedSession = opened.getOrNull()
            var tabColors: Map<String, String>? = null
            if (sealingMaterial != null) {
                tabColors = SheetTabColorReader.read(workingFile)
                sealingStore.resealWithMaterial(workingFile, sealingMaterial).getOrThrow()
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
            )
        } catch (failure: Throwable) {
            // Also on cancellation (e.g. back pressed while loading): the engine session and the
            // journal must not stay half-open.
            withContext(NonCancellable) {
                if (openedSession != null) lokEngineGateway.closeSession(sessionId)
                sealingStore.remove(sessionId.value)
                abandonOpening(sessionId, workingFile, recovered, sealingMaterial)
            }
            throw failure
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
        sealingMaterial: SealingKeyMaterial?,
    ) {
        liveSessionIds.remove(sessionId.value)
        var keepWorkingCopy = recovered
        if (sealingMaterial != null && !securityInspector.isPasswordSealedArchive(workingFile)) {
            val resealed = sealingStore.resealWithMaterial(workingFile, sealingMaterial)
            if (resealed.isFailure) keepWorkingCopy = false
        }
        if (keepWorkingCopy) {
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

    /**
     * Retires a recovery copy that crashed or failed while opening, so it is never retried. One crash
     * is not proof the file is broken (the system may have killed the app), and the copy may hold the
     * only version of unsaved edits: one with such edits is moved next to the conflict copies instead
     * of being deleted. Returns where it went, or null when nothing worth keeping was there.
     */
    private suspend fun quarantineBrokenRecovery(entry: SessionJournalEntity): DocumentUri? {
        val preserved = if (entry.hasUnflushedChanges) {
            val source = File(entry.workingFilePath)
            runCatching {
                if (!source.isFile || source.length() == 0L) return@runCatching null
                val target = File(
                    KeptCopyFiles.directory(originConnector),
                    KeptCopyFiles.nameFor(entry.displayName, KeptCopyKind.RECOVERY, System.currentTimeMillis()),
                )
                AtomicFiles.copyFileAtomically(source, target)
                DocumentUri(target.toURI().toString())
            }.getOrNull()
        } else {
            null
        }
        sealingStore.remove(entry.sessionId)
        sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath)
        return preserved
    }

    suspend fun checkpointWorkingCopy(session: DocumentSession): Result<Unit> = withContext(ioDispatcher) {
        if (session.isReadOnly) return@withContext Result.success(Unit)
        // Also the journal write: this runs on a timer, where a database error would end the app.
        suspendRunCatching {
            withSessionLock(session.sessionId) {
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
                originSync.writeOrigin(session)
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = STATE_ACTIVE,
                    timestamp = System.currentTimeMillis(),
                    unflushed = false,
                )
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
                originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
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
                originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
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
     */
    suspend fun flushAndCloseSession(
        session: DocumentSession,
        flushToOrigin: Boolean,
        hasUnsavedChanges: Boolean = false,
        baselineOriginModifiedMillis: Long = 0L,
        letEngineSave: Boolean = true,
    ): Result<Unit> = withContext(ioDispatcher) {
        val mutex = sessionMutexes.computeIfAbsent(session.sessionId.value) { Mutex() }
        var closed = false
        try {
            mutex.withLock {
                suspendRunCatching {
                    val flushed = flushToOrigin && !session.isReadOnly
                    if (flushed) {
                        if (letEngineSave) sealingStore.saveEngineCopyAndSeal(session).getOrThrow()
                        if (baselineOriginModifiedMillis > 0L) {
                            val outcome = originSync.writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
                            if (outcome is SaveOriginOutcome.ConflictPreserved) throw OriginChangedExternallyException(outcome)
                        } else {
                            originSync.writeOrigin(session)
                        }
                        originSync.refreshRecentFileSize(session)
                    }
                    lokEngineGateway.closeSession(session.sessionId)
                    sealingStore.remove(session.sessionId.value)
                    originSync.forgetSession(session)
                    auxiliaryExporter.cleanupSessionAuxiliaryFiles(session.sessionId)
                    liveSessionIds.remove(session.sessionId.value)
                    // Also for read-only sessions: a crash-recovered copy of a now read-only origin must survive.
                    val keepRecoverable = !flushed && hasUnsavedChanges
                    if (keepRecoverable) {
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
    ): Result<Unit> = withContext(ioDispatcher) {
        withSessionLock(session.sessionId) {
            auxiliaryExporter.exportWorkingCopy(session, targetUri, formatFilter, pdfOptions)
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
    }
}
