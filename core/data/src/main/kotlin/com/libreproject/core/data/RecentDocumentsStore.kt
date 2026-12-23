package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.db.RecentDocumentDao
import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.db.SessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.RecentDocument
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URI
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
    /** URI prefix of the documents in [appDocumentsDir], in the form their creators write it. */
    private val appDocumentsUriPrefix: String by lazy {
        originConnector.appDocumentsDir().toURI().toString().trimEnd('/') + "/"
    }

    private val versions = DocumentVersionFiles(originConnector)
    private val webDavLinks = WebDavLinkFiles(originConnector)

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
                    isStoredInApp = entity.uriRaw.startsWith(appDocumentsUriPrefix),
                )
            }
        }
    }

    suspend fun togglePin(uri: DocumentUri, pinned: Boolean) = withContext(ioDispatcher) {
        recentDocumentDao.setPinned(uri.raw, pinned)
    }

    /**
     * Lists every document stored inside the app again: earlier versions could drop one from recents
     * while its file stayed behind, unreachable.
     */
    suspend fun restoreAppDocuments(): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            val listed = recentDocumentDao.observeAll().first().mapTo(HashSet()) { it.uriRaw }
            originConnector.appDocumentsDir().listFiles().orEmpty()
                // Hidden files are half-written ones (AtomicFiles).
                .filter { it.isFile && !it.name.startsWith(".") && it.toURI().toString() !in listed }
                .forEach { file ->
                    val mimeType = OfficeFormats.mimeTypeForExtension(file.extension)
                    recentDocumentDao.upsert(
                        RecentDocumentEntity(
                            uriRaw = file.toURI().toString(),
                            displayName = file.name,
                            mimeType = mimeType,
                            familyName = TwipConverter.inferDocumentFamily(file.name, mimeType).name,
                            lastOpenedEpochMillis = file.lastModified(),
                            fileSizeBytes = file.length(),
                        ),
                    )
                }
        }
    }

    /** Deletes a document or kept copy stored inside the app: file, versions and list entry. */
    suspend fun deleteAppDocument(uri: DocumentUri): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching { deleteListed(uri, savedAppDocument(uri)) }
    }

    /** Copies a document or kept copy stored inside the app to [targetUri], then deletes the one in the app. */
    suspend fun moveAppDocumentTo(uri: DocumentUri, targetUri: DocumentUri): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            val file = savedAppDocument(uri)
            if (!file.isFile) throw FileNotFoundException(file.name)
            originConnector.writeFromWorkingFile(file, targetUri).getOrThrow()
            versions.move(from = uri, to = targetUri)
            deleteListed(uri, file)
        }
    }

    private suspend fun savedAppDocument(uri: DocumentUri): File {
        val file = File(URI(uri.raw)).canonicalFile
        val appFolders = listOf(originConnector.appDocumentsDir(), KeptCopyFiles.directory(originConnector))
        require(appFolders.any { it.canonicalFile == file.parentFile }) { "Not a document stored in the app" }
        sessionJournalDao.requireNoUnsavedEdits(uri)
        return file
    }

    private suspend fun deleteListed(uri: DocumentUri, file: File) {
        if (file.exists() && !file.delete()) throw IOException("Cannot delete ${file.name}")
        versions.clear(uri)
        // The server keeps its file; only the document in the app is gone.
        webDavLinks.removeDocument(file)
        recentDocumentDao.deleteByUri(uri.raw)
    }

    /** Drops a document from the list, with its versions, which only the list leads to. One stored inside the app goes through [deleteAppDocument] instead. */
    suspend fun remove(uri: DocumentUri) = withContext(ioDispatcher) {
        recentDocumentDao.deleteByUri(uri.raw)
        versions.clear(uri)
        releasePermissionIfUnlisted(uri)
    }

    /** Deletes the versions of documents that are not listed any more. */
    internal suspend fun forgetUnlistedVersions() {
        versions.retainOnly(recentDocumentDao.observeAll().first().map { DocumentUri(it.uriRaw) })
    }

    /** Lists [uri] as just opened. */
    internal suspend fun recordOpened(
        uri: DocumentUri,
        displayName: String,
        mimeType: String,
        family: DocumentFamily,
        sizeBytes: Long,
    ) = recentDocumentDao.upsertKeepingPin(
        RecentDocumentEntity(
            uriRaw = uri.raw,
            displayName = displayName,
            mimeType = mimeType,
            familyName = family.name,
            lastOpenedEpochMillis = System.currentTimeMillis(),
            fileSizeBytes = sizeBytes,
        ),
    )

    /**
     * Gives up the permission for a document that is no longer listed, unless an open window or a
     * crash-recovery copy still has to write it back; the clean close of that session comes here again.
     */
    internal suspend fun releasePermissionIfUnlisted(uri: DocumentUri) {
        val stillNeeded = suspendRunCatching {
            recentDocumentDao.findPinned(uri.raw) != null || sessionJournalDao.findRecoverableByOrigin(uri.raw) != null
        }.getOrDefault(true)
        if (!stillNeeded) originConnector.releasePersistableUriPermission(uri)
    }
}
