package com.libreproject.core.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppDiagnosticsLogTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun record_rotatesAtBound_andSanitizesPathsAndUris() {
        val dir = tempFolder.newFolder("diag")
        AppDiagnosticsLog.init(dir)

        AppDiagnosticsLog.record(
            "SAVE",
            "failed on content://provider/secret/Budget2026.xlsx and /data/user/0/app/files/secret.odt and https://cloud.example.com/dav/pw",
        )
        val exported = AppDiagnosticsLog.exportText(listOf("appVersion=1.0.0"))
        assertTrue(exported.contains("appVersion=1.0.0"))
        assertTrue(exported.contains("[SAVE]"))
        assertFalse(exported.contains("Budget2026"))
        assertFalse(exported.contains("secret.odt"))
        assertFalse(exported.contains("cloud.example.com"))

        // Exceed 128 KiB to verify ring rotation caps storage cleanly.
        val payload = "x".repeat(200)
        repeat(800) { idx ->
            AppDiagnosticsLog.record("ENGINE", "event=$idx $payload")
        }
        val current = File(dir, AppDiagnosticsLog.LOG_FILE_NAME)
        val archive = File(dir, AppDiagnosticsLog.ARCHIVE_FILE_NAME)
        assertTrue(current.isFile)
        assertTrue(archive.isFile)
        assertTrue("Current log must stay under 140 KiB", current.length() <= 140L * 1024L)
        assertTrue("Archive log must stay under 140 KiB", archive.length() <= 140L * 1024L)
    }
}
