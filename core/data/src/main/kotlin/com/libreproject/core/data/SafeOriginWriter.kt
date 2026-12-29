package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.model.KeptCopyKind
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import kotlin.coroutines.cancellation.CancellationException

/**
 * The origin write failed and so did restoring its previous content. The origin may be partly
 * written; [backupPath] keeps the only copy of what it held before, so it is never deleted.
 */
class OriginRestoreFailedException(writeError: Throwable, val backupPath: String) :
    IOException(
        "Saving to the original document failed and it could not be restored. Its previous content is kept at $backupPath",
        writeError,
    )

/** Nothing was written: the working copy is gone or holds nothing. The message is for developers. */
class UnusableWorkingCopyException(message: String) : IOException(message)

/** Thrown before any byte is written when the origin reports that it cannot be written. */
class OriginNotWritableException(uriRaw: String) :
    IOException("The original document is read-only and cannot be overwritten: $uriRaw")

/** Thrown before writing when available storage is clearly insufficient for an atomic save (G18, #47). */
class InsufficientStorageException(requiredBytes: Long, availableBytes: Long) :
    IOException("No space left on device (need ~$requiredBytes bytes, have $availableBytes bytes)")

/** Thrown when the backing storage provider does not support renaming the document in place (G10). */
class DocumentRenameUnsupportedException(uriRaw: String) :
    IOException("The storage provider does not support renaming: $uriRaw")

/**
 * Raw cursor values of a single SAF/ContentProvider row. Columns the provider does not
 * expose are `null`, so the resolution rules below can run as plain JVM code in unit tests.
 */
internal data class SafDocumentRow(
    val displayName: String? = null,
    val sizeBytes: Long? = null,
    /** `DocumentsContract.Document.COLUMN_LAST_MODIFIED` (epoch millis). */
    val documentLastModifiedMillis: Long? = null,
    /** `MediaStore.MediaColumns.DATE_MODIFIED` (epoch seconds); only read for MediaStore URIs. */
    val mediaDateModifiedSeconds: Long? = null,
    /** `DocumentsContract.Document.COLUMN_FLAGS`; only read for DocumentsProvider URIs. */
    val documentFlags: Int? = null,
    /** Explicit URI write-grant check when the provider does not expose `COLUMN_FLAGS`. */
    val hasWriteGrant: Boolean? = null,
)

internal object SafMetadataRules {
    /** Mirrors `DocumentsContract.Document.FLAG_SUPPORTS_WRITE`. */
    const val FLAG_SUPPORTS_WRITE = 0x00000002

    /** Mirrors `DocumentsContract.Document.FLAG_SUPPORTS_RENAME`. */
    const val FLAG_SUPPORTS_RENAME = 0x00000040

    /**
     * Real provider modification time. Returns `0L` when the provider exposes none, which
     * disables timestamp conflict detection instead of reporting a false conflict on every save.
     */
    fun lastModifiedMillis(row: SafDocumentRow): Long {
        row.documentLastModifiedMillis?.takeIf { it > 0L }?.let { return it }
        row.mediaDateModifiedSeconds?.takeIf { it > 0L }?.let { return it * 1_000L }
        return 0L
    }

    /**
     * A DocumentsProvider without `FLAG_SUPPORTS_WRITE` is read-only; for non-DocumentsProvider
     * URIs (e.g. messengers) the held URI write grant decides; unknown cases default to writable.
     */
    fun isWritable(row: SafDocumentRow): Boolean {
        val flags = row.documentFlags
        if (flags != null) return flags and FLAG_SUPPORTS_WRITE != 0
        return row.hasWriteGrant ?: true
    }

    /** Only DocumentsProvider URIs that explicitly advertise `FLAG_SUPPORTS_RENAME` support in-place rename (G10). */
    fun canRename(row: SafDocumentRow): Boolean =
        row.documentFlags != null && (row.documentFlags and FLAG_SUPPORTS_RENAME) != 0
}

/** Destination bytes of an origin document (a SAF `content://` URI in production). */
internal interface OriginWriteTarget {
    /** Current content for backup, or `null` when the target holds no content yet. */
    fun openCurrentContent(): InputStream?

    /**
     * A seekable channel that does NOT truncate on open (`"rw"`). Closing it must release the
     * underlying descriptor. Returns `null` (or throws) when the provider does not support it.
     */
    fun openSeekableChannel(): FileChannel?

    /** Fallback truncating stream (`"wt"`), used only when no seekable channel is available. */
    fun openTruncatingStream(): OutputStream
}

/**
 * Overwrites an origin document without leaving it destroyed on failure:
 * 1. validates the source working file,
 * 2. backs up the current origin content,
 * 3. rewrites in place through a `"rw"` channel (`truncate` + `force(true)`), falling back to `"wt"`,
 * 4. restores the backup if anything fails while writing; if the restore fails too, the backup is kept
 *    and [OriginRestoreFailedException] names it. The backup carries the document's name, so the user
 *    can find it among the kept copies ([KeptCopyFiles]).
 */
internal object SafeOriginWriter {

    fun write(
        source: File,
        target: OriginWriteTarget,
        backupDir: File,
        displayName: String,
        keptCopiesDir: File,
        onBackupCreated: ((File) -> Unit)? = null,
    ) {
        requireValidSource(source)
        val backup = createBackup(target, backupDir, displayName)
        if (source.length() == 0L && backup != null && backup.length() > 0L) {
            // Checked before any byte is written, so there is nothing to restore.
            backup.delete()
            throw UnusableWorkingCopyException("Refusing to replace a non-empty document with an empty working copy")
        }
        if (backup != null && onBackupCreated != null) {
            runCatching { onBackupCreated(backup) }
        }
        var keepBackup = false
        var targetOpenedForWrite = false
        try {
            writeAll(source, target) { targetOpenedForWrite = true }
        } catch (writeError: Throwable) {
            // If opening the target for writing failed before any byte could be modified (e.g.
            // read-only grant or missing file), the original is untouched: skip restore & backup keep.
            if (backup != null && targetOpenedForWrite) {
                try {
                    writeAll(backup, target) {}
                } catch (restoreError: Throwable) {
                    // The backup is now the only intact copy of the previous origin content.
                    keepBackup = true
                    val kept = runCatching { KeptCopyFiles.keepBackup(backup, keptCopiesDir) }.getOrDefault(backup)
                    if (writeError is CancellationException) {
                        writeError.addSuppressed(restoreError)
                        throw writeError
                    }
                    throw OriginRestoreFailedException(writeError, kept.absolutePath).apply {
                        addSuppressed(restoreError)
                    }
                }
            }
            throw writeError
        } finally {
            if (!keepBackup) backup?.delete()
        }
    }

    /** Local `file://` origins: replaces [target] atomically, but never a non-empty document with an empty one. */
    fun writeLocalFileAtomically(source: File, target: File) {
        requireValidSource(source)
        if (source.length() == 0L && target.isFile && target.length() > 0L) {
            throw UnusableWorkingCopyException("Refusing to replace a non-empty document with an empty working copy")
        }
        AtomicFiles.copyFileAtomically(source, target)
    }

    private fun requireValidSource(source: File) {
        if (!source.isFile) throw UnusableWorkingCopyException("Working copy is missing: ${source.absolutePath}")
        if (!source.canRead()) throw UnusableWorkingCopyException("Working copy is not readable: ${source.absolutePath}")
    }

    private fun createBackup(target: OriginWriteTarget, backupDir: File, displayName: String): File? {
        val input = target.openCurrentContent() ?: return null
        val backup = KeptCopyFiles.createFile(
            backupDir,
            displayName,
            KeptCopyKind.PREVIOUS_ORIGINAL,
            System.currentTimeMillis(),
        )
        try {
            input.use { AtomicFiles.copyStreamWithSync(it, backup) }
        } catch (e: Throwable) {
            backup.delete()
            throw e
        }
        return backup
    }

    private fun writeAll(source: File, target: OriginWriteTarget, onTargetOpened: () -> Unit) {
        val channel = openUsableChannel(target)
        if (channel != null) {
            onTargetOpened()
            writeThroughChannel(source, channel)
        } else {
            val stream = target.openTruncatingStream()
            onTargetOpened()
            stream.use { output ->
                FileInputStream(source).use { input -> input.copyTo(output) }
                output.flush()
                runCatching { (output as? FileOutputStream)?.fd?.sync() }
            }
        }
    }

    /** Opens the `"rw"` channel and probes that it is really seekable (pipe-backed descriptors are not). */
    private fun openUsableChannel(target: OriginWriteTarget): FileChannel? {
        val channel = try {
            target.openSeekableChannel()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return null
        return try {
            channel.position(0L)
            channel.size()
            channel
        } catch (_: IOException) {
            runCatching { channel.close() }
            null
        }
    }

    private fun writeThroughChannel(source: File, channel: FileChannel) {
        channel.use { out ->
            FileInputStream(source).channel.use { input ->
                val total = input.size()
                var written = 0L
                while (written < total) {
                    val n = out.transferFrom(input, written, total - written)
                    if (n <= 0L) throw IOException("Origin write stalled at $written of $total bytes")
                    written += n
                }
                out.truncate(total)
                out.force(true)
            }
        }
    }
}
