package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFormatTest {

    @Test
    fun suggestedFileName_replacesLastExtensionAndHandlesEdgeCases() {
        assertEquals("Q4.final.pdf", ExportFormat.PDF.suggestedFileName("Q4.final.odt"))
        assertEquals("report.docx", ExportFormat.DOCX.suggestedFileName("report.odt"))
        assertEquals("slides.ppt", ExportFormat.PPT.suggestedFileName("slides.odp"))
        assertEquals("Untitled.odt", ExportFormat.ODT.suggestedFileName("Untitled"))
        assertEquals("document.pdf", ExportFormat.PDF.suggestedFileName("   "))
    }

    @Test
    fun supportedFor_coversFullMsOfficeOdfLegacyAndExportFormatsPerFamily() {
        assertEquals(
            listOf(
                ExportFormat.DOCX,
                ExportFormat.ODT,
                ExportFormat.DOC,
                ExportFormat.RTF,
                ExportFormat.TXT,
                ExportFormat.HTML,
                ExportFormat.EPUB,
                ExportFormat.MD,
                ExportFormat.PDF,
            ),
            ExportFormat.supportedFor(DocumentFamily.WRITER),
        )
        assertEquals(
            listOf(
                ExportFormat.XLSX,
                ExportFormat.ODS,
                ExportFormat.XLS,
                ExportFormat.CSV,
                ExportFormat.HTML,
                ExportFormat.PDF,
            ),
            ExportFormat.supportedFor(DocumentFamily.CALC),
        )
        assertEquals(
            listOf(ExportFormat.PPTX, ExportFormat.ODP, ExportFormat.PPT, ExportFormat.PDF),
            ExportFormat.supportedFor(DocumentFamily.IMPRESS),
        )
        assertEquals(
            listOf(ExportFormat.ODG, ExportFormat.SVG, ExportFormat.PNG, ExportFormat.PDF),
            ExportFormat.supportedFor(DocumentFamily.DRAW),
        )
        assertEquals(listOf(ExportFormat.ODF, ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.MATH))
        assertEquals(listOf(ExportFormat.PDF), ExportFormat.supportedFor(DocumentFamily.BASE))
    }

    @Test
    fun saveAsAndExportLists_partitionEditableAndReadOnlyFormats() {
        assertEquals(
            listOf(ExportFormat.DOCX, ExportFormat.ODT, ExportFormat.DOC, ExportFormat.RTF, ExportFormat.TXT),
            ExportFormat.saveAsFormatsFor(DocumentFamily.WRITER),
        )
        assertEquals(
            listOf(ExportFormat.HTML, ExportFormat.EPUB, ExportFormat.MD, ExportFormat.PDF),
            ExportFormat.exportOnlyFormatsFor(DocumentFamily.WRITER),
        )
        assertEquals(
            listOf(ExportFormat.PPTX, ExportFormat.ODP, ExportFormat.PPT),
            ExportFormat.saveAsFormatsFor(DocumentFamily.IMPRESS),
        )
        assertTrue(ExportFormat.DOCX.isEditableDocument)
        assertTrue(ExportFormat.XLSX.isEditableDocument)
        assertTrue(ExportFormat.PPTX.isEditableDocument)
        assertTrue(ExportFormat.PPT.isEditableDocument)
        assertTrue(ExportFormat.DOCX.preservesFullDocument)
        assertTrue(ExportFormat.XLSX.preservesFullDocument)
        assertFalse(ExportFormat.TXT.preservesFullDocument)
        assertFalse(ExportFormat.CSV.preservesFullDocument)
        assertFalse(ExportFormat.PDF.isEditableDocument)
        assertFalse(ExportFormat.PNG.isEditableDocument)
    }

    @Test
    fun defaultCreateAndEditableCopy_honorUserPreferenceAndPreserveOriginalFormat() {
        assertEquals(
            ExportFormat.DOCX,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.WRITER, DocumentFormatPreference.OFFICE_OPEN_XML),
        )
        assertEquals(
            ExportFormat.XLSX,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.CALC, DocumentFormatPreference.OFFICE_OPEN_XML),
        )
        assertEquals(
            ExportFormat.PPTX,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.IMPRESS, DocumentFormatPreference.OFFICE_OPEN_XML),
        )
        assertEquals(
            ExportFormat.ODT,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.WRITER, DocumentFormatPreference.OPEN_DOCUMENT),
        )
        assertEquals(
            ExportFormat.ODS,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.CALC, DocumentFormatPreference.OPEN_DOCUMENT),
        )
        assertEquals(
            ExportFormat.ODP,
            ExportFormat.defaultCreateFormatFor(DocumentFamily.IMPRESS, DocumentFormatPreference.OPEN_DOCUMENT),
        )

        // Editable copy preserves the source format instead of forcing ODF.
        assertEquals(ExportFormat.XLSX, ExportFormat.editableCopyFor(DocumentFamily.CALC, "Budget.xlsx"))
        assertEquals(ExportFormat.PPT, ExportFormat.editableCopyFor(DocumentFamily.IMPRESS, "Deck.ppt"))
        assertEquals(ExportFormat.ODT, ExportFormat.editableCopyFor(DocumentFamily.WRITER, "Spec.odt"))
        // Non-editable or extensionless source falls back to the preference default.
        assertEquals(ExportFormat.DOCX, ExportFormat.editableCopyFor(DocumentFamily.WRITER, "Untitled"))
        assertEquals(ExportFormat.ODG, ExportFormat.editableCopyFor(DocumentFamily.DRAW, "Diagram.pdf"))

        assertEquals(ExportFormat.XLS, ExportFormat.fromExtension(".XLS"))
        assertNull(ExportFormat.fromExtension("unknown"))
    }
}
