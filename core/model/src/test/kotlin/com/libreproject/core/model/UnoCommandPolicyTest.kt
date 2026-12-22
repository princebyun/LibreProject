package com.libreproject.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnoCommandPolicyTest {

    @Test
    fun alwaysDialogCommands_areBlockedEvenWithArguments() {
        val args = mapOf("Any" to UnoArgValue.Str("x"))
        listOf(
            UnoCommand.FONT_DIALOG,
            UnoCommand.PARAGRAPH_DIALOG,
            UnoCommand.HYPERLINK_DIALOG,
            UnoCommand.CALC_FORMAT_CELL_DIALOG,
            UnoCommand.IMPRESS_SLIDE_TRANSITION,
            UnoCommand.DRAW_DELETE_LAYER,
            UnoCommand.SIGNATURE_DIALOG,
            UnoCommand.RUN_MACRO,
        ).forEach { command ->
            assertTrue(command.command, UnoCommandPolicy.opensUnbundledDialog(command))
            assertTrue(command.command, UnoCommandPolicy.opensUnbundledDialog(command, args))
        }
    }

    @Test
    fun argumentDependentCommands_runOnlyWithTheirArguments() {
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.INSERT_TABLE))
        assertFalse(
            UnoCommandPolicy.opensUnbundledDialog(
                UnoCommand.INSERT_TABLE,
                mapOf("Columns" to UnoArgValue.Int32(2), "Rows" to UnoArgValue.Int32(2)),
            ),
        )
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.INSERT_SYMBOL))
        assertFalse(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.INSERT_SYMBOL, mapOf("Symbols" to UnoArgValue.Str("§"))))
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.CALC_PROTECT_SHEET))
        // Protecting asks for a new password even with the argument; only lifting it runs directly.
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.CALC_PROTECT_SHEET, mapOf("Protect" to UnoArgValue.Bool(true))))
        assertFalse(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.CALC_PROTECT_SHEET, mapOf("Protect" to UnoArgValue.Bool(false))))
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.DRAW_INSERT_LAYER))
        assertFalse(
            UnoCommandPolicy.opensUnbundledDialog(
                UnoCommand.DRAW_INSERT_LAYER,
                mapOf(
                    "LayerName" to UnoArgValue.Str("Notes"),
                    "IsVisible" to UnoArgValue.Bool(true),
                    "IsLocked" to UnoArgValue.Bool(false),
                    "IsPrintable" to UnoArgValue.Bool(true),
                ),
            ),
        )
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.DRAW_MODIFY_LAYER))
        assertFalse(
            UnoCommandPolicy.opensUnbundledDialog(
                UnoCommand.DRAW_MODIFY_LAYER,
                mapOf(
                    "LayerName" to UnoArgValue.Str("layout"),
                    "IsVisible" to UnoArgValue.Bool(false),
                    "IsLocked" to UnoArgValue.Bool(false),
                    "IsPrintable" to UnoArgValue.Bool(true),
                ),
            ),
        )
    }

    @Test
    fun directCommands_areNeverBlocked() {
        listOf(
            UnoCommand.BOLD,
            UnoCommand.UNDO,
            UnoCommand.SET_HYPERLINK,
            UnoCommand.INSERT_PAGE_FIELD,
            UnoCommand.INSERT_OBJECT_CHART,
            UnoCommand.CALC_SORT_ASCENDING,
        ).forEach { command ->
            assertFalse(command.command, UnoCommandPolicy.opensUnbundledDialog(command))
        }
    }

    @Test
    fun readOnlyDocumentsRunOnlyCommandsThatChangeNothing() {
        val editing = UnoCommandPolicy.RULES.filterValues { it.allowedReadOnly && it.effect != UnoEffect.NONE }
        assertEquals(emptyMap<String, UnoCommandRule>(), editing)
        assertTrue(UnoCommandPolicy.ruleOf(UnoCommand.CALC_GO_TO_CELL).allowedReadOnly)
        assertFalse(UnoCommandPolicy.ruleOf(UnoCommand.UNDO).allowedReadOnly)
    }

    @Test
    fun commandsWithoutARowCountAsEdits() {
        assertEquals(UnoCommandRule(UnoEffect.EDIT, UnoDialogUse.NEVER, false), UnoCommandPolicy.ruleOf(UnoCommand.BOLD))
    }

    @Test
    fun sheetAndSlideCommandsRefreshTheParts() {
        listOf(
            UnoCommand.CALC_INSERT_SHEET,
            UnoCommand.CALC_DELETE_SHEET,
            UnoCommand.CALC_RENAME_SHEET,
            UnoCommand.CALC_MOVE_OR_COPY_SHEET,
            UnoCommand.IMPRESS_INSERT_SLIDE,
            UnoCommand.IMPRESS_DELETE_SLIDE,
            UnoCommand.IMPRESS_DUPLICATE_SLIDE,
            UnoCommand.IMPRESS_RENAME_SLIDE,
        ).forEach { assertEquals(it.command, UnoEffect.EDIT_PARTS, UnoCommandPolicy.ruleOf(it).effect) }
    }

    @Test
    fun goingToAHeadingWorksInReadOnlyDocumentsAndChangesNothing() {
        listOf(UnoCommand.JUMP_TO_MARK, UnoCommand.EXECUTE_SEARCH, UnoCommand.ESCAPE).forEach {
            assertEquals(it.command, UnoCommandRule(UnoEffect.NONE, allowedReadOnly = true), UnoCommandPolicy.ruleOf(it))
        }
    }
}
