package com.libreproject.core.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.model.DocumentUri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import javax.inject.Inject
import javax.inject.Singleton

/** Thrown when a dropped text file exceeds the bounded read limit (#26). */
class DroppedTextTooLargeException(val maxBytes: Int) :
    IllegalArgumentException("Dropped text exceeds $maxBytes bytes")

data class OriginFileMetadata(
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** Real origin modification time, or `0L` when the provider does not report one. */
    val lastModifiedMillis: Long,
    /** `false` when the origin is known to reject writes (e.g. SAF document without `FLAG_SUPPORTS_WRITE`). */
    val isWritable: Boolean = true,
    /** `true` when the backing storage supports renaming this document in place (G10). */
    val isRenameable: Boolean = isWritable,
)

/**
 * Whether the origin changed after [baselineMillis]. Providers without COLUMN_LAST_MODIFIED report
 * `0L`, which keeps the baseline at `0L` and disables the check instead of raising false conflicts.
 */
internal fun OriginFileMetadata.isModifiedSince(baselineMillis: Long): Boolean =
    baselineMillis > 0L && lastModifiedMillis > baselineMillis

/**
 * External file/SAF I/O boundary (ARCHITECTURE.md ADR-03).
 * Abstracts ContentResolver SAF streams and local file URIs for clean JVM unit testing.
 */
interface DocumentOriginConnector {
    fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata>
    fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long>
    fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit>
    fun workingSessionsRootDir(): File

    /** Available internal storage bytes for pre-save headroom checks (G18, G2). */
    fun availableStorageBytes(): Long = workingSessionsRootDir().usableSpace

    /**
     * Renames the origin document to [newDisplayName] (preserving extension) and returns the
     * resulting URI, which may differ from [uri] on SAF providers that encode names in document IDs (G10).
     */
    fun renameOrigin(uri: DocumentUri, newDisplayName: String): Result<DocumentUri> =
        Result.failure(DocumentRenameUnsupportedException(uri.raw))

    /**
     * Whether this app currently holds readable access to [uri]. Used before launching an external
     * `content://` recent entry when no pending recovery copy exists.
     */
    fun hasReadAccess(uri: DocumentUri): Boolean = resolveMetadata(uri).isSuccess

    /**
     * Whether [uri] is a document of another app that this one may still write to when no window of
     * it is open any more, even in a new process.
     */
    fun keepsWriteAccess(uri: DocumentUri): Boolean = false

    /** `true` when [writeFromWorkingFileWithBackupHook] invokes the backup hook on a single origin read (#52). */
    val supportsPreSaveBackupHook: Boolean get() = false

    fun writeFromWorkingFileWithBackupHook(
        sourceFile: File,
        targetUri: DocumentUri,
        onExistingContentBackup: (backupFile: File, lastModifiedMillis: Long) -> Unit,
    ): Result<Unit> = writeFromWorkingFile(sourceFile, targetUri)

    /**
     * Releases any persisted SAF URI read/write grant for [uri] when the document is removed
     * from Recents so the app stays within Android's per-app persistable URI grant quota.
     */
    fun releasePersistableUriPermission(uri: DocumentUri) = Unit

    /**
     * Creates a new document inside a user-picked SAF directory tree ([treeUri]) and copies
     * [sourceFile] into it (used for bulk backup export before uninstall, G7).
     */
    fun exportFileToTree(
        treeUri: DocumentUri,
        displayName: String,
        mimeType: String,
        sourceFile: File,
    ): Result<DocumentUri> = Result.failure(UnsupportedOperationException("Tree export is unavailable"))

    /**
     * Reads UTF-8 text from [uri] bounded strictly to [maxBytes] so a multi-megabyte dropped file
     * never causes OOM or copies unbounded bytes (#26).
     */
    fun readBoundedUtf8Text(uri: DocumentUri, maxBytes: Int = 256 * 1024): Result<String> = runCatching {
        val temp = File(workingSessionsRootDir(), ".drop_text_${System.nanoTime()}.tmp")
        try {
            val copied = copyToWorkingFile(uri, temp).getOrThrow()
            if (copied > maxBytes.toLong()) throw DroppedTextTooLargeException(maxBytes)
            temp.readText(Charsets.UTF_8)
        } finally {
            temp.delete()
        }
    }

    /** Writes plain UTF-8 text (e.g. a privacy-sanitized diagnostics report) to [targetUri] (G1). */
    fun writeTextToUri(targetUri: DocumentUri, text: String): Result<Unit> = runCatching {
        val temp = File(workingSessionsRootDir(), ".text_export_${System.nanoTime()}.txt")
        try {
            temp.writeText(text, Charsets.UTF_8)
            writeFromWorkingFile(temp, targetUri).getOrThrow()
        } finally {
            temp.delete()
        }
    }
}

@Singleton
class AndroidDocumentOriginConnector @Inject constructor(
    @ApplicationContext private val context: Context,
) : DocumentOriginConnector {

    override fun workingSessionsRootDir(): File {
        return File(context.filesDir, "working_sessions").apply { mkdirs() }
    }

    override fun hasReadAccess(uri: DocumentUri): Boolean {
        val parsed = Uri.parse(uri.raw)
        if (parsed.isLocalFile()) {
            val file = File(parsed.path ?: uri.raw)
            return file.isFile && file.canRead()
        }
        val granted = context.checkUriPermission(
            parsed,
            Process.myPid(),
            Process.myUid(),
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return true
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(parsed, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    override fun keepsWriteAccess(uri: DocumentUri): Boolean {
        val parsed = Uri.parse(uri.raw)
        return parsed.scheme == "content" && runCatching {
            context.contentResolver.persistedUriPermissions.any { it.uri == parsed && it.isWritePermission }
        }.getOrDefault(false)
    }

    override fun releasePersistableUriPermission(uri: DocumentUri) {
        val parsed = Uri.parse(uri.raw)
        if (parsed.scheme != "content") return
        val readWriteFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            context.contentResolver.releasePersistableUriPermission(parsed, readWriteFlags)
        }.onFailure {
            runCatching {
                context.contentResolver.releasePersistableUriPermission(
                    parsed,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
        val parsed = Uri.parse(uri.raw)
        if (parsed.isLocalFile()) {
            val file = File(parsed.path ?: uri.raw)
            if (!file.exists()) throw FileNotFoundException("Local file not found: ${file.absolutePath}")
            val ext = file.extension.lowercase()
            return@runCatching OriginFileMetadata(
                displayName = file.name,
                mimeType = mimeTypeForExtension(ext),
                sizeBytes = file.length(),
                lastModifiedMillis = file.lastModified(),
                isWritable = file.canWrite(),
                isRenameable = file.canWrite() && (file.parentFile?.canWrite() == true),
            )
        }

        val isDocumentUri = DocumentsContract.isDocumentUri(context, parsed)
        val isMediaStoreUri = parsed.authority == MediaStore.AUTHORITY
        // Null projection: non-DocumentsProvider sources may reject unknown column names.
        val row = context.contentResolver.query(parsed, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            SafDocumentRow(
                displayName = cursor.stringOrNull(OpenableColumns.DISPLAY_NAME),
                sizeBytes = cursor.longOrNull(OpenableColumns.SIZE),
                documentLastModifiedMillis = cursor.longOrNull(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                mediaDateModifiedSeconds = if (isMediaStoreUri) {
                    cursor.longOrNull(MediaStore.MediaColumns.DATE_MODIFIED)
                } else {
                    null
                },
                documentFlags = if (isDocumentUri) {
                    cursor.longOrNull(DocumentsContract.Document.COLUMN_FLAGS)?.toInt()
                } else {
                    null
                },
                hasWriteGrant = if (!isDocumentUri) {
                    context.checkUriPermission(
                        parsed,
                        Process.myPid(),
                        Process.myUid(),
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    null
                },
            )
        } ?: SafDocumentRow(
            hasWriteGrant = if (!isDocumentUri) {
                context.checkUriPermission(
                    parsed,
                    Process.myPid(),
                    Process.myUid(),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                null
            },
        )

        val providerMime = context.contentResolver.getType(parsed)
        val fallbackExt = OfficeFormats.extensionForMimeType(providerMime) ?: "odt"
        // DISPLAY_NAME comes from whichever app's provider sent the URI: keep only a plain file name.
        val resolvedName = OfficeFormats.safeLeafName(row.displayName)
            ?: OfficeFormats.safeLeafName(parsed.lastPathSegment)
            ?: "document.$fallbackExt"
        val resolvedMime = providerMime
            ?: mimeTypeForExtension(OfficeFormats.resolveExtension(resolvedName, null))

        OriginFileMetadata(
            displayName = resolvedName,
            mimeType = resolvedMime,
            sizeBytes = row.sizeBytes?.takeIf { it > 0L } ?: 0L,
            lastModifiedMillis = SafMetadataRules.lastModifiedMillis(row),
            isWritable = SafMetadataRules.isWritable(row),
            isRenameable = SafMetadataRules.canRename(row),
        )
    }

    override fun renameOrigin(uri: DocumentUri, newDisplayName: String): Result<DocumentUri> = runCatching {
        val safeName = OfficeFormats.safeLeafName(newDisplayName)
            ?: throw IllegalArgumentException("Invalid document name: $newDisplayName")
        val parsed = Uri.parse(uri.raw)
        if (parsed.isLocalFile()) {
            val oldFile = File(parsed.path ?: uri.raw)
            if (!oldFile.isFile) throw FileNotFoundException("Local file not found: ${oldFile.absolutePath}")
            val newFile = File(oldFile.parentFile, safeName)
            if (newFile.canonicalFile != oldFile.canonicalFile) {
                if (newFile.exists()) throw DocumentNameTakenException(safeName)
                if (!oldFile.renameTo(newFile)) {
                    throw java.io.IOException("Could not rename ${oldFile.name} to $safeName")
                }
            }
            return@runCatching DocumentUri(newFile.toURI().toString())
        }
        if (!DocumentsContract.isDocumentUri(context, parsed)) {
            throw DocumentRenameUnsupportedException(uri.raw)
        }
        val meta = resolveMetadata(uri).getOrNull()
        if (meta != null && !meta.isRenameable) {
            throw DocumentRenameUnsupportedException(uri.raw)
        }
        val renamedUri = DocumentsContract.renameDocument(context.contentResolver, parsed, safeName)
            ?: throw java.io.IOException("Storage provider failed to rename document to $safeName")
        DocumentUri(renamedUri.toString())
    }

    override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
        destinationFile.parentFile?.mkdirs()
        val parsed = Uri.parse(uri.raw)
        if (parsed.isLocalFile()) {
            val source = File(parsed.path ?: uri.raw)
            if (!source.exists()) throw FileNotFoundException("Source file not found: ${source.absolutePath}")
            source.inputStream().buffered().use { input ->
                return@runCatching AtomicFiles.copyStreamWithSync(input, destinationFile)
            }
        }

        val inputStream = context.contentResolver.openInputStream(parsed)
            ?: throw FileNotFoundException("Unable to open SAF input stream: ${uri.raw}")
        inputStream.buffered().use { input ->
            AtomicFiles.copyStreamWithSync(input, destinationFile)
        }
    }

    override fun readBoundedUtf8Text(uri: DocumentUri, maxBytes: Int): Result<String> = runCatching {
        val parsed = Uri.parse(uri.raw)
        val stream = if (parsed.isLocalFile()) {
            val source = File(parsed.path ?: uri.raw)
            if (!source.exists()) throw FileNotFoundException("Source file not found: ${source.absolutePath}")
            if (source.length() > maxBytes.toLong()) throw DroppedTextTooLargeException(maxBytes)
            source.inputStream()
        } else {
            context.contentResolver.openInputStream(parsed)
                ?: throw FileNotFoundException("Unable to open SAF input stream: ${uri.raw}")
        }
        stream.buffered().use { input ->
            val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 8192))
            val buf = ByteArray(8192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) throw DroppedTextTooLargeException(maxBytes)
                out.write(buf, 0, read)
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    override val supportsPreSaveBackupHook: Boolean = true

    override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> =
        writeFromWorkingFileInternal(sourceFile, targetUri, onExistingContentBackup = null)

    override fun writeFromWorkingFileWithBackupHook(
        sourceFile: File,
        targetUri: DocumentUri,
        onExistingContentBackup: (backupFile: File, lastModifiedMillis: Long) -> Unit,
    ): Result<Unit> = writeFromWorkingFileInternal(sourceFile, targetUri, onExistingContentBackup)

    private fun writeFromWorkingFileInternal(
        sourceFile: File,
        targetUri: DocumentUri,
        onExistingContentBackup: ((backupFile: File, lastModifiedMillis: Long) -> Unit)?,
    ): Result<Unit> = runCatching {
        val parsed = Uri.parse(targetUri.raw)
        if (parsed.isLocalFile()) {
            val target = File(parsed.path ?: targetUri.raw)
            if (target.isFile && onExistingContentBackup != null) {
                runCatching { onExistingContentBackup(target, target.lastModified()) }
            }
            SafeOriginWriter.writeLocalFileAtomically(sourceFile, target)
            return@runCatching
        }

        val metadata = resolveMetadata(targetUri).getOrNull()
        if (metadata != null && !metadata.isWritable) throw OriginNotWritableException(targetUri.raw)

        SafeOriginWriter.write(
            source = sourceFile,
            target = ContentResolverWriteTarget(context, parsed),
            backupDir = File(workingSessionsRootDir(), WorkingCopyCoordinator.ORIGIN_BACKUP_DIR),
            displayName = metadata?.displayName.orEmpty(),
            keptCopiesDir = KeptCopyFiles.directory(this),
            onBackupCreated = onExistingContentBackup?.let { hook ->
                { backup -> hook(backup, metadata?.lastModifiedMillis ?: 0L) }
            },
        )
    }

    override fun exportFileToTree(
        treeUri: DocumentUri,
        displayName: String,
        mimeType: String,
        sourceFile: File,
    ): Result<DocumentUri> = runCatching {
        val parsedTree = Uri.parse(treeUri.raw)
        if (parsedTree.isLocalFile()) {
            val dir = File(parsedTree.path ?: treeUri.raw).apply { mkdirs() }
            val safeName = OfficeFormats.safeLeafName(displayName) ?: sourceFile.name
            val target = uniqueFileIn(dir, safeName)
            SafeOriginWriter.writeLocalFileAtomically(sourceFile, target)
            return@runCatching DocumentUri(target.toURI().toString())
        }
        val parentDocId = DocumentsContract.getTreeDocumentId(parsedTree)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(parsedTree, parentDocId)
        val safeName = OfficeFormats.safeLeafName(displayName) ?: sourceFile.name
        val createdUri = DocumentsContract.createDocument(context.contentResolver, parentDocUri, mimeType, safeName)
            ?: throw FileNotFoundException("Unable to create document '$safeName' in folder")
        val output = context.contentResolver.openOutputStream(createdUri, "wt")
            ?: throw FileNotFoundException("Unable to write created document '$safeName'")
        output.use { out ->
            sourceFile.inputStream().buffered().use { input -> input.copyTo(out) }
            out.flush()
        }
        DocumentUri(createdUri.toString())
    }

    private fun uniqueFileIn(dir: File, fileName: String): File {
        val base = fileName.substringBeforeLast('.', fileName)
        val ext = fileName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && '.' in fileName }
        var candidate = File(dir, fileName)
        var counter = 1
        while (candidate.exists()) {
            candidate = File(dir, if (ext != null) "$base ($counter).$ext" else "$base ($counter)")
            counter++
        }
        return candidate
    }

    private class ContentResolverWriteTarget(
        private val context: Context,
        private val uri: Uri,
    ) : OriginWriteTarget {
        override fun openCurrentContent(): InputStream? = try {
            context.contentResolver.openInputStream(uri)
        } catch (_: FileNotFoundException) {
            null
        }

        override fun openSeekableChannel(): FileChannel? {
            val descriptor = context.contentResolver.openFileDescriptor(uri, "rw") ?: return null
            // Closing the channel closes the stream, which closes (and commits) the descriptor.
            return ParcelFileDescriptor.AutoCloseOutputStream(descriptor).channel
        }

        override fun openTruncatingStream(): OutputStream =
            context.contentResolver.openOutputStream(uri, "wt")
                ?: throw FileNotFoundException("Unable to open SAF output stream: $uri")
    }

    companion object {
        fun mimeTypeForExtension(ext: String): String = OfficeFormats.mimeTypeForExtension(ext)

        private fun Uri.isLocalFile(): Boolean = scheme.isNullOrEmpty() || scheme == "file"

        private fun Cursor.stringOrNull(column: String): String? {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return null
            return runCatching { getString(idx) }.getOrNull()
        }

        private fun Cursor.longOrNull(column: String): Long? {
            val idx = getColumnIndex(column)
            if (idx < 0 || isNull(idx)) return null
            return runCatching { getLong(idx) }.getOrNull()
        }
    }
}
