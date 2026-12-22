package com.libreproject.core.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnoDialogPolicyTest {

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
            assertTrue(command.command, UnoDialogPolicy.opensUnbundledDialog(command))
            assertTrue(command.command, UnoDialogPolicy.opensUnbundledDialog(command, args))
        }
    }

    @Test
    fun argumentDependentCommands_runOnlyWithTheirArguments() {
        assertTrue(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.INSERT_TABLE))
        assertFalse(
            UnoDialogPolicy.opensUnbundledDialog(
                UnoCommand.INSERT_TABLE,
                mapOf("Columns" to UnoArgValue.Int32(2), "Rows" to UnoArgValue.Int32(2)),
            ),
        )
        assertTrue(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.INSERT_SYMBOL))
        assertFalse(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.INSERT_SYMBOL, mapOf("Symbols" to UnoArgValue.Str("§"))))
        assertTrue(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.CALC_PROTECT_SHEET))
        assertFalse(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.CALC_PROTECT_SHEET, mapOf("Protect" to UnoArgValue.Bool(true))))
        assertTrue(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.DRAW_INSERT_LAYER))
        assertFalse(
            UnoDialogPolicy.opensUnbundledDialog(
                UnoCommand.DRAW_INSERT_LAYER,
                mapOf(
                    "LayerName" to UnoArgValue.Str("Notes"),
                    "IsVisible" to UnoArgValue.Bool(true),
                    "IsLocked" to UnoArgValue.Bool(false),
                    "IsPrintable" to UnoArgValue.Bool(true),
                ),
            ),
        )
        assertTrue(UnoDialogPolicy.opensUnbundledDialog(UnoCommand.DRAW_MODIFY_LAYER))
        assertFalse(
            UnoDialogPolicy.opensUnbundledDialog(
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
            assertFalse(command.command, UnoDialogPolicy.opensUnbundledDialog(command))
        }
        // Both policy sets are disjoint: a command is either always-dialog or argument-dependent.
        assertTrue(UnoDialogPolicy.ALWAYS_DIALOG.intersect(UnoDialogPolicy.DIALOG_WITHOUT_ARGS).isEmpty())
    }
}
