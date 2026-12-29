package com.libreproject.core.common

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Minimal OpenDocument package (ZIP) reader/writer that keeps the ODF packaging rules:
 * `mimetype` is the first entry and STORED (uncompressed), every other entry keeps its original
 * compression method, `META-INF/manifest.xml` lists the files of the package, and writes flush +
 * `fsync` before closing or atomically replacing targets.
 */
object OdfPackage {
    const val MIMETYPE_ENTRY = "mimetype"
    const val MANIFEST_ENTRY = "META-INF/manifest.xml"
    const val CONTENT_ENTRY = "content.xml"

    class Entry(val name: String, val bytes: ByteArray, val method: Int = ZipEntry.DEFLATED)

    /** Reads every file entry in central-directory order with Zip-Bomb size/count caps. An empty file is an empty package. */
    fun readEntries(file: File, limits: ZipReadLimits = ZipReadLimits.PACKAGE_LIMITS): List<Entry> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return BoundedZipReader.readAllOrderedEntries(file, limits).map { raw ->
            Entry(raw.name, raw.bytes, raw.method)
        }
    }

    /** Writes [mimeType] as the STORED first entry, then [entries] in order, finishing with `fsync`. */
    fun write(target: File, mimeType: String, entries: List<Entry>) {
        target.absoluteFile.parentFile?.mkdirs()
        FileOutputStream(target).use { fos ->
            writeToStream(fos, mimeType, entries)
            fos.flush()
            fos.fd.sync()
        }
    }

    /** Atomically writes [mimeType] + [entries] through a sibling temp file with `fsync`. */
    fun writeAtomically(target: File, mimeType: String, entries: List<Entry>) {
        AtomicFiles.writeAtomically(target) { fos ->
            writeToStream(fos, mimeType, entries)
        }
    }

    /**
     * Writes [entries] keeping their order and compression, except that a `mimetype` entry (if any)
     * always goes first and STORED, finishing with `fsync`.
     */
    fun writeEntries(target: File, entries: List<Entry>) {
        target.absoluteFile.parentFile?.mkdirs()
        FileOutputStream(target).use { fos ->
            writeEntriesToStream(fos, entries)
            fos.flush()
            fos.fd.sync()
        }
    }

    /** Atomically writes [entries] through a sibling temp file with `fsync`. */
    fun writeEntriesAtomically(target: File, entries: List<Entry>) {
        AtomicFiles.writeAtomically(target) { fos ->
            writeEntriesToStream(fos, entries)
        }
    }

    /**
     * Streams one ODF package into [fos]: [mimeType] (if any) first and STORED, then whatever
     * [writeBody] puts. Leaves [fos] open so the caller can `fsync` it before closing.
     */
    fun writeOdf(fos: FileOutputStream, mimeType: ByteArray?, writeBody: (Writer) -> Unit) {
        val buffered = BufferedOutputStream(fos)
        val zip = ZipOutputStream(buffered)
        try {
            if (mimeType != null) putEntry(zip, Entry(MIMETYPE_ENTRY, mimeType, ZipEntry.STORED))
            writeBody(Writer(zip))
            zip.finish()
            buffered.flush()
        } finally {
            runCatching { zip.flush() }
        }
    }

    /** Adds entries to the package being written by [writeOdf]; every name at most once. */
    class Writer internal constructor(private val zip: ZipOutputStream) {
        private val names = hashSetOf(MIMETYPE_ENTRY)

        /** Adds [entry]. A `mimetype` is skipped: [writeOdf] already wrote it as the first entry. */
        fun put(entry: Entry) {
            if (entry.name == MIMETYPE_ENTRY) return
            requireNewName(entry.name)
            putEntry(zip, entry)
        }

        /**
         * Adds a copy of [source] from another package whose bytes [writeBytes] streams across.
         * A STORED entry declares its size and CRC up front; [ZipOutputStream] checks them against
         * the bytes written, so a lying header fails the write.
         */
        fun putCopy(source: ZipEntry, writeBytes: (OutputStream) -> Unit) {
            requireNewName(source.name)
            val copy = ZipEntry(source.name)
            if (source.method == ZipEntry.STORED) {
                copy.method = ZipEntry.STORED
                copy.size = source.size
                copy.compressedSize = source.size
                copy.crc = source.crc
            } else {
                copy.method = ZipEntry.DEFLATED
            }
            zip.putNextEntry(copy)
            writeBytes(zip)
            zip.closeEntry()
        }

        /**
         * Streams an entry named [name] into the package without holding its payload in memory.
         * For [ZipEntry.STORED], [size] and [crc] must be provided up front.
         */
        fun putStream(
            name: String,
            method: Int = ZipEntry.DEFLATED,
            size: Long = -1L,
            crc: Long = -1L,
            writeBytes: (OutputStream) -> Unit,
        ) {
            if (name == MIMETYPE_ENTRY) return
            requireNewName(name)
            val entry = ZipEntry(name)
            if (method == ZipEntry.STORED) {
                require(size >= 0L && crc >= 0L) { "STORED entry '$name' requires size and crc" }
                entry.method = ZipEntry.STORED
                entry.size = size
                entry.compressedSize = size
                entry.crc = crc
            } else {
                entry.method = ZipEntry.DEFLATED
            }
            zip.putNextEntry(entry)
            writeBytes(zip)
            zip.closeEntry()
        }

        private fun requireNewName(name: String) {
            if (!names.add(name)) throw IOException("Duplicate package entry: $name")
        }
    }

    private fun writeToStream(fos: FileOutputStream, mimeType: String, entries: List<Entry>) =
        writeOdf(fos, mimeType.toByteArray(Charsets.US_ASCII)) { out -> entries.forEach(out::put) }

    private fun writeEntriesToStream(fos: FileOutputStream, entries: List<Entry>) =
        writeOdf(fos, entries.firstOrNull { it.name == MIMETYPE_ENTRY }?.bytes) { out -> entries.forEach(out::put) }

    /** A complete manifest for a package whose files are [paths] (`mimetype` and the manifest itself excluded). */
    fun buildManifest(mimeType: String, paths: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">""")
        append('\n')
        append(""" <manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="${XmlText.escapeAttr(mimeType)}"/>""")
        append('\n')
        paths.filterNot { it == MIMETYPE_ENTRY || it == MANIFEST_ENTRY }.forEach { path ->
            append(""" <manifest:file-entry manifest:full-path="${XmlText.escapeAttr(path)}" manifest:media-type="${mediaTypeFor(path)}"/>""")
            append('\n')
        }
        append("</manifest:manifest>\n")
    }

    private val FILE_ENTRY_REGEX = Regex("""<manifest:file-entry(?=\s)[^>]*>""")
    private val FULL_PATH_REGEX = Regex("""(?<=\s)manifest:full-path\s*=\s*("[^"]*"|'[^']*')""")
    private val MEDIA_TYPE_REGEX = Regex("""(?<=\s)manifest:media-type\s*=\s*("[^"]*"|'[^']*')""")

    /** Rewrites the root `/` entry's `manifest:media-type` in [manifestXml] (e.g. when instantiating a template). */
    fun withRootMediaType(manifestXml: String, mimeType: String): String {
        val root = FILE_ENTRY_REGEX.findAll(manifestXml)
            .firstOrNull { FULL_PATH_REGEX.find(it.value)?.groupValues?.get(1)?.trim('"', '\'') == "/" }
            ?: return manifestXml
        val written = "manifest:media-type=\"${XmlText.escapeAttr(mimeType)}\""
        val existing = MEDIA_TYPE_REGEX.find(root.value)
        val replacement = if (existing != null) {
            root.value.replaceRange(existing.range, written)
        } else {
            root.value.replaceFirst("<manifest:file-entry", "<manifest:file-entry $written")
        }
        return manifestXml.replaceRange(root.range, replacement)
    }

    /** Adds entries for [paths] not yet listed, leaving everything else in [manifestXml] untouched. */
    fun withManifestEntries(manifestXml: String, paths: List<String>): String {
        val missing = paths.filterNot { path ->
            manifestXml.contains("""manifest:full-path="${XmlText.escapeAttr(path)}"""")
        }
        if (missing.isEmpty()) return manifestXml
        val closing = manifestXml.lastIndexOf("</manifest:manifest>")
        if (closing < 0) throw IOException("META-INF/manifest.xml has no closing manifest element")
        val additions = missing.joinToString(separator = "") { path ->
            """ <manifest:file-entry manifest:full-path="${XmlText.escapeAttr(path)}" manifest:media-type="${mediaTypeFor(path)}"/>""" + "\n"
        }
        return manifestXml.substring(0, closing) + additions + manifestXml.substring(closing)
    }

    fun mediaTypeFor(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "xml" -> "text/xml"
        "json" -> "application/json"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        else -> "application/octet-stream"
    }

    private fun putEntry(zip: ZipOutputStream, entry: Entry) {
        val zipEntry = ZipEntry(entry.name)
        if (entry.method == ZipEntry.STORED) {
            zipEntry.method = ZipEntry.STORED
            zipEntry.size = entry.bytes.size.toLong()
            zipEntry.compressedSize = entry.bytes.size.toLong()
            zipEntry.crc = CRC32().apply { update(entry.bytes) }.value
        } else {
            zipEntry.method = ZipEntry.DEFLATED
        }
        zip.putNextEntry(zipEntry)
        zip.write(entry.bytes)
        zip.closeEntry()
    }
}
