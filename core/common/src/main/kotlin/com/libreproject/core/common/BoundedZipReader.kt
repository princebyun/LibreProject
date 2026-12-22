package com.libreproject.core.common

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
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

/**
 * [input] cut off with [ZipLimitExceededException] once it has produced more than [maxBytes], for
 * entries that are streamed instead of read into memory. [readBytes] counts what came through.
 */
class BoundedInputStream(input: InputStream, private val maxBytes: Long, private val entryName: String) : FilterInputStream(input) {
    var readBytes: Long = 0L
        private set

    override fun read(): Int = super.read().also { if (it >= 0) count(1) }

    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }

    private fun count(bytes: Int) {
        readBytes += bytes
        if (readBytes > maxBytes) {
            throw ZipLimitExceededException("ZIP entry '$entryName' exceeded maximum decompressed size ($maxBytes bytes)")
        }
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
            listEntries(zip, maxEntries).map { it.name }
        }
    }

    /** The non-directory entries of an open [zip] in central-directory order, at most [maxEntries]. */
    fun listEntries(zip: ZipFile, maxEntries: Int = ZipReadLimits.PACKAGE_LIMITS.maxEntries): List<ZipEntry> {
        val result = ArrayList<ZipEntry>()
        val entries = zip.entries()
        var count = 0
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            count += 1
            if (count > maxEntries) {
                throw ZipLimitExceededException("ZIP archive exceeded maximum entry count ($maxEntries)")
            }
            if (!entry.isDirectory) result += entry
        }
        return result
    }

    /** Reads entries of an open [zip] one at a time, holding [limits] over all of them together. */
    class EntryReader(
        private val zip: ZipFile,
        private val limits: ZipReadLimits = ZipReadLimits.PACKAGE_LIMITS,
        alreadyReadBytes: Long = 0L,
    ) {
        var totalBytes: Long = alreadyReadBytes
            private set

        fun read(entry: ZipEntry): ByteArray {
            val remaining = (limits.maxTotalBytes - totalBytes).coerceAtLeast(0L)
            val cap = minOf(limits.maxEntryBytes, remaining)
            val bytes = zip.getInputStream(entry).use { readBoundedStream(it, cap, entry.name) }
            totalBytes += bytes.size.toLong()
            return bytes
        }
    }

    /** The compression method to write a copy of [entry] with: only STORED and DEFLATED are writable. */
    fun writableMethod(entry: ZipEntry): Int =
        if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED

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
            val reader = EntryReader(zip, limits)
            listEntries(zip, limits.maxEntries).filter { predicate(it.name) }.associate { it.name to reader.read(it) }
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
            val reader = EntryReader(zip, limits)
            listEntries(zip, limits.maxEntries).map { BoundedZipEntry(it.name, reader.read(it), writableMethod(it)) }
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
