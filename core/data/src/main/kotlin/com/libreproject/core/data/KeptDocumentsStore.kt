package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DocumentVersion
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.KeptCopyKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * What the app put aside so nothing is lost: copies kept after a save conflict, a failed recovery or
 * a failed write, and the previous versions of saved documents. Kept copies are saved to the device
 * or deleted through [RecentDocumentsStore], like the documents created in the app.
 */
@Singleton
class KeptDocumentsStore @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val recentDocumentDao: RecentDocumentDao,
    private val sessionJournalDao: SessionJournalDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val versions = DocumentVersionFiles(originConnector)

    /** Newest first. */
    suspend fun listKeptCopies(): List<KeptCopy> = withContext(ioDispatcher) {
        KeptCopyFiles.directory(originConnector).listFiles().orEmpty()
            .mapNotNull(KeptCopyFiles::describe)
            .sortedByDescending { it.savedAtEpochMillis }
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
                val target = File(dir, KeptCopyFiles.nameFor(displayName, KeptCopyKind.OLDER_VERSION, version.savedAtEpochMillis))
                if (!target.isFile) AtomicFiles.copyFileAtomically(source, target)
                DocumentUri(target.toURI().toString())
            }
        }
}
