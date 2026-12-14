package com.libreproject.core.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BoundedZipReaderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun readFilteredEntries_rejectsSingleEntryExceedingMaxEntryBytes() {
        val archive = createZip(
            "bomb.odt",
            mapOf("content.xml" to ByteArray(64 * 1024) { 'A'.code.toByte() }),
        )
        val tinyLimits = ZipReadLimits(maxEntries = 10, maxEntryBytes = 4 * 1024, maxTotalBytes = 16 * 1024)
        try {
            BoundedZipReader.readFilteredEntries(archive, tinyLimits) { it == "content.xml" }
            fail("Expected ZipLimitExceededException for oversized entry")
        } catch (expected: ZipLimitExceededException) {
            assertTrue(expected.message.orEmpty().contains("content.xml"))
        }
    }

    @Test
    fun readAllOrderedEntries_rejectsCumulativeTotalBytesExceedingCap() {
        val archive = createZip(
            "multi_bomb.odt",
            mapOf(
                "a.xml" to ByteArray(3 * 1024) { 1 },
                "b.xml" to ByteArray(3 * 1024) { 2 },
                "c.xml" to ByteArray(3 * 1024) { 3 },
            ),
        )
        val limits = ZipReadLimits(maxEntries = 10, maxEntryBytes = 4 * 1024, maxTotalBytes = 7 * 1024)
        try {
            BoundedZipReader.readAllOrderedEntries(archive, limits)
            fail("Expected ZipLimitExceededException when cumulative bytes exceed cap")
        } catch (_: ZipLimitExceededException) {
            // Expected
        }
    }

    @Test
    fun listEntryNames_rejectsArchiveExceedingMaxEntries() {
        val entries = (1..25).associate { "entry_$it.xml" to "<x/>".toByteArray() }
        val archive = createZip("many_entries.odt", entries)
        try {
            BoundedZipReader.listEntryNames(archive, maxEntries = 20)
            fail("Expected ZipLimitExceededException for excessive entry count")
        } catch (_: ZipLimitExceededException) {
            // Expected
        }
    }

    @Test
    fun readFilteredEntries_skipsOversizedUnmatchedMediaWithoutDecompressingIt() {
        val archive = createZip(
            "large_media.odp",
            mapOf(
                "META-INF/manifest.xml" to "<manifest:manifest/>".toByteArray(),
                "Pictures/huge_video.bin" to ByteArray(128 * 1024) { 0x5A },
            ),
        )
        // Limit is much smaller than huge_video.bin, proving unmatched entries are never decompressed
        val strictLimits = ZipReadLimits(maxEntries = 10, maxEntryBytes = 2 * 1024, maxTotalBytes = 4 * 1024)
        val read = BoundedZipReader.readFilteredEntries(archive, strictLimits) { it == "META-INF/manifest.xml" }
        assertEquals(setOf("META-INF/manifest.xml"), read.keys)
        assertFalse("Pictures/huge_video.bin" in read)
    }

    private fun createZip(fileName: String, entries: Map<String, ByteArray>): File {
        val file = tempFolder.newFile(fileName)
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
