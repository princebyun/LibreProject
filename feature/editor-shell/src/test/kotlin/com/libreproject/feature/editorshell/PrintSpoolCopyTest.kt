package com.libreproject.feature.editorshell

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class PrintSpoolCopyTest {

    @Test
    fun copyForPrint_copiesEverythingOrStopsWhenThePrintIsCancelled() {
        val pdf = ByteArray(300_000) { (it % 251).toByte() }
        val out = ByteArrayOutputStream()
        assertTrue(LibrePdfPrintDocumentAdapter.copyForPrint(ByteArrayInputStream(pdf), out) { false })
        assertArrayEquals(pdf, out.toByteArray())

        // Cancelled after the first chunk: stops and reports it, without copying the rest.
        var checks = 0
        val partial = ByteArrayOutputStream()
        assertFalse(LibrePdfPrintDocumentAdapter.copyForPrint(ByteArrayInputStream(pdf), partial) { checks++ >= 1 })
        assertTrue(partial.size() in 1 until pdf.size)
    }
}
