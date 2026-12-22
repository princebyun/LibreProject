package com.libreproject.feature.suite

import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.UnoCommand
import com.libreproject.core.model.UnoCommandPolicy
import com.libreproject.core.model.testing.UnoContract
import com.libreproject.feature.suite.writer.LokSearchCommand
import com.libreproject.feature.suite.writer.buildExecuteSearchUnoArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeInsertCommandsTest {

    @Test
    fun insertTableArgs_clampToWriterLimits() {
        assertEquals(
            mapOf("Columns" to UnoArgValue.Int32(4), "Rows" to UnoArgValue.Int32(2)),
            NativeInsertCommands.insertTableArgs(columns = 4, rows = 2),
        )
        assertEquals(
            mapOf(
                "Columns" to UnoArgValue.Int32(NativeInsertCommands.MAX_TABLE_COLUMNS),
                "Rows" to UnoArgValue.Int32(1),
            ),
            NativeInsertCommands.insertTableArgs(columns = 999, rows = -3),
        )
    }

    @Test
    fun normalizeHyperlinkUrl_addsSchemesAndRefusesScriptUrls() {
        assertEquals("https://example.com/a", NativeInsertCommands.normalizeHyperlinkUrl("  example.com/a "))
        assertEquals("https://cdn.example.com", NativeInsertCommands.normalizeHyperlinkUrl("//cdn.example.com"))
        assertEquals("mailto:team@example.com", NativeInsertCommands.normalizeHyperlinkUrl("team@example.com"))
        assertEquals("http://intranet", NativeInsertCommands.normalizeHyperlinkUrl("http://intranet"))
        assertEquals("tel:+8210", NativeInsertCommands.normalizeHyperlinkUrl("tel:+8210"))
        assertEquals("tel:8210", NativeInsertCommands.normalizeHyperlinkUrl("tel:8210"))
        assertEquals("https://example.com:8080", NativeInsertCommands.normalizeHyperlinkUrl("example.com:8080"))
        assertEquals("https://localhost:3000/a?b", NativeInsertCommands.normalizeHyperlinkUrl("localhost:3000/a?b"))
        assertNull(NativeInsertCommands.normalizeHyperlinkUrl("JavaScript:alert(1)"))
        assertNull(NativeInsertCommands.normalizeHyperlinkUrl("vbscript:x"))
        assertNull(NativeInsertCommands.normalizeHyperlinkUrl("data:text/html,x"))
        assertNull(NativeInsertCommands.normalizeHyperlinkUrl("   "))
        assertNull(NativeInsertCommands.normalizeHyperlinkUrl("two words"))
    }

    @Test
    fun hyperlinkArgs_neverReplaceSelectedTextWithTheUrl() {
        assertEquals(
            UnoArgValue.Str(""),
            NativeInsertCommands.hyperlinkArgs(" ", "example.com", hasTextSelection = true, linksSelection = true)!!["Hyperlink.Text"],
        )
        assertNull(NativeInsertCommands.hyperlinkArgs(" ", "example.com", hasTextSelection = true))
        assertEquals(
            UnoArgValue.Str("Docs"),
            NativeInsertCommands.hyperlinkArgs("Docs", "example.com", hasTextSelection = true)!!["Hyperlink.Text"],
        )
    }

    @Test
    fun parseCount_letsTheFieldBeEmptiedAndCapsTheNumber() {
        assertNull(NativeInsertCommands.parseCount("", 1..63))
        assertNull(NativeInsertCommands.parseCount("0", 1..63))
        assertEquals(7, NativeInsertCommands.parseCount("7", 1..63))
        assertEquals(63, NativeInsertCommands.parseCount("99", 1..63))
    }

    @Test
    fun hyperlinkArgs_fallBackToUrlAsText() {
        assertEquals(
            mapOf(
                "Hyperlink.Text" to UnoArgValue.Str("example.com"),
                "Hyperlink.URL" to UnoArgValue.Str("https://example.com"),
            ),
            NativeInsertCommands.hyperlinkArgs(text = " ", url = "example.com"),
        )
        assertEquals(
            UnoArgValue.Str("Docs"),
            NativeInsertCommands.hyperlinkArgs(text = " Docs ", url = "https://docs")!!["Hyperlink.Text"],
        )
        assertNull(NativeInsertCommands.hyperlinkArgs(text = "x", url = "javascript:void(0)"))
    }

    @Test
    fun bookmarkNames_rejectCharactersWriterRefuses() {
        assertTrue(NativeInsertCommands.isValidBookmarkName("결론 1"))
        assertFalse(NativeInsertCommands.isValidBookmarkName("  "))
        NativeInsertCommands.FORBIDDEN_BOOKMARK_CHARS.forEach { ch ->
            assertFalse("'$ch' should be refused", NativeInsertCommands.isValidBookmarkName("a${ch}b"))
            assertNull(NativeInsertCommands.bookmarkArgs("a${ch}b"))
        }
        assertEquals(mapOf("Bookmark" to UnoArgValue.Str("Intro")), NativeInsertCommands.bookmarkArgs("  Intro "))
    }

    @Test
    fun splitSymbols_keepsSurrogatePairsTogether() {
        assertEquals(listOf("A", "€", "😀", "①"), splitSymbols("A€😀①"))
        NativeInsertCommands.SYMBOL_GROUPS.forEach { (_, chars) ->
            assertTrue(splitSymbols(chars).isNotEmpty())
        }
        assertNull(NativeInsertCommands.symbolArgs(""))
        assertEquals(mapOf("Symbols" to UnoArgValue.Str("Ω")), NativeInsertCommands.symbolArgs("Ω"))
    }

    @Test
    fun everyBuiltCommandPassesTheDialogPolicy() {
        val sent = listOf(
            UnoCommand.INSERT_TABLE to NativeInsertCommands.insertTableArgs(3, 3),
            UnoCommand.SET_HYPERLINK to NativeInsertCommands.hyperlinkArgs("a", "example.com")!!,
            UnoCommand.INSERT_SYMBOL to NativeInsertCommands.symbolArgs("€")!!,
            UnoCommand.INSERT_BOOKMARK to NativeInsertCommands.bookmarkArgs("Intro")!!,
        ) + NativeInsertCommands.SLIDE_LAYOUTS.map { (_, id) ->
            UnoCommand.IMPRESS_ASSIGN_LAYOUT to NativeInsertCommands.slideLayoutArgs(id)
        }
        sent.forEach { (command, args) ->
            assertFalse("$command $args", UnoCommandPolicy.opensUnbundledDialog(command, args))
        }
        assertEquals(6, NativeInsertCommands.SLIDE_LAYOUTS.map { it.second }.toSet().size)
    }

    @Test
    fun everyBuiltArgumentIsOneTheEngineReads() {
        val everywhere = listOf(DocumentFamily.WRITER, DocumentFamily.CALC, DocumentFamily.IMPRESS, DocumentFamily.DRAW)
        val search = buildExecuteSearchUnoArgs("a", "b", LokSearchCommand.FIND, backward = true, matchCase = true, useRegex = true)
        val violations = listOf(
            Triple(everywhere - DocumentFamily.CALC, UnoCommand.INSERT_TABLE, NativeInsertCommands.insertTableArgs(3, 3)),
            Triple(everywhere, UnoCommand.SET_HYPERLINK, NativeInsertCommands.hyperlinkArgs("a", "example.com")!!),
            Triple(everywhere, UnoCommand.INSERT_SYMBOL, NativeInsertCommands.symbolArgs("€")!!),
            Triple(listOf(DocumentFamily.WRITER), UnoCommand.INSERT_BOOKMARK, NativeInsertCommands.bookmarkArgs("Intro")!!),
            Triple(listOf(DocumentFamily.IMPRESS), UnoCommand.IMPRESS_ASSIGN_LAYOUT, NativeInsertCommands.slideLayoutArgs(0)),
            Triple(everywhere, UnoCommand.EXECUTE_SEARCH, search),
        ).flatMap { (families, command, args) -> families.mapNotNull { UnoContract.violation(it, command, args) } }
        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }
}
