package com.libreproject.feature.suite.calc

import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.UnoCommandPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CalcSortCommandsTest {

    @Test
    fun args_countColumnsFromTheSheetsFirstOne() {
        val columns = CalcSortCommands.selectedColumns("C3:AB20")
        assertEquals(2..27, columns)
        val args = CalcSortCommands.args(
            listOf(CalcSortKey("d"), CalcSortKey(), CalcSortKey("AA", ascending = false)),
            hasHeader = true,
            columns = columns,
        )
        assertEquals(
            mapOf(
                "ByRows" to UnoArgValue.Bool(true),
                "HasHeader" to UnoArgValue.Bool(true),
                "Col1" to UnoArgValue.Int32(4),
                "Ascending1" to UnoArgValue.Bool(true),
                "Col2" to UnoArgValue.Int32(27),
                "Ascending2" to UnoArgValue.Bool(false),
            ),
            args,
        )
        assertFalse(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.CALC_DATA_SORT, args!!))
        assertTrue(UnoCommandPolicy.opensUnbundledDialog(UnoCommand.CALC_DATA_SORT))
    }

    @Test
    fun args_refuseColumnsTheEngineCannotSortBy() {
        fun args(vararg columns: String, within: IntRange? = null) =
            CalcSortCommands.args(columns.map { CalcSortKey(it) }, hasHeader = null, columns = within)
        assertNull(args("", ""))
        assertNull(args("A", "a"))
        assertNull(args("XFE"))
        assertNull(args("1"))
        assertNull(args("E", within = 1..3))
        assertEquals(setOf("ByRows", "Col1", "Ascending1"), args("XFD")!!.keys)
    }

    @Test
    fun aSingleCell_leavesFindingTheTableToTheEngine() {
        assertNull(CalcSortCommands.selectedColumns("B4"))
        assertEquals("B", CalcSortCommands.firstColumn("B4"))
        assertEquals("", CalcSortCommands.firstColumn("매출"))
    }
}
