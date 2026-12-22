package com.libreproject.core.model

import com.libreproject.core.model.testing.UnoContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

class UnoContractTest {

    /** Every `UnoCommand` constant: the value class compiles each one to a static string field. */
    private val constants: Map<String, UnoCommand> = UnoCommand::class.java.declaredFields
        .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
        .associate { field ->
            field.isAccessible = true
            field.name to UnoCommand(field.get(null) as String)
        }

    @Test
    fun everyCommandConstantExistsInTheEngine() {
        assertTrue("constants not found by reflection", constants.size > 100)
        val unknown = constants.filterValues { it !in NOT_IN_THE_TABLE && !UnoContract.runsSomewhere(it) }
        assertEquals(emptyMap<String, UnoCommand>(), unknown)
    }

    /** A misspelled row would silently leave the real command with the default rule. */
    @Test
    fun everyCommandWithARuleExistsInTheEngine() {
        val unknown = UnoCommandPolicy.RULES.keys.map(::UnoCommand)
            .filter { it !in NOT_IN_THE_TABLE && !UnoContract.runsSomewhere(it) }
        assertEquals(emptyList<UnoCommand>(), unknown)
    }

    @Test
    fun commentCommandsRunInTheirOwnApplication() {
        DocumentFamily.entries.forEach { family ->
            val commands = CommentCommandSet.forFamily(family)
            listOfNotNull(commands.reply, commands.resolve, commands.delete).forEach { command ->
                assertNull(UnoContract.violation(family, command, mapOf("Id" to UnoArgValue.Str("1"))))
            }
        }
    }

    @Test
    fun violationsNameTheWrongApplicationArgumentAndType() {
        assertNull(
            UnoContract.violation(
                DocumentFamily.CALC,
                UnoCommand.CALC_ROW_HEIGHT,
                mapOf("RowHeight" to UnoArgValue.Int32(500), "Row" to UnoArgValue.Int32(1)),
            ),
        )
        assertNotNull(UnoContract.violation(DocumentFamily.WRITER, UnoCommand.CALC_ROW_HEIGHT))
        assertNotNull(
            UnoContract.violation(DocumentFamily.CALC, UnoCommand.CALC_ROW_HEIGHT, mapOf("Height" to UnoArgValue.Int32(500))),
        )
        assertNotNull(
            UnoContract.violation(DocumentFamily.CALC, UnoCommand.CALC_ROW_HEIGHT, mapOf("RowHeight" to UnoArgValue.Str("500"))),
        )
    }

    private companion object {
        val NOT_IN_THE_TABLE = setOf(
            // A state the engine reports; never sent.
            UnoCommand.MODIFIED_STATUS,
            UnoCommand.STATE_TABLE_CELL,
            // Run by the chart's own controller, not by an application shell; never sent (UnoCommandPolicy).
            UnoCommand.CHART_DIAGRAM_TYPE,
            UnoCommand.CHART_DATA_RANGES,
            UnoCommand.CHART_FORMAT_AREA,
        )
    }
}
