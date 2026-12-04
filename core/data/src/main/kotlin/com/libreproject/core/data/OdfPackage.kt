package com.libreproject.core.data

import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Minimal OpenDocument package (ZIP) reader/writer that keeps the ODF packaging rules:
 * `mimetype` is the first entry and STORED (uncompressed), every other entry keeps its original
 * compression method, and `META-INF/manifest.xml` lists the files of the package.
 */
internal object OdfPackage {
    const val MIMETYPE_ENTRY = "mimetype"
    const val MANIFEST_ENTRY = "META-INF/manifest.xml"

    class Entry(val name: String, val bytes: ByteArray, val method: Int = ZipEntry.DEFLATED)

    /** Reads every file entry in central-directory order. An empty file is an empty package. */
    fun readEntries(file: File): List<Entry> {
        if (!file.isFile || file.length() == 0L) return emptyList()
        return ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .filterNot { it.isDirectory }
                .map { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    Entry(entry.name, bytes, if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED)
                }
                .toList()
        }
    }

    /** Writes [mimeType] as the STORED first entry, then [entries] in order (any `mimetype` among them is ignored). */
    fun write(target: File, mimeType: String, entries: List<Entry>) {
        val names = HashSet<String>()
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            putEntry(zip, Entry(MIMETYPE_ENTRY, mimeType.toByteArray(Charsets.US_ASCII), ZipEntry.STORED))
            names += MIMETYPE_ENTRY
            for (entry in entries) {
                if (entry.name == MIMETYPE_ENTRY) continue
                if (!names.add(entry.name)) throw IOException("Duplicate package entry: ${entry.name}")
                putEntry(zip, entry)
            }
        }
    }

    /**
     * Writes [entries] keeping their order and compression, except that a `mimetype` entry (if any)
     * always goes first and STORED, as ODF requires for type detection.
     */
    fun writeEntries(target: File, entries: List<Entry>) {
        val mimetype = entries.firstOrNull { it.name == MIMETYPE_ENTRY }
        val names = HashSet<String>()
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            if (mimetype != null) {
                putEntry(zip, Entry(MIMETYPE_ENTRY, mimetype.bytes, ZipEntry.STORED))
                names += MIMETYPE_ENTRY
            }
            for (entry in entries) {
                if (entry.name == MIMETYPE_ENTRY) continue
                if (!names.add(entry.name)) throw IOException("Duplicate package entry: ${entry.name}")
                putEntry(zip, entry)
            }
        }
    }

    /** A complete manifest for a package whose files are [paths] (`mimetype` and the manifest itself excluded). */
    fun buildManifest(mimeType: String, paths: List<String>): String = buildString {
        append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        append("""<manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">""")
        append('\n')
        append(""" <manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="$mimeType"/>""")
        append('\n')
        paths.filterNot { it == MIMETYPE_ENTRY || it == MANIFEST_ENTRY }.forEach { path ->
            append(""" <manifest:file-entry manifest:full-path="${escapeXmlAttr(path)}" manifest:media-type="${mediaTypeFor(path)}"/>""")
            append('\n')
        }
        append("</manifest:manifest>\n")
    }

    /** Adds entries for [paths] not yet listed, leaving everything else in [manifestXml] untouched. */
    fun withManifestEntries(manifestXml: String, paths: List<String>): String {
        val missing = paths.filterNot { path ->
            manifestXml.contains("""manifest:full-path="${escapeXmlAttr(path)}"""")
        }
        if (missing.isEmpty()) return manifestXml
        val closing = manifestXml.lastIndexOf("</manifest:manifest>")
        if (closing < 0) throw IOException("META-INF/manifest.xml has no closing manifest element")
        val additions = missing.joinToString(separator = "") { path ->
            """ <manifest:file-entry manifest:full-path="${escapeXmlAttr(path)}" manifest:media-type="${mediaTypeFor(path)}"/>""" + "\n"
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

    private fun escapeXmlAttr(value: String): String =
        value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
}
