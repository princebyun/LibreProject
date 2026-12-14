package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.data.db.SessionJournalEntity
import com.libreproject.core.lok.DocumentPasswordRequiredException
import com.libreproject.core.lok.LokEngineGateway
import com.libreproject.core.model.CloudSyncConflict
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentSession
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.EngineRuntimeMode
import com.libreproject.core.model.RecentDocument
import com.libreproject.core.model.SessionId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class AcquiredDocumentSession(
    val session: DocumentSession,
    val recoveredFromCrash: Boolean,
    val originBaselineModifiedMillis: Long = 0L,
)

sealed interface SaveOriginOutcome {
    /**
     * @param originModifiedMillis the origin's modification time read back right after the write;
     * the next conflict check must use it as its baseline (`0L` = provider reports no timestamp).
     */
    data class Saved(val originModifiedMillis: Long) : SaveOriginOutcome
    data class ConflictPreserved(val conflict: CloudSyncConflict) : SaveOriginOutcome
}

data class StagedAuxiliaryFile(
    val displayName: String,
    val localFilePath: String,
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
    private val securityInspector: DocumentSecurityInspector = DocumentSecurityInspector(ioDispatcher),
) {
    /**
     * Process-lifetime scope (this class is a @Singleton) for teardown work that must outlive a
     * ViewModel, so `onCleared()` never blocks the main thread on native/Room I/O.
     */
    private val releaseScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    /** Background releases per origin URI; reopening the same document waits for them to finish. */
    private val pendingReleases = ConcurrentHashMap<String, Job>()

    /**
     * Passwords of password-protected sessions, by session id. The engine always saves plain ODF,
     * so every engine save of such a session is sealed again right away ([saveEngineCopyAndSeal]):
     * neither the working copy nor the origin ever keeps the plain document.
     */
    private val sealingPasswords = ConcurrentHashMap<String, String>()

    /**
     * Sessions opening or open in this process. Their directories may not be in the journal as
     * recoverable yet (a fresh copy is not), so the startup cleanup must skip them explicitly.
     */
    private val liveSessionIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Auxiliary staged files (compare docs, dropped images) per session, deleted when the session closes. */
    private val stagedCompareFiles = ConcurrentHashMap<String, MutableSet<File>>()

    /** From now on, every save of [sessionId] is encrypted with [password] (AES-256-GCM package). */
    fun enablePasswordSealing(sessionId: SessionId, password: String) {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        sealingPasswords[sessionId.value] = password
    }

    fun isPasswordSealed(sessionId: SessionId): Boolean = sealingPasswords.containsKey(sessionId.value)

    /**
     * Atomically enables AES-256-GCM password sealing for [session] and saves to origin.
     * Pre-validates that the working copy uses an OpenDocument container and restores the prior
     * sealing state on any failure so non-ODF documents never get stuck failing subsequent saves.
     *
     * Like [saveToOriginWithConflictCheck], an origin changed externally since
     * [baselineOriginModifiedMillis] is not overwritten: the sealed copy is kept as a conflict copy.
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
            require(workingExt in OPEN_DOCUMENT_EXTENSIONS) {
                "Password protection requires an OpenDocument format (.$workingExt is not supported)"
            }
            val previousPassword = sealingPasswords[session.sessionId.value]
            sealingPasswords[session.sessionId.value] = password
            try {
                saveEngineCopyAndSeal(session).getOrThrow()
                writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
            } catch (t: Throwable) {
                if (previousPassword != null) {
                    sealingPasswords[session.sessionId.value] = previousPassword
                } else {
                    sealingPasswords.remove(session.sessionId.value)
                }
                throw t
            }
        }
    }

    /** Lets the engine write the working copy, then re-encrypts it if the session is password-protected. */
    private suspend fun saveEngineCopyAndSeal(session: DocumentSession): Result<Unit> = suspendRunCatching {
        lokEngineGateway.saveWorkingCopy(session.sessionId).getOrThrow()
        sealingPasswords[session.sessionId.value]?.let { password ->
            val workingFile = File(session.workingFilePath)
            securityInspector.savePasswordProtectedArchive(workingFile, workingFile, password).getOrThrow()
        }
    }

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
        originConnector.releasePersistableUriPermission(uri)
    }

    suspend fun acquireAndOpenSession(
        originUri: DocumentUri,
        password: String? = null,
        readOnly: Boolean = false,
    ): Result<AcquiredDocumentSession> = withContext(ioDispatcher) {
        suspendRunCatching {
            // A previous window may still be checkpointing/closing this document in the background.
            pendingReleases[originUri.raw]?.join()
            val metadata = originConnector.resolveMetadata(originUri).getOrThrow()
            var recoverable = sessionJournalDao.findRecoverableByOrigin(originUri.raw)
            // If the previous attempt crashed while still in STATE_OPENING (before reaching STATE_ACTIVE),
            // quarantine that poisoned working copy so the user is never trapped in an infinite crash loop.
            if (recoverable != null && recoverable.state == STATE_OPENING) {
                quarantineBrokenRecovery(recoverable)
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
                quarantineBrokenRecovery(recoverable)
            }

            val freshSessionId = SessionId(UUID.randomUUID().toString())
            val safeExt = metadata.displayName.substringAfterLast('.', "odt").lowercase()
            // Registered before its directory exists, so a concurrent startup cleanup never deletes it.
            liveSessionIds.add(freshSessionId.value)
            val sessionDir = File(originConnector.workingSessionsRootDir(), freshSessionId.value)
            val freshWorkingFile = File(sessionDir, "document.$safeExt")
            try {
                sessionDir.mkdirs()
                originConnector.copyToWorkingFile(originUri, freshWorkingFile).getOrThrow()
            } catch (failure: Throwable) {
                liveSessionIds.remove(freshSessionId.value)
                deleteSessionDirectoryIfOwned(freshSessionId.value, freshWorkingFile.absolutePath)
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
            )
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
        // A package this app sealed with a password: the engine cannot read it, so it is
        // decrypted for the engine to load and sealed again as soon as it has been loaded.
        val sealingPassword = try {
            if (securityInspector.isPasswordSealedArchive(workingFile)) {
                unsealForOpening(workingFile, password, discardOnFailure = !recovered)
                password
            } else {
                null
            }
        } catch (failure: Throwable) {
            // Nothing was written to the journal yet: a recovered entry keeps its recoverable state.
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
                password = password.takeIf { sealingPassword == null },
                // An origin that rejects writes (SAF doc without FLAG_SUPPORTS_WRITE) opens read-only
                // instead of letting the user edit and only fail at save time.
                readOnly = readOnly || !metadata.isWritable,
            )
            openedSession = opened.getOrNull()
            if (sealingPassword != null) {
                securityInspector.savePasswordProtectedArchive(workingFile, workingFile, sealingPassword).getOrThrow()
            }
            val session = opened.getOrThrow()
            sealingPassword?.let { sealingPasswords[sessionId.value] = it }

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

            return AcquiredDocumentSession(
                session = session,
                recoveredFromCrash = recovered,
                originBaselineModifiedMillis = originBaseline,
            )
        } catch (failure: Throwable) {
            // Also on cancellation (e.g. back pressed while loading): the engine session and the
            // journal must not stay half-open.
            withContext(NonCancellable) {
                if (openedSession != null) lokEngineGateway.closeSession(sessionId)
                sealingPasswords.remove(sessionId.value)
                abandonOpening(sessionId, workingFile, recovered, sealingPassword)
            }
            throw failure
        }
    }

    /**
     * Undoes the [STATE_OPENING] mark of an open that failed without crashing the process. That mark
     * only exists to catch a native crash during loading: left behind after an ordinary failure (a
     * password prompt, a cancelled open), the next open would take it for a crash and quarantine a
     * recovered copy, deleting edits the origin never received.
     */
    private suspend fun abandonOpening(
        sessionId: SessionId,
        workingFile: File,
        recovered: Boolean,
        sealingPassword: String?,
    ) {
        liveSessionIds.remove(sessionId.value)
        var keepWorkingCopy = recovered
        if (sealingPassword != null && !securityInspector.isPasswordSealedArchive(workingFile)) {
            // Decrypted for the engine but not sealed again: never leave the plain document behind.
            val resealed = securityInspector.savePasswordProtectedArchive(workingFile, workingFile, sealingPassword)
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
            sessionJournalDao.updateState(
                sessionId = sessionId.value,
                state = STATE_CLOSED_CLEAN,
                timestamp = System.currentTimeMillis(),
                unflushed = false,
            )
            deleteSessionDirectoryIfOwned(sessionId.value, workingFile.absolutePath)
        }
    }

    private suspend fun quarantineBrokenRecovery(entry: SessionJournalEntity) {
        sealingPasswords.remove(entry.sessionId)
        sessionJournalDao.updateState(
            sessionId = entry.sessionId,
            state = STATE_CLOSED_CLEAN,
            timestamp = System.currentTimeMillis(),
            unflushed = false,
        )
        deleteSessionDirectoryIfOwned(entry.sessionId, entry.workingFilePath)
    }

    /**
     * Decrypts a sealed working copy in place for the engine to load. A missing or wrong password is
     * reported as [DocumentPasswordRequiredException], like the engine's own password prompts.
     */
    private suspend fun unsealForOpening(workingFile: File, password: String?, discardOnFailure: Boolean) {
        val result = if (password.isNullOrEmpty()) {
            Result.failure(DocumentPasswordRequiredException(isToModify = false, wrongPassword = false))
        } else {
            securityInspector.restorePasswordProtectedArchive(workingFile, password)
        }
        val error = result.exceptionOrNull() ?: return
        // A fresh copy of the origin is useless without its password; a recovered one is kept.
        if (discardOnFailure) workingFile.parentFile?.deleteRecursively()
        throw if (error is IncorrectArchivePasswordException) {
            DocumentPasswordRequiredException(isToModify = false, wrongPassword = true)
        } else {
            error
        }
    }

    suspend fun checkpointWorkingCopy(session: DocumentSession): Result<Unit> = withContext(ioDispatcher) {
        if (session.isReadOnly) return@withContext Result.success(Unit)
        saveEngineCopyAndSeal(session).onSuccess {
            sessionJournalDao.updateState(
                sessionId = session.sessionId.value,
                state = STATE_ACTIVE,
                timestamp = System.currentTimeMillis(),
                unflushed = true,
            )
        }
    }

    /**
     * Persists the active working copy and flushes it back to the original SAF/local URI
     * without closing the active editing session, clearing the pending recovery flag.
     *
     * @return the origin's modification time after the write, to be used as the next conflict baseline.
     */
    suspend fun saveToOrigin(session: DocumentSession): Result<Long> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            saveEngineCopyAndSeal(session).getOrThrow()
            originConnector.writeFromWorkingFile(File(session.workingFilePath), session.originUri).getOrThrow()
            sessionJournalDao.updateState(
                sessionId = session.sessionId.value,
                state = STATE_ACTIVE,
                timestamp = System.currentTimeMillis(),
                unflushed = false,
            )
            recordOriginBaseline(session)
        }
    }

    /**
     * Writes the working copy, exactly as it is on disk, to the origin without letting the engine
     * save first. For package-level changes made after the engine's last save (a digital signature),
     * which an engine save would drop again.
     */
    suspend fun writeWorkingCopyToOrigin(
        session: DocumentSession,
        baselineOriginModifiedMillis: Long,
    ): Result<SaveOriginOutcome> = withContext(ioDispatcher) {
        suspendRunCatching {
            check(!session.isReadOnly) { "Read-only document cannot be saved to origin" }
            writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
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
            saveEngineCopyAndSeal(session).getOrThrow()
            writeOriginUnlessChangedExternally(session, baselineOriginModifiedMillis)
        }
    }

    /**
     * Writes the working copy, as it is on disk, to the origin unless the origin changed after
     * [baselineOriginModifiedMillis]; then the working copy is kept as a conflict copy instead and
     * the external changes stay untouched. Every user-started origin write goes through here.
     */
    private suspend fun writeOriginUnlessChangedExternally(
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
            val conflictDir = File(originConnector.workingSessionsRootDir(), CONFLICTS_DIR).apply { mkdirs() }
            val conflictName = WebDavSyncEngine.buildConflictCopyName(session.displayName, now)
            val conflictFile = File(conflictDir, conflictName)
            File(session.workingFilePath).copyTo(conflictFile, overwrite = true)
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
            state = STATE_ACTIVE,
            timestamp = System.currentTimeMillis(),
            unflushed = false,
        )
        return SaveOriginOutcome.Saved(originModifiedMillis = recordOriginBaseline(session))
    }

    /**
     * After a write to the origin: reads the origin's new modification time and stores it in the
     * journal as the conflict baseline, so a crash-recovered copy keeps checking against it.
     */
    private suspend fun recordOriginBaseline(session: DocumentSession): Long {
        val millis = currentOriginModifiedMillis(session.originUri)
        sessionJournalDao.updateOriginBaseline(session.sessionId.value, millis)
        return millis
    }

    /** The origin's current modification time; `0L` when the provider reports none. */
    suspend fun originModifiedMillis(uri: DocumentUri): Long = withContext(ioDispatcher) {
        currentOriginModifiedMillis(uri)
    }

    /**
     * The user took the origin version of [originModifiedMillis] into the working copy (by comparing
     * against it after a conflict): later saves check for external edits made after that version.
     */
    suspend fun acceptOriginBaseline(session: DocumentSession, originModifiedMillis: Long) =
        withContext(ioDispatcher) {
            sessionJournalDao.updateOriginBaseline(session.sessionId.value, originModifiedMillis)
        }

    /** `0L` when unknown, which disables timestamp conflict detection rather than raising false conflicts. */
    private fun currentOriginModifiedMillis(uri: DocumentUri): Long =
        originConnector.resolveMetadata(uri).getOrNull()?.lastModifiedMillis ?: 0L

    /**
     * Renders/exports a printable PDF into the app's print cache for Android `PrintManager`.
     * Only the Embedded Preview Engine, which cannot export, falls back to a minimal outline PDF;
     * with the full engine a failed export is reported instead of printing a substitute.
     */
    suspend fun preparePrintablePdf(session: DocumentSession): Result<File> = withContext(ioDispatcher) {
        suspendRunCatching {
            val printDir = File(originConnector.workingSessionsRootDir(), "print_spool").apply { mkdirs() }
            val pdfFile = File(printDir, "print_${session.sessionId.value}_${System.nanoTime()}.pdf")
            val exported = lokEngineGateway.saveWorkingCopy(
                sessionId = session.sessionId,
                exportFormatFilter = "pdf",
                targetPath = pdfFile.absolutePath,
            )
            val previewOnly = session.runtimeMode == EngineRuntimeMode.EMBEDDED_PREVIEW_ENGINE
            if (!previewOnly) exported.getOrThrow()
            val hasPdfHeader = pdfFile.exists() && pdfFile.length() >= 5L &&
                pdfFile.inputStream().use { s ->
                    val hdr = ByteArray(5)
                    s.read(hdr) == 5 && String(hdr, Charsets.US_ASCII) == "%PDF-"
                }
            if (!hasPdfHeader) {
                if (!previewOnly) {
                    pdfFile.delete()
                    throw IOException("The engine did not produce a PDF for printing")
                }
                writeMinimalValidPdf(pdfFile, session.displayName, session.parts.map { it.name })
            }
            pdfFile
        }
    }

    private fun writeMinimalValidPdf(target: File, title: String, partNames: List<String>) {
        val safeTitle = title.replace("(", "[").replace(")", "]").replace("\\", "/")
        val bodyLines = buildString {
            append("BT /F1 16 Tf 54 760 Td ($safeTitle) Tj 0 -24 Td /F1 11 Tf ")
            val items = partNames.ifEmpty { listOf("Page 1") }.take(20)
            items.forEachIndexed { idx, name ->
                val clean = name.replace("(", "[").replace(")", "]").replace("\\", "/")
                append("(${idx + 1}. $clean) Tj 0 -16 Td ")
            }
            append("ET")
        }
        val streamBytes = bodyLines.toByteArray(Charsets.US_ASCII)
        val objs = listOf(
            "1 0 obj << /Type /Catalog /Pages 2 0 R >> endobj\n",
            "2 0 obj << /Type /Pages /Kids [3 0 R] /Count 1 >> endobj\n",
            "3 0 obj << /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >> endobj\n",
            "4 0 obj << /Type /Font /Subtype /Type1 /BaseFont /Helvetica >> endobj\n",
            "5 0 obj << /Length ${streamBytes.size} >> stream\n$bodyLines\nendstream endobj\n",
        )
        val sb = StringBuilder("%PDF-1.4\n")
        val offsets = mutableListOf<Int>()
        for (obj in objs) {
            offsets += sb.length
            sb.append(obj)
        }
        val xrefStart = sb.length
        sb.append("xref\n0 ${objs.size + 1}\n0000000000 65535 f \n")
        for (off in offsets) {
            sb.append(String.format("%010d 00000 n \n", off))
        }
        sb.append("trailer << /Size ${objs.size + 1} /Root 1 0 R >>\nstartxref\n$xrefStart\n%%EOF\n")
        target.writeBytes(sb.toString().toByteArray(Charsets.US_ASCII))
    }

    /**
     * Closes the native session. With [flushToOrigin] the working copy is first written back to the
     * origin; if that fails the session stays open and the failure is returned.
     *
     * Without a flush, [hasUnsavedChanges] tells whether the working copy holds edits the origin does
     * not have yet: the journal is then kept recoverable ([STATE_CLOSED_UNFLUSHED]) instead of being
     * marked clean, so the edits can be restored the next time the document is opened.
     */
    suspend fun flushAndCloseSession(
        session: DocumentSession,
        flushToOrigin: Boolean,
        hasUnsavedChanges: Boolean = false,
    ): Result<Unit> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val flushed = flushToOrigin && !session.isReadOnly
                if (flushed) {
                    saveEngineCopyAndSeal(session).getOrThrow()
                    originConnector.writeFromWorkingFile(File(session.workingFilePath), session.originUri).getOrThrow()
                }
                lokEngineGateway.closeSession(session.sessionId)
                sealingPasswords.remove(session.sessionId.value)
                cleanupSessionAuxiliaryFiles(session.sessionId)
                liveSessionIds.remove(session.sessionId.value)
                // Also for read-only sessions: a crash-recovered copy of a now read-only origin must survive.
                val keepRecoverable = !flushed && hasUnsavedChanges
                sessionJournalDao.updateState(
                    sessionId = session.sessionId.value,
                    state = if (keepRecoverable) STATE_CLOSED_UNFLUSHED else STATE_CLOSED_CLEAN,
                    timestamp = System.currentTimeMillis(),
                    unflushed = keepRecoverable,
                )
                if (!keepRecoverable) {
                    deleteCleanSessionDirectory(session)
                }
            }
        }

    /**
     * Non-blocking teardown for a session whose owner is going away without saving to the origin
     * (e.g. the task was swiped away from Recents). Pending in-memory edits are checkpointed into
     * the working copy first, then the session is closed with its recovery journal preserved.
     */
    fun releaseSessionInBackground(
        session: DocumentSession,
        checkpointPendingEdits: Boolean,
        hasUnsavedChanges: Boolean,
    ): Job {
        val originKey = session.originUri.raw
        val previous = pendingReleases[originKey]
        val job = releaseScope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            var unsaved = hasUnsavedChanges
            if (checkpointPendingEdits && !session.isReadOnly) {
                // Even if the checkpoint fails, the journal must not be marked clean.
                checkpointWorkingCopy(session)
                unsaved = true
            }
            flushAndCloseSession(session, flushToOrigin = false, hasUnsavedChanges = unsaved)
        }
        // Registered before starting so a concurrent reopen can never miss the release.
        pendingReleases[originKey] = job
        job.invokeOnCompletion { pendingReleases.remove(originKey, job) }
        job.start()
        return job
    }

    suspend fun exportWorkingCopy(
        session: DocumentSession,
        targetUri: DocumentUri,
        formatFilter: String?,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            val safeExt = formatFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "odt"
            val exportTemp = File(
                File(session.workingFilePath).parentFile,
                "export_${System.nanoTime()}.$safeExt",
            )
            try {
                lokEngineGateway.saveWorkingCopy(
                    sessionId = session.sessionId,
                    exportFormatFilter = formatFilter,
                    targetPath = exportTemp.absolutePath,
                ).getOrThrow()
                // An OpenDocument copy of a password-protected document stays protected.
                val password = sealingPasswords[session.sessionId.value]
                if (password != null && exportTemp.exists() && safeExt in OPEN_DOCUMENT_EXTENSIONS) {
                    securityInspector.savePasswordProtectedArchive(exportTemp, exportTemp, password).getOrThrow()
                }
                // Never substitute the working copy: it has another format and may be sealed.
                if (!exportTemp.isFile || exportTemp.length() == 0L) {
                    throw IOException("The engine did not produce the exported file")
                }
                originConnector.writeFromWorkingFile(exportTemp, targetUri).getOrThrow()
            } finally {
                exportTemp.delete()
            }
            Unit
        }
    }

    /**
     * Copies a secondary SAF/local document (e.g., for `.uno:CompareDocuments`) into the
     * app's local sandbox so native LibreOfficeKit receives a standard POSIX file path.
     * When [sessionId] is supplied, the staged file is automatically deleted when that session closes.
     */
    suspend fun stageComparisonFile(
        originUri: DocumentUri,
        sessionId: SessionId? = null,
    ): Result<StagedAuxiliaryFile> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val metadata = originConnector.resolveMetadata(originUri).getOrThrow()
                val safeExt = metadata.displayName.substringAfterLast('.', "odt").lowercase()
                val compareDir = File(originConnector.workingSessionsRootDir(), COMPARE_CACHE_DIR).apply { mkdirs() }
                val dest = File(compareDir, "compare_${UUID.randomUUID()}.$safeExt")
                originConnector.copyToWorkingFile(originUri, dest).getOrThrow()
                if (sessionId != null) {
                    stagedCompareFiles.computeIfAbsent(sessionId.value) {
                        java.util.Collections.newSetFromMap(ConcurrentHashMap())
                    }.add(dest)
                }
                StagedAuxiliaryFile(
                    displayName = metadata.displayName,
                    localFilePath = dest.absolutePath,
                )
            }
        }

    /**
     * Purges leftover plaintext temporary artifacts (`print_spool/`, `compare_cache/`) and any
     * clean/orphaned session sandbox directories not referenced by a crash-recoverable journal entry.
     * Preserves `conflicts/`, recoverable sessions and sessions open in this process.
     *
     * Origin backups are never deleted here: one left in `.origin_write_backups/` means a write to
     * the origin failed without being undone, or the process died while writing, so it may be the
     * only intact copy of the original document. Leftovers move to `preserved_origin_backups/`.
     *
     * Destructive steps fail closed: if the journal cannot be read, no session directory is touched.
     */
    suspend fun cleanupStaleTempArtifacts(): Int = withContext(ioDispatcher) {
        val rootDir = originConnector.workingSessionsRootDir()
        if (!rootDir.isDirectory) return@withContext 0
        var removed = 0

        for (tempDirName in listOf(PRINT_SPOOL_DIR, COMPARE_CACHE_DIR)) {
            val dir = File(rootDir, tempDirName)
            if (dir.isDirectory) {
                dir.listFiles().orEmpty().forEach { child ->
                    if (child.deleteRecursively()) removed += 1
                }
            }
        }
        preserveLeftoverOriginBackups(rootDir)

        val recoverableIds = try {
            sessionJournalDao.findRecoverableSessionIds().toSet()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Without the journal no directory can be told apart from a recoverable one.
            return@withContext removed
        }
        val reservedDirs = setOf(PRINT_SPOOL_DIR, COMPARE_CACHE_DIR, ORIGIN_BACKUP_DIR, PRESERVED_BACKUP_DIR, CONFLICTS_DIR)
        rootDir.listFiles().orEmpty().forEach { entry ->
            if (!entry.isDirectory) return@forEach
            if (entry.name in reservedDirs) return@forEach
            if (entry.name in recoverableIds || entry.name in liveSessionIds || entry.name in sealingPasswords.keys) {
                return@forEach
            }
            if (entry.deleteRecursively()) removed += 1
        }
        removed
    }

    private fun preserveLeftoverOriginBackups(rootDir: File) {
        val leftovers = File(rootDir, ORIGIN_BACKUP_DIR).listFiles().orEmpty().filter { it.isFile }
        if (leftovers.isEmpty()) return
        val preservedDir = File(rootDir, PRESERVED_BACKUP_DIR).apply { mkdirs() }
        leftovers.forEach { backup ->
            val target = File(preservedDir, "${backup.lastModified()}_${backup.name}")
            if (!backup.renameTo(target)) {
                runCatching { backup.copyTo(target, overwrite = false) }.onSuccess { backup.delete() }
            }
        }
    }

    private fun cleanupSessionAuxiliaryFiles(sessionId: SessionId) {
        stagedCompareFiles.remove(sessionId.value)?.forEach { staged ->
            runCatching { staged.delete() }
        }
        val printDir = File(originConnector.workingSessionsRootDir(), PRINT_SPOOL_DIR)
        if (printDir.isDirectory) {
            val prefix = "print_${sessionId.value}_"
            printDir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith(prefix) }
                .forEach { runCatching { it.delete() } }
        }
    }

    private fun deleteCleanSessionDirectory(session: DocumentSession) {
        deleteSessionDirectoryIfOwned(session.sessionId.value, session.workingFilePath)
    }

    private fun deleteSessionDirectoryIfOwned(sessionId: String, workingFilePath: String) {
        val workingFile = File(workingFilePath)
        val sessionDir = workingFile.parentFile ?: return
        val rootCanonical = runCatching { originConnector.workingSessionsRootDir().canonicalFile }.getOrNull() ?: return
        val dirCanonical = runCatching { sessionDir.canonicalFile }.getOrNull() ?: return
        if (dirCanonical.parentFile == rootCanonical && dirCanonical.name == sessionId) {
            runCatching { dirCanonical.deleteRecursively() }
        }
    }

    companion object {
        const val STATE_OPENING = "OPENING_IN_PROGRESS"
        const val STATE_ACTIVE = "ACTIVE"
        const val STATE_CLOSED_CLEAN = "CLOSED_CLEAN"

        /** Closed while the working copy still had edits missing from the origin: recoverable. */
        const val STATE_CLOSED_UNFLUSHED = "CLOSED_UNFLUSHED"

        private const val PRINT_SPOOL_DIR = "print_spool"
        private const val COMPARE_CACHE_DIR = "compare_cache"
        private const val ORIGIN_BACKUP_DIR = ".origin_write_backups"
        private const val PRESERVED_BACKUP_DIR = "preserved_origin_backups"
        private const val CONFLICTS_DIR = "conflicts"
        private val OPEN_DOCUMENT_EXTENSIONS = setOf("odt", "ods", "odp", "odg", "odf", "odm", "ott", "ots", "otp", "otg")
    }
}
