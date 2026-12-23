package com.libreproject.feature.editorshell

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.SlideViewMode
import com.libreproject.core.model.ExportFormat
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.UnoCommandPolicy
import com.libreproject.core.model.testing.UnoContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibreMenuCatalogTest {

    @Test
    fun shortcutHelp_isOfferedInEveryDocumentAlsoReadOnly() {
        for (family in DocumentFamily.entries) {
            val item = LibreMenuCatalog.sectionsFor(family).flatMap { it.items }
                .single { it.action == LibreMenuAction.OpenShortcutHelp }
            assertFalse("$family", item.requiresWritable)
        }
    }

    @Test
    fun readingView_isOfferedInWriterAlsoReadOnly() {
        for (family in DocumentFamily.entries) {
            val items = LibreMenuCatalog.sectionsFor(family).flatMap { it.items }
                .filter { it.action == LibreMenuAction.OpenReadingView }
            assertEquals("$family", if (family == DocumentFamily.WRITER) 1 else 0, items.size)
            assertFalse("$family", items.any { it.requiresWritable })
        }
    }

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
            ),
            writerSections.map { it.category },
        )
        assertEquals(R.string.editor_menu_table, writerSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)

        val calcSections = LibreMenuCatalog.sectionsFor(DocumentFamily.CALC)
        assertEquals(R.string.editor_menu_data, calcSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)
        assertEquals(
            listOf(LibreMenuAction.UnprotectCurrentSheet),
            calcSections.first { it.category == LibreMenuCategory.TOOLS }.items.map { it.action },
        )

        val impressSections = LibreMenuCatalog.sectionsFor(DocumentFamily.IMPRESS)
        assertEquals(R.string.editor_menu_slide, impressSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)
        assertTrue(impressSections.flatMap { it.items }.any { it.action == LibreMenuAction.StartSlideshow })
        assertEquals(
            SlideViewMode.entries,
            impressSections.flatMap { it.items }.mapNotNull { (it.action as? LibreMenuAction.SlideView)?.mode },
        )

        val drawSections = LibreMenuCatalog.sectionsFor(DocumentFamily.DRAW)
        assertEquals(R.string.editor_menu_shape, drawSections.first { it.category == LibreMenuCategory.DOMAIN }.titleRes)

        val mathSections = LibreMenuCatalog.sectionsFor(DocumentFamily.MATH)
        assertFalse(mathSections.any { it.category == LibreMenuCategory.DOMAIN })
        // The formula is edited in its panel: an edit command would have nothing to act on.
        assertFalse(mathSections.any { it.category == LibreMenuCategory.EDIT })
    }

    @Test
    fun noMenuItemSendsADialogTheBundledEngineCannotBuild() {
        DocumentFamily.entries.forEach { family ->
            val sections = LibreMenuCatalog.sectionsFor(family)
            assertTrue("$family has an empty section", sections.none { it.items.isEmpty() })
            val blocked = sections.flatMap { it.items }
                .mapNotNull { it.action as? LibreMenuAction.Uno }
                .filter { UnoCommandPolicy.opensUnbundledDialog(it.command, it.args) }
            assertTrue("$family menu still sends $blocked", blocked.isEmpty())
        }
        val writerActions = LibreMenuCatalog.sectionsFor(DocumentFamily.WRITER).flatMap { it.items }.map { it.action }
        assertTrue(LibreMenuAction.OpenInsertTableDialog in writerActions)
        assertTrue(LibreMenuAction.OpenHyperlinkDialog in writerActions)
        assertTrue(LibreMenuAction.OpenSpecialCharacterDialog in writerActions)
        assertTrue(LibreMenuAction.OpenBookmarkDialog in writerActions)
    }

    @Test
    fun everyMenuCommandRunsInTheApplicationThatShowsIt() {
        val violations = (DocumentFamily.entries - DocumentFamily.BASE).flatMap { family ->
            LibreMenuCatalog.sectionsFor(family).flatMap { it.items }
                .mapNotNull { it.action as? LibreMenuAction.Uno }
                .mapNotNull { UnoContract.violation(family, it.command, it.args) }
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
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
    fun fileSection_offersTemplatesOnlyWhereTheEngineWritesThem() {
        val offering = DocumentFamily.entries.filter { family ->
            LibreMenuCatalog.sectionsFor(family).flatMap { it.items }
                .any { it.action == LibreMenuAction.OpenSaveAsTemplateDialog && !it.requiresWritable }
        }
        assertEquals(listOf(DocumentFamily.WRITER, DocumentFamily.CALC, DocumentFamily.IMPRESS), offering)
    }

    @Test
    fun exportFormatLabelRes_coversEveryExportFormatWithoutThrowing() {
        for (format in ExportFormat.entries) {
            assertTrue("Expected valid string res for $format", exportFormatLabelRes(format) != 0)
        }
    }
}
