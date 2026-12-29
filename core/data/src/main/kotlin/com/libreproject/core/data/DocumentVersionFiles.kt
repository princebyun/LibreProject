package com.libreproject.core.data

import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.DocumentVersion
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * Keeps what a document held before each save, a few versions per document, inside the app.
 * Versions are named by the time that content was saved, in one folder per document.
 */
internal class DocumentVersionFiles(
    private val originConnector: DocumentOriginConnector,
    private val maxFileBytes: Long = MAX_FILE_BYTES,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
) {
    private val rootDir: File get() = File(originConnector.workingSessionsRootDir(), VERSIONS_DIR)

    /** Newest first. */
    fun list(origin: DocumentUri): List<DocumentVersion> =
        versionsIn(directoryFor(origin)).map { DocumentVersion(it.name.toLong(), it.length()) }.asReversed()

    fun file(origin: DocumentUri, version: DocumentVersion): File =
        File(directoryFor(origin), version.savedAtEpochMillis.toString())
            .also { if (!it.isFile) throw FileNotFoundException("Version ${it.name} no longer exists") }

    /**
     * Writes the current content of [origin] into version history directly from a pre-fetched copy
     * [existingCopy] (preserving the single-read pre-save backup path, #52).
     */
    fun keepFromExistingCopy(
        origin: DocumentUri,
        existingCopy: File,
        lastModifiedMillis: Long,
        writingEncrypted: Boolean = false,
    ) {
        runCatching {
            if (writingEncrypted && !OdfArchiveSealer.isEncryptedArchive(existingCopy)) {
                clear(origin)
                return
            }
            val size = existingCopy.length()
            if (size !in 1..maxFileBytes) return
            val dir = directoryFor(origin).apply { mkdirs() }
            if (dir.usableSpace < size * SPACE_FACTOR) return
            val newest = versionsIn(dir).lastOrNull()
            if (newest != null && hasSameContent(newest, existingCopy)) return
            val savedAt = lastModifiedMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
            val name = maxOf(savedAt, (newest?.name?.toLong() ?: 0L) + 1)
            val incoming = File(dir, "$INCOMING_PREFIX${System.nanoTime()}")
            try {
                existingCopy.copyTo(incoming, overwrite = true)
                incoming.renameTo(File(dir, name.toString()))
            } finally {
                incoming.delete()
            }
            thinOut(dir)
            limitTotalSize(dir)
        }
    }

    /**
     * Keeps the current content of [origin], which is about to be replaced. When [writingEncrypted]
     * is `true` and [origin] is currently unencrypted, clears all prior plaintext versions instead
     * so no readable copy remains behind (#18).
     */
    fun keepCurrent(origin: DocumentUri, writingEncrypted: Boolean = false) {
        runCatching {
            val metadata = originConnector.resolveMetadata(origin).getOrNull() ?: run {
                if (writingEncrypted) clear(origin)
                return
            }
            val dir = directoryFor(origin)
            if (metadata.sizeBytes > maxFileBytes) {
                if (writingEncrypted) clear(origin)
                return
            }
            dir.mkdirs()
            // The save itself needs room for the working copy and a backup of the origin.
            if (dir.usableSpace < metadata.sizeBytes * SPACE_FACTOR) {
                if (writingEncrypted) clear(origin)
                return
            }
            val incoming = File(dir, "$INCOMING_PREFIX${System.nanoTime()}")
            try {
                originConnector.copyToWorkingFile(origin, incoming).getOrThrow()
                if (writingEncrypted && !OdfArchiveSealer.isEncryptedArchive(incoming)) {
                    clear(origin)
                    return
                }
                if (incoming.length() !in 1..maxFileBytes) return
                val newest = versionsIn(dir).lastOrNull()
                if (newest != null && hasSameContent(newest, incoming)) return
                val savedAt = metadata.lastModifiedMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
                // Always the newest, even when the provider's clock says otherwise.
                val name = maxOf(savedAt, (newest?.name?.toLong() ?: 0L) + 1)
                incoming.renameTo(File(dir, name.toString()))
            } finally {
                incoming.delete()
            }
            thinOut(dir)
            limitTotalSize(dir)
        }
    }

    /** Purges leftover `.incoming_*` staging files left by a killed save (#45). */
    fun purgeStaleIncomingFiles(): Int {
        var removed = 0
        rootDir.listFiles().orEmpty().filter { it.isDirectory }.forEach { dir ->
            dir.listFiles().orEmpty()
                .filter { it.isFile && it.name.startsWith(INCOMING_PREFIX) }
                .forEach { if (it.delete()) removed += 1 }
        }
        return removed
    }

    fun clear(origin: DocumentUri) {
        directoryFor(origin).deleteRecursively()
    }

    /** The document [from] now lives at [to], with its history. */
    fun move(from: DocumentUri, to: DocumentUri) {
        val source = directoryFor(from)
        if (!source.isDirectory) return
        clear(to)
        if (!source.renameTo(directoryFor(to))) source.deleteRecursively()
    }

    /** Drops the versions of every document not in [origins]: nothing leads to them any more. */
    fun retainOnly(origins: Collection<DocumentUri>) {
        val kept = origins.mapTo(HashSet()) { directoryFor(it).name }
        rootDir.listFiles().orEmpty().filter { it.name !in kept }.forEach { it.deleteRecursively() }
    }

    private fun directoryFor(origin: DocumentUri): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(origin.raw.toByteArray(Charsets.UTF_8))
        return File(rootDir, digest.take(16).joinToString("") { "%02x".format(it) })
    }

    private fun thinOut(dir: File) {
        while (true) {
            val versions = versionsIn(dir)
            if (versions.size <= MAX_VERSIONS) return
            if (!versions[versionToDrop(versions.map { it.name.toLong() })].delete()) return
        }
    }

    /** Drops the oldest versions of any document, but never the newest one in [current]. */
    private fun limitTotalSize(current: File) {
        val newest = versionsIn(current).lastOrNull()
        val all = rootDir.listFiles().orEmpty().flatMap(::versionsIn).sortedBy { it.name.toLong() }
        var total = all.sumOf { it.length() }
        for (version in all) {
            if (total <= maxTotalBytes) return
            if (version == newest) continue
            val size = version.length()
            if (version.delete()) total -= size
        }
    }

    /** Oldest first. */
    private fun versionsIn(dir: File): List<File> =
        dir.listFiles().orEmpty().filter { it.isFile && it.name.toLongOrNull() != null }.sortedBy { it.name.toLong() }

    private fun hasSameContent(first: File, second: File): Boolean {
        if (first.length() != second.length()) return false
        DataInputStream(first.inputStream()).use { a ->
            DataInputStream(second.inputStream()).use { b ->
                val bufferA = ByteArray(COMPARE_CHUNK_BYTES)
                val bufferB = ByteArray(COMPARE_CHUNK_BYTES)
                var remaining = first.length()
                while (remaining > 0L) {
                    val count = minOf(remaining, COMPARE_CHUNK_BYTES.toLong()).toInt()
                    a.readFully(bufferA, 0, count)
                    b.readFully(bufferB, 0, count)
                    // The tails left by a shorter last chunk are equal: both hold the previous, equal chunk.
                    if (!bufferA.contentEquals(bufferB)) return false
                    remaining -= count
                }
            }
        }
        return true
    }

    companion object {
        const val VERSIONS_DIR = "versions"
        const val INCOMING_PREFIX = ".incoming_"
        const val MAX_VERSIONS = 5
        private const val MAX_FILE_BYTES = 50L * 1024 * 1024
        private const val MAX_TOTAL_BYTES = 300L * 1024 * 1024
        private const val SPACE_FACTOR = 4
        private const val COMPARE_CHUNK_BYTES = 64 * 1024

        /**
         * Which of [savedAt] (oldest first) to give up. A few saves in a row must not push out what the
         * document was before them, so it is the one closest in time to the version after it; the oldest
         * and the newest stay.
         */
        fun versionToDrop(savedAt: List<Long>): Int =
            (1 until savedAt.lastIndex).minByOrNull { savedAt[it + 1] - savedAt[it] } ?: 0
    }
}
