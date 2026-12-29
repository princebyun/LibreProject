package com.libreproject.core.data

import android.provider.DocumentsContract
import com.libreproject.core.model.KeptCopyKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

class SafeOriginWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // region SafMetadataRules

    @Test
    fun lastModified_usesProviderColumnInsteadOfWallClock() {
        val row = SafDocumentRow(documentLastModifiedMillis = 1_700_000_000_123L)
        assertEquals(1_700_000_000_123L, SafMetadataRules.lastModifiedMillis(row))
    }

    @Test
    fun lastModified_fallsBackToMediaStoreSecondsThenZero() {
        assertEquals(
            1_700_000_000_000L,
            SafMetadataRules.lastModifiedMillis(SafDocumentRow(mediaDateModifiedSeconds = 1_700_000_000L)),
        )
        // Provider exposes no timestamp -> 0L so the conflict check is disabled rather than always tripping.
        assertEquals(0L, SafMetadataRules.lastModifiedMillis(SafDocumentRow()))
        assertEquals(0L, SafMetadataRules.lastModifiedMillis(SafDocumentRow(documentLastModifiedMillis = 0L)))
        assertEquals(0L, SafMetadataRules.lastModifiedMillis(SafDocumentRow(documentLastModifiedMillis = -1L)))
    }

    @Test
    fun isWritable_honoursDocumentFlagsAndWriteGrantFallback() {
        assertEquals(DocumentsContract.Document.FLAG_SUPPORTS_WRITE, SafMetadataRules.FLAG_SUPPORTS_WRITE)
        assertTrue(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = null)))
        assertTrue(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = null, hasWriteGrant = true)))
        assertFalse(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = null, hasWriteGrant = false)))
        assertTrue(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = SafMetadataRules.FLAG_SUPPORTS_WRITE or 0x4)))
        assertFalse(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = 0)))
        assertFalse(SafMetadataRules.isWritable(SafDocumentRow(documentFlags = 0x4 or 0x1)))
    }

    @Test
    fun write_whenTargetCannotBeOpenedForWrite_doesNotAttemptRestoreOrKeepBackup() {
        val origin = tempFolder.newFile("readonly_messenger.odt").apply { writeText("intact original") }
        val source = tempFolder.newFile("working_ro.odt").apply { writeText("edited") }
        val backupDir = tempFolder.newFolder("backups_ro")
        val keptDir = tempFolder.newFolder("kept_ro")
        var openAttempts = 0
        val deniedTarget = object : OriginWriteTarget {
            override fun openCurrentContent(): InputStream = FileInputStream(origin)
            override fun openSeekableChannel(): FileChannel? = null
            override fun openTruncatingStream(): OutputStream {
                openAttempts++
                throw SecurityException("Permission Denial: writing read-only URI")
            }
        }

        try {
            SafeOriginWriter.write(source, deniedTarget, backupDir, "readonly_messenger.odt", keptDir)
            fail("Must throw original SecurityException")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("Permission Denial"))
        }
        assertEquals("Must not retry write for restore when target never opened", 1, openAttempts)
        assertTrue("No unnecessary backup copy should be left in keptDir", keptDir.listFiles().isNullOrEmpty())
        assertTrue("Temp backup should be cleaned up", backupDir.listFiles().isNullOrEmpty())
    }

    // endregion

    // region SafeOriginWriter.write (content:// origins)

    @Test
    fun write_rwChannelOverwritesInPlaceAndTruncatesLongerOriginal() {
        val origin = tempFolder.newFile("origin.odt").apply { writeText("ORIGINAL-LONG-CONTENT-0123456789") }
        val source = tempFolder.newFile("working.odt").apply { writeText("new") }
        val backupDir = tempFolder.newFolder("backups")
        val target = FileBackedTarget(origin)

        write(source, target, backupDir)

        assertEquals("new", origin.readText())
        assertEquals(1, target.channelOpens)
        assertEquals(0, target.truncatingOpens)
        assertTrue("backup must be removed after success", backupDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun write_fallsBackToTruncatingStreamWhenRwIsUnsupported() {
        val origin = tempFolder.newFile("origin.docx").apply { writeText("old-bytes") }
        val source = tempFolder.newFile("working.docx").apply { writeText("fresh-bytes-v2") }
        val target = FileBackedTarget(origin, rwSupported = false)

        write(source, target, tempFolder.newFolder("backups"))

        assertEquals("fresh-bytes-v2", origin.readText())
        assertEquals(1, target.truncatingOpens)
    }

    @Test
    fun write_restoresBackupWhenTruncatingWriteFailsMidway() {
        val origin = tempFolder.newFile("origin.ods").apply { writeText("precious original") }
        val source = tempFolder.newFile("working.ods").apply { writeText("partially written new content") }
        val backupDir = tempFolder.newFolder("backups")
        // "wt" truncates, writes a few bytes, then the disk fills up — only on the first attempt.
        val target = FileBackedTarget(origin, rwSupported = false, failFirstTruncatingWriteAfterBytes = 4)

        try {
            write(source, target, backupDir)
            fail("write must propagate the I/O failure")
        } catch (e: IOException) {
            assertEquals("ENOSPC", e.message)
        }

        assertEquals("precious original", origin.readText())
        assertTrue(backupDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun write_restoresBackupWhenRwChannelWriteFails() {
        val origin = tempFolder.newFile("origin.odp").apply { writeText("slides original") }
        val source = tempFolder.newFile("working.odp").apply { writeText("slides new") }
        val target = FileBackedTarget(origin, corruptAndFailFirstChannel = true)

        try {
            write(source, target, tempFolder.newFolder("backups"))
            fail("write must propagate the channel failure")
        } catch (_: Throwable) {
            // expected
        }

        assertEquals("slides original", origin.readText())
    }

    @Test
    fun write_refusesEmptyWorkingCopyOverNonEmptyOriginWithoutTouchingIt() {
        val origin = tempFolder.newFile("origin.odt").apply { writeText("keep me") }
        val source = tempFolder.newFile("working.odt")
        val target = FileBackedTarget(origin)

        try {
            write(source, target, tempFolder.newFolder("backups"))
            fail("empty working copy must be rejected")
        } catch (_: IOException) {
            // expected
        }

        assertEquals("keep me", origin.readText())
        assertEquals(0, target.channelOpens + target.truncatingOpens)
    }

    @Test
    fun writeLocalFileAtomically_leavesTheDocumentAloneWithoutAWorkingCopy() {
        val folder = tempFolder.newFolder("local")
        val document = File(folder, "report.odt").apply { writeText("keep me") }
        try {
            SafeOriginWriter.writeLocalFileAtomically(File(folder, "missing.odt"), document)
            fail("missing working copy must be rejected")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("keep me", document.readText())
        assertEquals(listOf("report.odt"), folder.list().orEmpty().toList())
    }

    @Test
    fun write_rejectsMissingWorkingCopyBeforeOpeningOrigin() {
        val origin = tempFolder.newFile("origin.odt").apply { writeText("keep me") }
        val target = FileBackedTarget(origin)

        try {
            write(File(tempFolder.root, "missing.odt"), target, tempFolder.newFolder("backups"))
            fail("missing working copy must be rejected")
        } catch (_: IOException) {
            // expected
        }

        assertEquals("keep me", origin.readText())
        assertEquals(0, target.contentOpens)
    }

    @Test
    fun write_targetWithoutExistingContentIsWrittenWithoutBackup() {
        val origin = File(tempFolder.root, "created_by_saf.odt")
        val source = tempFolder.newFile("working.odt").apply { writeText("first save") }
        val backupDir = tempFolder.newFolder("backups")

        write(source, FileBackedTarget(origin), backupDir)

        assertEquals("first save", origin.readText())
        assertTrue(backupDir.listFiles().isNullOrEmpty())
    }

    // endregion

    // region SafeOriginWriter.writeLocalFileAtomically (file:// origins)

    @Test
    fun writeLocalFileAtomically_replacesContentAndLeavesNoTempFiles() {
        val dir = tempFolder.newFolder("local")
        val target = File(dir, "report.odt").apply { writeText("old version with more bytes") }
        val source = tempFolder.newFile("working.odt").apply { writeText("v2") }

        SafeOriginWriter.writeLocalFileAtomically(source, target)

        assertEquals("v2", target.readText())
        assertEquals(listOf("report.odt"), dir.list()!!.toList())
    }

    @Test
    fun writeLocalFileAtomically_createsMissingTargetAndRejectsEmptyOverwrite() {
        val dir = tempFolder.newFolder("local_new")
        val target = File(dir, "nested/new.odt")
        val source = tempFolder.newFile("working.odt").apply { writeText("created") }

        SafeOriginWriter.writeLocalFileAtomically(source, target)
        assertEquals("created", target.readText())

        val empty = tempFolder.newFile("empty.odt")
        try {
            SafeOriginWriter.writeLocalFileAtomically(empty, target)
            fail("empty working copy must not clobber a non-empty document")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("created", target.readText())
    }

    // endregion

    @Test
    fun write_keepsTheBackupWhenRestoringTheOriginFailsToo() {
        val origin = tempFolder.newFile("fragile.odt").apply { writeText("PREVIOUS-ORIGIN-CONTENT") }
        val source = tempFolder.newFile("working_fragile.odt").apply { writeText("new content that will not fit") }
        val backupDir = tempFolder.newFolder("backups_fragile")
        // Every write (the save and then the restore) dies after 4 bytes, leaving the origin damaged.
        val target = AlwaysFailingTarget(origin, failAfterBytes = 4)

        try {
            write(source, target, backupDir)
            fail("write must fail")
        } catch (e: OriginRestoreFailedException) {
            val backup = File(e.backupPath)
            assertTrue("backup must survive a failed restore", backup.isFile)
            assertEquals("PREVIOUS-ORIGIN-CONTENT", backup.readText())
            assertTrue(backupDir.list()!!.isEmpty())
            val kept = KeptCopyFiles.describe(backup)!!
            assertEquals(KeptCopyKind.PREVIOUS_ORIGINAL, kept.kind)
            assertEquals("fragile.odt", kept.originalName)
            assertEquals("ENOSPC", e.cause?.message)
            assertEquals(1, e.suppressed.size)
        }
        assertEquals(2, target.truncatingOpens)
    }

    private fun write(source: File, target: OriginWriteTarget, backupDir: File) =
        SafeOriginWriter.write(source, target, backupDir, "fragile.odt", File(backupDir.parentFile, "kept"))

    /** A provider without `"rw"` whose truncating writes always fail after [failAfterBytes] bytes. */
    private class AlwaysFailingTarget(private val file: File, private val failAfterBytes: Int) : OriginWriteTarget {
        var truncatingOpens = 0

        override fun openCurrentContent(): InputStream? = if (file.exists()) FileInputStream(file) else null

        override fun openSeekableChannel(): FileChannel? = null

        override fun openTruncatingStream(): OutputStream {
            truncatingOpens++
            val stream = FileOutputStream(file, false)
            return object : OutputStream() {
                private var written = 0
                override fun write(b: Int) {
                    if (written >= failAfterBytes) throw IOException("ENOSPC")
                    stream.write(b)
                    written++
                }

                override fun close() = stream.close()
            }
        }
    }

    /**
     * Simulates a SAF document backed by [file]: `"rw"` maps to a [RandomAccessFile] channel and
     * `"wt"` to a truncating [FileOutputStream], with switches for unsupported modes and I/O faults.
     */
    private class FileBackedTarget(
        private val file: File,
        private val rwSupported: Boolean = true,
        private val failFirstTruncatingWriteAfterBytes: Int? = null,
        private val corruptAndFailFirstChannel: Boolean = false,
    ) : OriginWriteTarget {
        var contentOpens = 0
        var channelOpens = 0
        var truncatingOpens = 0

        override fun openCurrentContent(): InputStream? {
            contentOpens++
            return if (file.exists()) FileInputStream(file) else null
        }

        override fun openSeekableChannel(): FileChannel? {
            if (!rwSupported) throw java.io.FileNotFoundException("Unsupported mode: rw")
            channelOpens++
            if (corruptAndFailFirstChannel && channelOpens == 1) {
                // Damage the origin, then hand out a read-only channel so the write itself fails.
                RandomAccessFile(file, "rw").use { it.setLength(3) }
                return FileInputStream(file).channel
            }
            return RandomAccessFile(file, "rw").channel
        }

        override fun openTruncatingStream(): OutputStream {
            truncatingOpens++
            val stream = FileOutputStream(file, false)
            val failAfter = failFirstTruncatingWriteAfterBytes
            if (failAfter == null || truncatingOpens > 1) return stream
            return object : OutputStream() {
                private var written = 0
                override fun write(b: Int) {
                    if (written >= failAfter) throw IOException("ENOSPC")
                    stream.write(b)
                    written++
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    for (i in off until off + len) write(b[i].toInt())
                }

                override fun close() = stream.close()
            }
        }
    }
}
