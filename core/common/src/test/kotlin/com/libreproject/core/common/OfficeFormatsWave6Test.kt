package com.libreproject.core.common

import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class OfficeFormatsWave6Test {

    @Test
    fun macroAndTemplateOfficeExtensionsResolveCorrectFamilyAndMime() {
        assertEquals(DocumentFamily.CALC, TwipConverter.inferDocumentFamily("Budget.xlsm", ""))
        assertEquals(DocumentFamily.CALC, TwipConverter.inferDocumentFamily("Report.xlsb", ""))
        assertEquals(DocumentFamily.WRITER, TwipConverter.inferDocumentFamily("Contract.docm", ""))
        assertEquals(DocumentFamily.IMPRESS, TwipConverter.inferDocumentFamily("Deck.pptm", ""))
        assertEquals(DocumentFamily.IMPRESS, TwipConverter.inferDocumentFamily("Show.ppsx", ""))
        assertEquals(DocumentFamily.IMPRESS, TwipConverter.inferDocumentFamily("Show.ppsm", ""))
        assertEquals(DocumentFamily.IMPRESS, TwipConverter.inferDocumentFamily("Master.potx", ""))
        assertEquals(DocumentFamily.WRITER, TwipConverter.inferDocumentFamily("Letter.dotx", ""))
        assertEquals(DocumentFamily.CALC, TwipConverter.inferDocumentFamily("Template.xltx", ""))

        assertEquals(
            "application/vnd.ms-excel.sheet.macroEnabled.12",
            OfficeFormats.mimeTypeForExtension("xlsm"),
        )
        assertEquals(
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            OfficeFormats.mimeTypeForExtension("ppsx"),
        )
        assertEquals(
            "xlsm",
            OfficeFormats.extensionForMimeType("application/vnd.ms-excel.sheet.macroEnabled.12"),
        )
    }

    @Test
    fun sanitizeDocumentBaseNameNormalizesHangulNfcAndStripsUnsafeCharacters() {
        val decomposedHangul = Normalizer.normalize("보고서/최종:v1*?.docx", Normalizer.Form.NFD)
        val sanitized = OfficeFormats.sanitizeDocumentBaseName(decomposedHangul, fallback = "document")
        assertTrue(Normalizer.isNormalized(sanitized, Normalizer.Form.NFC))
        assertEquals("보고서_최종_v1_", sanitized)

        // Unknown dotted suffix is kept while known Office extension is stripped
        assertEquals("2026.04.보고서", OfficeFormats.stripKnownOfficeExtension("2026.04.보고서.odt"))
        assertEquals("2026.04.report", OfficeFormats.stripKnownOfficeExtension("2026.04.report"))
        assertEquals("fallback", OfficeFormats.sanitizeDocumentBaseName("   ...   ", fallback = "fallback"))
    }

    @Test
    fun safeLeafNameRejectsPathTraversalAndControlChars() {
        assertNull(OfficeFormats.safeLeafName(".."))
        assertNull(OfficeFormats.safeLeafName("."))
        assertEquals("secret.odt", OfficeFormats.safeLeafName("../../secret.odt"))
        val clean = OfficeFormats.safeLeafName("dir/file\u0000name.docx")
        assertNotNull(clean)
        assertTrue('\u0000' !in clean!!)
    }
}
