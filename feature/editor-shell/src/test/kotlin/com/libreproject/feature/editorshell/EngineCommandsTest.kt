package com.libreproject.feature.editorshell

import com.libreproject.core.model.CalcHeaderAxis
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentHeading
import com.libreproject.core.model.DrawLayer
import com.libreproject.core.model.Twip
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommandPolicy
import com.libreproject.core.model.testing.UnoContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineCommandsTest {

    private val layer = DrawLayer(index = 3, name = "메모", isVisible = false, isLocked = true, internalName = "notes")

    @Test
    fun headerRange_namesWholeColumnsAndRows() {
        assertEquals("B:AB", EngineCommands.headerRange(CalcHeaderAxis.COLUMN, 1..27))
        assertEquals("1:3", EngineCommands.headerRange(CalcHeaderAxis.ROW, 0..2))
    }

    @Test
    fun everyCallIsOneTheEngineReads() {
        val calc = listOf(
            EngineCommands.insertSheet("A", 2),
            EngineCommands.renameSheet(0, "A"),
            EngineCommands.deleteSheet(0),
            EngineCommands.duplicateSheet(0),
            EngineCommands.moveSheet(0, 1),
            EngineCommands.sheetTabColor("#FF0000"),
            EngineCommands.resizeHeader(CalcHeaderAxis.COLUMN, 0, Twip(1440)),
            EngineCommands.resizeHeader(CalcHeaderAxis.ROW, 0, Twip(1440)),
            EngineCommands.insertGraphic("/data/a.png"),
        ) + EngineCommands.freezePanes(1, 1)
        val byFamily = mapOf(
            DocumentFamily.CALC to calc,
            DocumentFamily.WRITER to listOf(EngineCommands.compareWith("/data/a.odt"), EngineCommands.insertGraphic("/data/a.png")) +
                EngineCommands.goToHeading(DocumentHeading(1, "가", "가", sameTextBefore = 1)),
            DocumentFamily.DRAW to
                listOf(EngineCommands.insertLayer(layer), EngineCommands.modifyLayer(layer), EngineCommands.insertGraphic("/data/a.png")),
        )
        val violations = byFamily.flatMap { (family, calls) ->
            calls.mapNotNull { UnoContract.violation(family, it.command, it.args) }
        }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
        val dialogs = byFamily.values.flatten().filter { UnoCommandPolicy.opensUnbundledDialog(it.command, it.args) }
        assertEquals(emptyList<UnoCall>(), dialogs)
    }

    @Test
    fun sheetsAreCountedFromOne() {
        assertEquals(
            mapOf("Name" to UnoArgValue.Str("매출"), "Index" to UnoArgValue.Int32(4)),
            EngineCommands.insertSheet(" 매출 ", index = 3).args,
        )
        assertEquals(UnoArgValue.Int32(1), EngineCommands.renameSheet(0, "A").args["Index"])
        assertEquals(UnoArgValue.Int32(2), EngineCommands.deleteSheet(1).args["Index"])
    }

    @Test
    fun sizesAreHundredthsOfAMillimeter() {
        assertEquals(
            mapOf("Column" to UnoArgValue.Int32(3), "ColumnWidth" to UnoArgValue.UnsignedInt32(2540)),
            EngineCommands.resizeHeader(CalcHeaderAxis.COLUMN, 2, Twip(1440)).args,
        )
        assertEquals(
            mapOf("Row" to UnoArgValue.Int32(1), "RowHeight" to UnoArgValue.UnsignedInt32(1270)),
            EngineCommands.resizeHeader(CalcHeaderAxis.ROW, 0, Twip(720)).args,
        )
    }

    @Test
    fun unreadableTabColorRemovesTheColor() {
        fun color(hex: String?) = EngineCommands.sheetTabColor(hex).args["TabBgColor"]
        assertEquals(UnoArgValue.Int32(0x1A2B3C), color(" #1A2B3C "))
        assertEquals(UnoArgValue.Int32(-1), color(null))
        assertEquals(UnoArgValue.Int32(-1), color("red"))
    }

    @Test
    fun layersAreNamedAsTheEngineKnowsThem() {
        val expected = mapOf(
            "LayerName" to UnoArgValue.Str("notes"),
            "IsVisible" to UnoArgValue.Bool(false),
            "IsLocked" to UnoArgValue.Bool(true),
            "IsPrintable" to UnoArgValue.Bool(true),
        )
        assertEquals(expected, EngineCommands.insertLayer(layer).args)
        assertEquals(expected, EngineCommands.modifyLayer(layer).args)
    }

    @Test
    fun pathsBecomePercentEncodedFileUrls() {
        val url = (EngineCommands.insertGraphic("/data/내 사진 #1.png").args["FileName"] as UnoArgValue.Str).value
        assertTrue(url, url.startsWith("file:///"))
        assertTrue(url, url.endsWith("/data/%EB%82%B4%20%EC%82%AC%EC%A7%84%20%231.png"))
    }

    @Test
    fun aHeadingIsAskedForByItsText() {
        val calls = EngineCommands.goToHeading(DocumentHeading(1, "달성률 100% | 요약", "달성률 100% | 요약"))
        assertEquals(mapOf("Bookmark" to UnoArgValue.Str("달성률 100%25 | 요약|outline")), calls.single().args)
    }

    @Test
    fun aHeadingItsTextDoesNotLeadToIsSearchedForFromTheStart() {
        val text = "1. <개요> (안) [1+1]"
        val calls = EngineCommands.goToHeading(DocumentHeading(1, text, text, sameTextBefore = 2))
        assertEquals(
            listOf(".uno:JumpToMark", ".uno:ExecuteSearch", ".uno:ExecuteSearch", ".uno:ExecuteSearch", ".uno:Escape"),
            calls.map { it.command.command },
        )
        val searches = calls.subList(1, 4).map { it.args }
        assertEquals(listOf(true, false, false), searches.map { "SearchItem.SearchStartPointY" in it })
        val pattern = (searches[0].getValue("SearchItem.SearchString") as UnoArgValue.Str).value
        assertEquals("""^1\. <개요> \(안\) \[1\+1\]$""", pattern)
        assertTrue(Regex(pattern).matches(text))
    }
}
