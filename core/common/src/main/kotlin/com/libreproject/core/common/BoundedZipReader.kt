package com.libreproject.core.common

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Raised when a ZIP archive exceeds entry-count or decompressed-byte safety caps (Zip Bomb guard). */
class ZipLimitExceededException(message: String) : IOException(message)

/** Decompression safety limits for untrusted document archives. */
data class ZipReadLimits(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    val maxEntryBytes: Long = DEFAULT_MAX_ENTRY_BYTES,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(maxEntryBytes > 0L) { "maxEntryBytes must be positive" }
        require(maxTotalBytes >= maxEntryBytes) { "maxTotalBytes must be >= maxEntryBytes" }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 4_096
        const val DEFAULT_MAX_ENTRY_BYTES = 32L * 1024L * 1024L
        const val DEFAULT_MAX_TOTAL_BYTES = 64L * 1024L * 1024L

        /** Limits for XML-only inspection / embedded preview parsing. */
        val METADATA_LIMITS = ZipReadLimits(
            maxEntries = DEFAULT_MAX_ENTRIES,
            maxEntryBytes = 16L * 1024L * 1024L,
            maxTotalBytes = 32L * 1024L * 1024L,
        )

        /** Limits for full OpenDocument package rewrite operations (encrypt/decrypt/sign). */
        val PACKAGE_LIMITS = ZipReadLimits(
            maxEntries = 8_192,
            maxEntryBytes = 64L * 1024L * 1024L,
            maxTotalBytes = 128L * 1024L * 1024L,
        )
    }
}

/** Raw ZIP entry preserving original compression method (STORED vs DEFLATED). */
class BoundedZipEntry(
    val name: String,
    val bytes: ByteArray,
    val method: Int,
)

/**
 * Zip-Bomb-safe archive reader shared across `core:data` and `core:lok-engine`.
 *
 * Never trusts header-declared `ZipEntry.size` (which can be spoofed in malicious archives);
 * enforces actual decompressed byte counts while streaming and supports selective central-directory
 * extraction so large media entries are never decompressed when only XML metadata is needed.
 */
object BoundedZipReader {

    private const val BUFFER_SIZE = 8 * 1024

    /**
     * Reads all bytes from [input], throwing [ZipLimitExceededException] immediately if more than
     * [maxBytes] are produced.
     */
    fun readBoundedStream(input: InputStream, maxBytes: Long, entryName: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(BUFFER_SIZE)
        var total = 0L
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw ZipLimitExceededException(
                    "ZIP entry '$entryName' exceeded maximum decompressed size ($maxBytes bytes)",
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    /**
     * Lists non-directory entry names in central-directory order without decompressing any entry.
     * Throws [ZipLimitExceededException] if the archive exceeds [maxEntries].
     */
    fun listEntryNames(file: File, maxEntries: Int = ZipReadLimits.DEFAULT_MAX_ENTRIES): List<String> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return ZipFile(file).use { zip ->
            val names = ArrayList<String>()
            val entries = zip.entries()
            var count = 0
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count += 1
                if (count > maxEntries) {
                    throw ZipLimitExceededException("ZIP archive exceeded maximum entry count ($maxEntries)")
                }
                if (!entry.isDirectory) {
                    names += entry.name
                }
            }
            names
        }
    }

    /**
     * Selectively decompresses ONLY entries whose name satisfies [predicate], enforcing entry-count,
     * per-entry byte, and cumulative byte caps. Entries that do not match are never decompressed.
     */
    fun readFilteredEntries(
        file: File,
        limits: ZipReadLimits = ZipReadLimits.METADATA_LIMITS,
        predicate: (String) -> Boolean,
    ): Map<String, ByteArray> {
        if (!file.isFile || file.length() == 0L) return emptyMap()
        return ZipFile(file).use { zip ->
            val result = linkedMapOf<String, ByteArray>()
            val entries = zip.entries()
            var entryCount = 0
            var totalBytes = 0L
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                entryCount += 1
                if (entryCount > limits.maxEntries) {
                    throw ZipLimitExceededException("ZIP archive exceeded maximum entry count (${limits.maxEntries})")
                }
                if (entry.isDirectory || !predicate(entry.name)) continue
                val remaining = (limits.maxTotalBytes - totalBytes).coerceAtLeast(0L)
                val cap = minOf(limits.maxEntryBytes, remaining)
                val bytes = zip.getInputStream(entry).use { stream ->
                    readBoundedStream(stream, cap, entry.name)
                }
                totalBytes += bytes.size.toLong()
                result[entry.name] = bytes
            }
            result
        }
    }

    /**
     * Reads every non-directory entry in central-directory order while enforcing [limits].
     */
    fun readAllOrderedEntries(
        file: File,
        limits: ZipReadLimits = ZipReadLimits.PACKAGE_LIMITS,
    ): List<BoundedZipEntry> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return ZipFile(file).use { zip ->
            val result = ArrayList<BoundedZipEntry>()
            val entries = zip.entries()
            var entryCount = 0
            var totalBytes = 0L
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                entryCount += 1
                if (entryCount > limits.maxEntries) {
                    throw ZipLimitExceededException("ZIP archive exceeded maximum entry count (${limits.maxEntries})")
                }
                if (entry.isDirectory) continue
                val remaining = (limits.maxTotalBytes - totalBytes).coerceAtLeast(0L)
                val cap = minOf(limits.maxEntryBytes, remaining)
                val bytes = zip.getInputStream(entry).use { stream ->
                    readBoundedStream(stream, cap, entry.name)
                }
                totalBytes += bytes.size.toLong()
                val method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                result += BoundedZipEntry(entry.name, bytes, method)
            }
            result
        }
    }

    /**
     * Streaming fallback for callers that need sequential ZipInputStream traversal (e.g. non-seekable streams).
     */
    fun readFilteredStream(
        input: InputStream,
        limits: ZipReadLimits = ZipReadLimits.METADATA_LIMITS,
        predicate: (String) -> Boolean,
    ): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        ZipInputStream(input.buffered()).use { zip ->
            var entryCount = 0
            var totalBytes = 0L
            var entry = zip.nextEntry
            while (entry != null) {
                entryCount += 1
                if (entryCount > limits.maxEntries) {
                    throw ZipLimitExceededException("ZIP archive exceeded maximum entry count (${limits.maxEntries})")
                }
                if (!entry.isDirectory && predicate(entry.name)) {
                    val remaining = (limits.maxTotalBytes - totalBytes).coerceAtLeast(0L)
                    val cap = minOf(limits.maxEntryBytes, remaining)
                    val bytes = readBoundedStream(zip, cap, entry.name)
                    totalBytes += bytes.size.toLong()
                    result[entry.name] = bytes
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return result
    }
}
