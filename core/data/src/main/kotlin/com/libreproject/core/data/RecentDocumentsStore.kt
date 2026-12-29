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

/** Another document in the app already has the name [documentName]. */
class DocumentNameTakenException(val documentName: String) : IOException("The name is taken: $documentName")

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
    private val uploadQueue: WebDavUploadQueue = WebDavUploadQueue.NONE,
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
     * `true` when [uri] can be read right now OR has an unsaved recovery copy waiting (which can
     * open even after a temporary external URI grant expires).
     */
    suspend fun canOpenOrRecover(uri: DocumentUri): Boolean = withContext(ioDispatcher) {
        val hasRecovery = suspendRunCatching {
            val journal = sessionJournalDao.findRecoverableByOrigin(uri.raw)
            journal != null && journal.hasUnflushedChanges &&
                File(journal.workingFilePath).let { it.isFile && it.length() > 0L }
        }.getOrDefault(false)
        hasRecovery || originConnector.hasReadAccess(uri)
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

    /**
     * Renames a document stored inside the app (`local_documents/`), keeping its file extension
     * and migrating its recent entry (including pin state), version history, and WebDAV links (G10).
     */
    suspend fun renameAppDocument(uri: DocumentUri, newBaseName: String): Result<RecentDocument> =
        renameDocument(uri, newBaseName, requireStoredInApp = true)

    /**
     * Renames either an in-app document (`local_documents/`) or an external document whose storage
     * provider supports in-place rename (SAF `FLAG_SUPPORTS_RENAME` or writable local `file://`),
     * preserving the file extension and migrating recents (including pin), version history, and
     * WebDAV links (G10).
     */
    suspend fun renameDocument(
        uri: DocumentUri,
        newBaseName: String,
        requireStoredInApp: Boolean = false,
    ): Result<RecentDocument> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val isStoredInApp = uri.raw.startsWith(appDocumentsUriPrefix) ||
                    isInsideKeptCopiesDir(uri)
                if (requireStoredInApp || isStoredInApp) {
                    val oldFile = savedAppDocument(uri)
                    if (!oldFile.isFile) throw FileNotFoundException(oldFile.name)
                    val ext = oldFile.extension
                    val safeBase = OfficeFormats.sanitizeDocumentBaseName(
                        newBaseName,
                        fallback = oldFile.nameWithoutExtension.ifBlank { "document" },
                    )
                    val newFileName = if (ext.isNotEmpty()) "$safeBase.$ext" else safeBase
                    val newFile = File(oldFile.parentFile, newFileName)
                    if (newFile.canonicalFile != oldFile.canonicalFile) {
                        if (newFile.exists()) throw DocumentNameTakenException(newFileName)
                        if (!oldFile.renameTo(newFile)) {
                            throw IOException("Could not rename ${oldFile.name} to $newFileName")
                        }
                    }
                    val newUri = DocumentUri(newFile.toURI().toString())
                    val listed = recentDocumentDao.observeAll().first().firstOrNull { it.uriRaw == uri.raw }
                    val pinned = listed?.isPinned ?: false
                    if (newUri != uri) {
                        // A queued upload would look for the old file; the changed list queues it again.
                        webDavLinks.linksForDocument(oldFile)
                            .forEach { link -> uploadQueue.cancel(link.accountId, link.remoteUrl) }
                        versions.move(from = uri, to = newUri)
                        webDavLinks.updateLocalPath(oldFile, newFile)
                        recentDocumentDao.deleteByUri(uri.raw)
                    }
                    val mimeType = OfficeFormats.mimeTypeForExtension(newFile.extension)
                    val family = TwipConverter.inferDocumentFamily(newFile.name, mimeType)
                    val lastOpened = listed?.lastOpenedEpochMillis ?: newFile.lastModified()
                    recentDocumentDao.upsert(
                        RecentDocumentEntity(
                            uriRaw = newUri.raw,
                            displayName = newFile.name,
                            mimeType = mimeType,
                            familyName = family.name,
                            lastOpenedEpochMillis = lastOpened,
                            fileSizeBytes = newFile.length(),
                            isPinned = pinned,
                        ),
                    )
                    RecentDocument(
                        uri = newUri,
                        displayName = newFile.name,
                        mimeType = mimeType,
                        family = family,
                        lastOpenedEpochMillis = lastOpened,
                        fileSizeBytes = newFile.length(),
                        isPinned = pinned,
                        hasPendingRecovery = false,
                        isStoredInApp = newUri.raw.startsWith(appDocumentsUriPrefix),
                    )
                } else {
                    sessionJournalDao.requireNoUnsavedEdits(uri)
                    val listed = recentDocumentDao.observeAll().first().firstOrNull { it.uriRaw == uri.raw }
                    val meta = originConnector.resolveMetadata(uri).getOrNull()
                    val currentName = meta?.displayName ?: listed?.displayName ?: "document"
                    val ext = currentName.substringAfterLast('.', "").takeIf { '.' in currentName }.orEmpty()
                    val currentBase = OfficeFormats.stripKnownOfficeExtension(currentName)
                        .ifBlank { currentName.substringBeforeLast('.', currentName) }
                        .ifBlank { "document" }
                    val safeBase = OfficeFormats.sanitizeDocumentBaseName(newBaseName, fallback = currentBase)
                    val newFileName = if (ext.isNotEmpty()) "$safeBase.$ext" else safeBase
                    val newUri = originConnector.renameOrigin(uri, newFileName).getOrThrow()
                    val pinned = listed?.isPinned ?: false
                    if (newUri != uri) {
                        versions.move(from = uri, to = newUri)
                        if (uri.raw.startsWith("file:") && newUri.raw.startsWith("file:")) {
                            runCatching {
                                val oldFile = File(URI(uri.raw))
                                val newFile = File(URI(newUri.raw))
                                webDavLinks.linksForDocument(oldFile)
                                    .forEach { link -> uploadQueue.cancel(link.accountId, link.remoteUrl) }
                                webDavLinks.updateLocalPath(oldFile, newFile)
                            }
                        }
                        recentDocumentDao.deleteByUri(uri.raw)
                    }
                    val updatedMeta = originConnector.resolveMetadata(newUri).getOrNull()
                    val finalName = updatedMeta?.displayName ?: newFileName
                    val mimeType = updatedMeta?.mimeType
                        ?: listed?.mimeType
                        ?: OfficeFormats.mimeTypeForExtension(ext)
                    val family = TwipConverter.inferDocumentFamily(finalName, mimeType)
                    val lastOpened = listed?.lastOpenedEpochMillis ?: System.currentTimeMillis()
                    val fileSize = updatedMeta?.sizeBytes?.takeIf { it > 0L } ?: listed?.fileSizeBytes ?: 0L
                    recentDocumentDao.upsert(
                        RecentDocumentEntity(
                            uriRaw = newUri.raw,
                            displayName = finalName,
                            mimeType = mimeType,
                            familyName = family.name,
                            lastOpenedEpochMillis = lastOpened,
                            fileSizeBytes = fileSize,
                            isPinned = pinned,
                        ),
                    )
                    RecentDocument(
                        uri = newUri,
                        displayName = finalName,
                        mimeType = mimeType,
                        family = family,
                        lastOpenedEpochMillis = lastOpened,
                        fileSizeBytes = fileSize,
                        isPinned = pinned,
                        hasPendingRecovery = false,
                        isStoredInApp = false,
                    )
                }
            }
        }

    private fun isInsideKeptCopiesDir(uri: DocumentUri): Boolean = runCatching {
        if (!uri.raw.startsWith("file:")) return false
        val file = File(URI(uri.raw)).canonicalFile
        KeptCopyFiles.directory(originConnector).canonicalFile == file.parentFile
    }.getOrDefault(false)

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

    /** Result of bulk-exporting app-internal documents to a user-chosen folder (G7). */
    data class BulkExportResult(val exportedCount: Int, val failedCount: Int)

    /**
     * Copies every document stored inside the app (`local_documents/`) to [treeUri] without
     * deleting originals, so the user can back up all internal documents before uninstalling (G7).
     */
    suspend fun exportAllAppDocumentsToTree(treeUri: DocumentUri): Result<BulkExportResult> = withContext(ioDispatcher) {
        suspendRunCatching {
            val files = originConnector.appDocumentsDir()
                .listFiles()
                .orEmpty()
                .filter { it.isFile && !it.name.startsWith(".") }
                .sortedBy { it.name.lowercase() }
            var exported = 0
            var failed = 0
            files.forEach { file ->
                val mime = OfficeFormats.mimeTypeForExtension(file.extension)
                val res = originConnector.exportFileToTree(treeUri, file.name, mime, file)
                if (res.isSuccess) exported++ else failed++
            }
            BulkExportResult(exportedCount = exported, failedCount = failed)
        }
    }

    /** Writes a plain-text diagnostics report to a user-picked SAF URI (G1). */
    suspend fun exportDiagnosticsText(targetUri: DocumentUri, text: String): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            originConnector.writeTextToUri(targetUri, text).getOrThrow()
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
        // Cancel any queued WebDAV uploads BEFORE deleting the file so links are still visible (#49).
        webDavLinks.linksForDocument(file)
            .forEach { link -> uploadQueue.cancel(link.accountId, link.remoteUrl) }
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

    /** Lists [uri] as just opened, and caps old unpinned external recents to avoid unbounded DB growth (G8). */
    internal suspend fun recordOpened(
        uri: DocumentUri,
        displayName: String,
        mimeType: String,
        family: DocumentFamily,
        sizeBytes: Long,
    ) {
        recentDocumentDao.upsertKeepingPin(
            RecentDocumentEntity(
                uriRaw = uri.raw,
                displayName = displayName,
                mimeType = mimeType,
                familyName = family.name,
                lastOpenedEpochMillis = System.currentTimeMillis(),
                fileSizeBytes = sizeBytes,
            ),
        )
        pruneExcessExternalRecents()
    }

    private suspend fun pruneExcessExternalRecents() {
        suspendRunCatching {
            val pending = sessionJournalDao.observePendingRecoveryUris().first().toSet()
            val evictable = recentDocumentDao.observeAll().first().filter { entity ->
                !entity.isPinned &&
                    entity.uriRaw !in pending &&
                    !entity.uriRaw.startsWith(appDocumentsUriPrefix)
            }
            if (evictable.size <= MAX_EXTERNAL_RECENTS) return
            evictable.sortedByDescending { it.lastOpenedEpochMillis }.drop(MAX_EXTERNAL_RECENTS).forEach { stale ->
                val staleUri = DocumentUri(stale.uriRaw)
                recentDocumentDao.deleteByUri(stale.uriRaw)
                versions.clear(staleUri)
                releasePermissionIfUnlisted(staleUri)
            }
        }
    }

    companion object {
        const val MAX_EXTERNAL_RECENTS = 200
    }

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
