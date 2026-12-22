package com.libreproject.core.data

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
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

data class OriginFileMetadata(
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    /** Real origin modification time, or `0L` when the provider does not report one. */
    val lastModifiedMillis: Long,
    /** `false` when the origin is known to reject writes (e.g. SAF document without `FLAG_SUPPORTS_WRITE`). */
    val isWritable: Boolean = true,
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

    /**
     * Releases any persisted SAF URI read/write grant for [uri] when the document is removed
     * from Recents so the app stays within Android's per-app persistable URI grant quota.
     */
    fun releasePersistableUriPermission(uri: DocumentUri) = Unit
}

@Singleton
class AndroidDocumentOriginConnector @Inject constructor(
    @ApplicationContext private val context: Context,
) : DocumentOriginConnector {

    override fun workingSessionsRootDir(): File {
        return File(context.filesDir, "working_sessions").apply { mkdirs() }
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
            )
        } ?: SafDocumentRow()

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
        )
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

    override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
        val parsed = Uri.parse(targetUri.raw)
        if (parsed.isLocalFile()) {
            SafeOriginWriter.writeLocalFileAtomically(sourceFile, File(parsed.path ?: targetUri.raw))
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
        )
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
