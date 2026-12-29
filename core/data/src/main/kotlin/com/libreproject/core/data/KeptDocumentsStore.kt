package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DocumentVersion
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.KeptCopyKind
import com.libreproject.core.model.PendingRecoveryItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the app put aside so nothing is lost: copies kept after a save conflict, a failed recovery or
 * a failed write, pending crash-recovery sessions, and the previous versions of saved documents.
 */
@Singleton
class KeptDocumentsStore @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val securityInspector: DocumentSecurityInspector = DocumentSecurityInspector(ioDispatcher),
) {
    private val versions = DocumentVersionFiles(originConnector)
    private val sandboxCleaner = WorkingSandboxCleaner(originConnector, sessionJournalDao)
    private val recentDocuments = RecentDocumentsStore(recentDocumentDao, sessionJournalDao, originConnector, ioDispatcher)

    /** Newest first. */
    suspend fun listKeptCopies(): List<KeptCopy> = withContext(ioDispatcher) {
        KeptCopyFiles.directory(originConnector).listFiles().orEmpty()
            .mapNotNull(KeptCopyFiles::describe)
            .sortedByDescending { it.savedAtEpochMillis }
    }

    /** Unsaved edits still waiting in crash-recovery journals, newest first. */
    suspend fun listPendingRecoveries(): List<PendingRecoveryItem> = withContext(ioDispatcher) {
        sessionJournalDao.listPendingRecoveries().mapNotNull { entry ->
            val file = File(entry.workingFilePath)
            if (!file.isFile || file.length() <= 0L) return@mapNotNull null
            val isBaseDraft = file.name == OdbWorkingCopyStore.DRAFT_FILE_NAME
            val family = if (isBaseDraft) {
                DocumentFamily.BASE
            } else {
                TwipConverter.inferDocumentFamily(entry.displayName, entry.mimeType)
            }
            val encrypted = !isBaseDraft && runCatching {
                securityInspector.isPasswordSealedArchive(file)
            }.getOrDefault(false)
            PendingRecoveryItem(
                sessionId = entry.sessionId,
                originUri = DocumentUri(entry.originUriRaw),
                displayName = entry.displayName,
                mimeType = entry.mimeType,
                family = family,
                lastCheckpointMillis = entry.lastCheckpointMillis,
                sizeBytes = file.length(),
                isEncrypted = encrypted,
                canExportStandalone = !isBaseDraft,
            )
        }
    }

    /**
     * Copies a pending recovery working file to [targetUri] on the device and clears its journal
     * once the write succeeds. Callers must ensure no open window is currently editing that origin.
     */
    suspend fun exportPendingRecovery(sessionId: String, targetUri: DocumentUri): Result<Unit> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val entry = sessionJournalDao.findBySessionId(sessionId)
                    ?: throw FileNotFoundException("Recovery entry not found")
                val workingFile = File(entry.workingFilePath)
                require(workingFile.name != OdbWorkingCopyStore.DRAFT_FILE_NAME) {
                    "Database delta draft cannot be exported without its origin .odb"
                }
                if (!workingFile.isFile || workingFile.length() <= 0L) {
                    throw FileNotFoundException(entry.displayName)
                }
                originConnector.writeFromWorkingFile(workingFile, targetUri).getOrThrow()
                sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath)
                recentDocuments.releasePermissionIfUnlisted(DocumentUri(entry.originUriRaw))
            }
        }

    /**
     * Permanently discards a pending recovery copy and its journal entry. Callers must ensure no
     * open window is currently editing that origin.
     */
    suspend fun discardPendingRecovery(sessionId: String): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            val entry = sessionJournalDao.findBySessionId(sessionId) ?: return@suspendRunCatching
            sandboxCleaner.forgetSession(entry.sessionId, entry.workingFilePath)
            recentDocuments.releasePermissionIfUnlisted(DocumentUri(entry.originUriRaw))
        }
    }

    suspend fun listVersions(uri: DocumentUri): List<DocumentVersion> = withContext(ioDispatcher) { versions.list(uri) }

    /** Puts [version] back into the document; what the document holds now becomes a version itself. */
    suspend fun restoreVersion(uri: DocumentUri, version: DocumentVersion): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            sessionJournalDao.requireNoUnsavedEdits(uri)
            val source = versions.file(uri, version)
            // Keeping the current content may push out the very version being restored.
            val stagingDir = File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.NEW_DOC_STAGING_DIR)
            val staged = File(stagingDir, "restore_${System.nanoTime()}")
            try {
                AtomicFiles.copyFileAtomically(source, staged)
                versions.keepCurrent(uri)
                originConnector.writeFromWorkingFile(staged, uri).getOrThrow()
                recentDocumentDao.updateFileSize(uri.raw, staged.length())
            } finally {
                staged.delete()
            }
        }
    }

    /** Copies [version] of the document called [displayName] to the kept copies, to be opened on its own. */
    suspend fun copyOfVersion(uri: DocumentUri, displayName: String, version: DocumentVersion): Result<DocumentUri> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val source = versions.file(uri, version)
                val dir = KeptCopyFiles.directory(originConnector)
                val existing = File(dir, KeptCopyFiles.nameFor(displayName, KeptCopyKind.OLDER_VERSION, version.savedAtEpochMillis))
                val target = if (existing.isFile && LocalFileState.of(existing).contentHash == LocalFileState.of(source).contentHash) {
                    existing
                } else if (!existing.isFile) {
                    AtomicFiles.copyFileAtomically(source, existing)
                    existing
                } else {
                    // The previous copy of this version was edited: create a fresh copy so the user gets the intact version.
                    val fresh = KeptCopyFiles.createFile(dir, displayName, KeptCopyKind.OLDER_VERSION, System.currentTimeMillis())
                    AtomicFiles.copyFileAtomically(source, fresh)
                    fresh
                }
                DocumentUri(target.toURI().toString())
            }
        }
}
