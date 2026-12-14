package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportFormatTest {

    @Test
    fun suggestedFileName_replacesLastExtensionAndHandlesEdgeCases() {
        assertEquals("Q4.final.pdf", ExportFormat.PDF.suggestedFileName("Q4.final.odt"))
        assertEquals("report.docx", ExportFormat.DOCX.suggestedFileName("report.odt"))
        assertEquals("Untitled.odt", ExportFormat.ODT.suggestedFileName("Untitled"))
        assertEquals("document.pdf", ExportFormat.PDF.suggestedFileName("   "))
    }

    @Test
    fun supportedFor_returnsExpectedOdfOoxmlAndPdfFormatsPerFamily() {
        assertEquals(listOf(ExportFormat.ODT, ExportFormat.DOCX, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.WRITER))
        assertEquals(listOf(ExportFormat.ODS, ExportFormat.XLSX, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.CALC))
        assertEquals(listOf(ExportFormat.ODP, ExportFormat.PPTX, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.IMPRESS))
        assertEquals(listOf(ExportFormat.ODG, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.DRAW))
        assertEquals(listOf(ExportFormat.ODF, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.MATH))
        assertEquals(ExportFormat.ODT, ExportFormat.editableCopyFor(DocumentFamily.WRITER))
        assertEquals(ExportFormat.ODS, ExportFormat.editableCopyFor(DocumentFamily.CALC))
        assertEquals(ExportFormat.ODP, ExportFormat.editableCopyFor(DocumentFamily.IMPRESS))
        assertEquals(ExportFormat.ODG, ExportFormat.editableCopyFor(DocumentFamily.DRAW))
        assertEquals(ExportFormat.ODF, ExportFormat.editableCopyFor(DocumentFamily.MATH))
    }
}
