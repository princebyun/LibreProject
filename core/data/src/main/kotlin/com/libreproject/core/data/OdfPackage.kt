package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Minimal OpenDocument package (ZIP) reader/writer that keeps the ODF packaging rules:
 * `mimetype` is the first entry and STORED (uncompressed), every other entry keeps its original
 * compression method, `META-INF/manifest.xml` lists the files of the package, and writes flush +
 * `fsync` before closing or atomically replacing targets.
 */
internal object OdfPackage {
    const val MIMETYPE_ENTRY = "mimetype"
    const val MANIFEST_ENTRY = "META-INF/manifest.xml"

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

    private fun writeToStream(fos: FileOutputStream, mimeType: String, entries: List<Entry>) {
        val names = HashSet<String>()
        val buffered = BufferedOutputStream(fos)
        val zip = ZipOutputStream(buffered)
        try {
            putEntry(zip, Entry(MIMETYPE_ENTRY, mimeType.toByteArray(Charsets.US_ASCII), ZipEntry.STORED))
            names += MIMETYPE_ENTRY
            for (entry in entries) {
                if (entry.name == MIMETYPE_ENTRY) continue
                if (!names.add(entry.name)) throw IOException("Duplicate package entry: ${entry.name}")
                putEntry(zip, entry)
            }
            zip.finish()
            buffered.flush()
        } finally {
            // Do not close fos here so caller can call fos.fd.sync() before closing.
            runCatching { zip.flush() }
        }
    }

    private fun writeEntriesToStream(fos: FileOutputStream, entries: List<Entry>) {
        val mimetype = entries.firstOrNull { it.name == MIMETYPE_ENTRY }
        val names = HashSet<String>()
        val buffered = BufferedOutputStream(fos)
        val zip = ZipOutputStream(buffered)
        try {
            if (mimetype != null) {
                putEntry(zip, Entry(MIMETYPE_ENTRY, mimetype.bytes, ZipEntry.STORED))
                names += MIMETYPE_ENTRY
            }
            for (entry in entries) {
                if (entry.name == MIMETYPE_ENTRY) continue
                if (!names.add(entry.name)) throw IOException("Duplicate package entry: ${entry.name}")
                putEntry(zip, entry)
            }
            zip.finish()
            buffered.flush()
        } finally {
            runCatching { zip.flush() }
        }
    }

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

    /** Rewrites the root `/` entry's `manifest:media-type` in [manifestXml] (e.g. when instantiating a template). */
    fun withRootMediaType(manifestXml: String, mimeType: String): String {
        val rootEntryRegex = Regex("""(<manifest:file-entry\b[^>]*manifest:full-path="/"[^>]*manifest:media-type=")([^"]*)("[^>]*/>)""")
        val match = rootEntryRegex.find(manifestXml) ?: return manifestXml
        val replacement = "${match.groupValues[1]}${XmlText.escapeAttr(mimeType)}${match.groupValues[3]}"
        return manifestXml.replaceRange(match.range, replacement)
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

    fun putEntry(zip: ZipOutputStream, entry: Entry) {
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
