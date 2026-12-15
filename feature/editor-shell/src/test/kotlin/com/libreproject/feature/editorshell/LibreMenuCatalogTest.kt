package com.libreproject.feature.editorshell

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.UnoCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibreMenuCatalogTest {

    @Test
    fun sectionsFor_exposesCoreLibreOfficeMenusAndDomainSpecificSectionPerFamily() {
        val writerSections = LibreMenuCatalog.sectionsFor(DocumentFamily.WRITER)
        assertEquals(
            listOf(
                LibreMenuCategory.FILE,
                LibreMenuCategory.EDIT,
                LibreMenuCategory.VIEW,
                LibreMenuCategory.INSERT,
                LibreMenuCategory.FORMAT,
                LibreMenuCategory.DOMAIN,
                LibreMenuCategory.TOOLS,
            ),
            writerSections.map { it.category },
        )
        assertEquals(R.string.editor_menu_table, writerSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)

        val calcSections = LibreMenuCatalog.sectionsFor(DocumentFamily.CALC)
        assertEquals(R.string.editor_menu_data, calcSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)
        assertTrue(
            calcSections.flatMap { it.items }.any {
                it.action == LibreMenuAction.Uno(UnoCommand.CALC_FORMAT_CELL_DIALOG)
            },
        )

        val impressSections = LibreMenuCatalog.sectionsFor(DocumentFamily.IMPRESS)
        assertEquals(R.string.editor_menu_slide, impressSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)
        assertTrue(impressSections.flatMap { it.items }.any { it.action == LibreMenuAction.StartSlideshow })

        val drawSections = LibreMenuCatalog.sectionsFor(DocumentFamily.DRAW)
        assertEquals(R.string.editor_menu_shape, drawSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)

        val mathSections = LibreMenuCatalog.sectionsFor(DocumentFamily.MATH)
        assertFalse(mathSections.any { it.category == LibreMenuCategory.DOMAIN })
    }

    @Test
    fun fileSection_exposesSaveAsAndPdfExportForReadOnlyDocumentsWhileGatingSave() {
        val fileItems = LibreMenuCatalog.sectionsFor(DocumentFamily.WRITER)
            .first { it.category == LibreMenuCategory.FILE }
            .items
        val saveItem = fileItems.first { it.action == LibreMenuAction.Save }
        val saveAsItem = fileItems.first { it.action == LibreMenuAction.OpenSaveAsSheet }
        val pdfItem = fileItems.first { it.action == LibreMenuAction.QuickExport(ExportFormat.PDF) }

        assertTrue(saveItem.requiresWritable)
        assertFalse(saveAsItem.requiresWritable)
        assertFalse(pdfItem.requiresWritable)
    }

    @Test
    fun exportFormatLabelRes_coversEveryExportFormatWithoutThrowing() {
        for (format in ExportFormat.entries) {
            assertTrue("Expected valid string res for $format", exportFormatLabelRes(format) != 0)
        }
    }
}
