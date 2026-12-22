package com.libreproject.core.data

import com.libreproject.core.model.KeptCopyKind
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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

/** Thrown before any byte is written when the origin reports that it cannot be written. */
class OriginNotWritableException(uriRaw: String) :
    IOException("The original document is read-only and cannot be overwritten: $uriRaw")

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
)

internal object SafMetadataRules {
    /** Mirrors `DocumentsContract.Document.FLAG_SUPPORTS_WRITE`. */
    const val FLAG_SUPPORTS_WRITE = 0x00000002

    /**
     * Real provider modification time. Returns `0L` when the provider exposes none, which
     * disables timestamp conflict detection instead of reporting a false conflict on every save.
     */
    fun lastModifiedMillis(row: SafDocumentRow): Long {
        row.documentLastModifiedMillis?.takeIf { it > 0L }?.let { return it }
        row.mediaDateModifiedSeconds?.takeIf { it > 0L }?.let { return it * 1_000L }
        return 0L
    }

    /** A DocumentsProvider without `FLAG_SUPPORTS_WRITE` is read-only; unknown providers are assumed writable. */
    fun isWritable(row: SafDocumentRow): Boolean {
        val flags = row.documentFlags ?: return true
        return flags and FLAG_SUPPORTS_WRITE != 0
    }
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
    ) {
        requireValidSource(source)
        val backup = createBackup(target, backupDir, displayName)
        if (source.length() == 0L && backup != null && backup.length() > 0L) {
            // Checked before any byte is written, so there is nothing to restore.
            backup.delete()
            throw IOException("Refusing to replace a non-empty document with an empty working copy")
        }
        var keepBackup = false
        try {
            writeAll(source, target)
        } catch (writeError: Throwable) {
            if (backup != null) {
                try {
                    writeAll(backup, target)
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

    /** Local `file://` origins: write a sibling temp file, fsync it, then atomically replace the target. */
    fun writeLocalFileAtomically(source: File, target: File) {
        requireValidSource(source)
        if (source.length() == 0L && target.isFile && target.length() > 0L) {
            throw IOException("Refusing to replace a non-empty document with an empty working copy")
        }
        val parent = target.absoluteFile.parentFile ?: throw IOException("No parent directory: ${target.absolutePath}")
        parent.mkdirs()
        val temp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
        try {
            FileInputStream(source).use { input ->
                FileOutputStream(temp).use { output ->
                    input.copyTo(output)
                    output.flush()
                    output.fd.sync()
                }
            }
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            temp.delete()
        }
    }

    private fun requireValidSource(source: File) {
        if (!source.isFile) throw IOException("Working copy is missing: ${source.absolutePath}")
        if (!source.canRead()) throw IOException("Working copy is not readable: ${source.absolutePath}")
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
            input.use { src ->
                FileOutputStream(backup).use { dst ->
                    src.copyTo(dst)
                    dst.flush()
                    dst.fd.sync()
                }
            }
        } catch (e: Throwable) {
            backup.delete()
            throw e
        }
        return backup
    }

    private fun writeAll(source: File, target: OriginWriteTarget) {
        val channel = openUsableChannel(target)
        if (channel != null) {
            writeThroughChannel(source, channel)
        } else {
            target.openTruncatingStream().use { output ->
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
