package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class PdfExportOptionsTest {

    @Test
    fun pageRange_isBroughtIntoTheFormTheEngineReads() {
        assertEquals("", normalizePdfPageRange("  ", 10))
        assertEquals("1-3,5,8-10", normalizePdfPageRange("1-3, 5 ; 8-", 10))
        assertEquals("1-4", normalizePdfPageRange("~4", 10))
        assertEquals("2", normalizePdfPageRange("2-2", 10))
        // A spreadsheet's page count is not known before it is laid out.
        assertEquals("3-", normalizePdfPageRange("3-", null))
    }

    @Test
    fun pageRange_rejectsPagesThatDoNotExistAndAnythingElse() {
        listOf("0", "11", "5-20", "5-3", "-", "1,,2", "a", "1-2-3").forEach { input ->
            assertNull(input, normalizePdfPageRange(input, 10))
        }
    }

    @Test
    fun password_isNeverPrinted() {
        assertFalse("s3cret" in PdfExportOptions(password = "s3cret").toString())
    }

    @Test(expected = IllegalArgumentException::class)
    fun archive_allowsNoPassword() {
        PdfExportOptions(isArchive = true, password = "x")
    }
}
