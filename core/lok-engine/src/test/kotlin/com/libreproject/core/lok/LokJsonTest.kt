package com.libreproject.core.lok

import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.PdfImageQuality
import com.libreproject.core.model.UnoArgValue
import com.libreproject.core.model.testing.UnoContract
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LokJsonTest {

    @Test
    fun regexBackslashesNewlinesAndQuotesSurviveAsValidJson() {
        val search = "\\d+\n\"quoted\"\t탭"
        val json = LokJson.unoArgs(mapOf("SearchItem.SearchString" to UnoArgValue.Str(search)))

        val parsed = Json.parseToJsonElement(json).jsonObject
        val value = parsed["SearchItem.SearchString"]!!.jsonObject
        assertEquals("string", value["type"]!!.jsonPrimitive.content)
        assertEquals(search, value["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun numericAndBooleanArgsKeepTheirLokTypes() {
        val json = LokJson.unoArgs(
            mapOf(
                "Count" to UnoArgValue.Int32(3),
                "Ratio" to UnoArgValue.Float64(Double.NaN),
                "On" to UnoArgValue.Bool(true),
                "Color" to UnoArgValue.UnsignedInt32(4_294_967_295L),
            ),
        )
        val parsed = Json.parseToJsonElement(json).jsonObject
        assertEquals("long", parsed["Count"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("0.0", parsed["Ratio"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("true", parsed["On"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("4294967295", parsed["Color"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("", LokJson.unoArgs(emptyMap()))
    }

    @Test
    fun everyArgumentKindUsesATypeTheEngineParses() {
        val args = listOf(
            UnoArgValue.Str("a"),
            UnoArgValue.Int32(1),
            UnoArgValue.Float64(1.5),
            UnoArgValue.Bool(true),
            UnoArgValue.UnsignedInt32(2540L),
        )
        args.forEach { arg ->
            val type = Json.parseToJsonElement(LokJson.unoArgs(mapOf("A" to arg)))
                .jsonObject["A"]!!.jsonObject["type"]!!.jsonPrimitive.content
            assertTrue("$arg is sent as $type, which the engine drops", type in UnoContract.ENGINE_JSON_TYPES)
        }
    }

    @Test
    fun pdfOptions_surviveTheEngineSplittingThemAtCommas() {
        val password = "가 나, Password=\"x\"\\,끝😀 "
        val json = LokJson.pdfExportOptions(
            PdfExportOptions(pageRange = "1-3,5", imageQuality = PdfImageQuality.SMALL, password = password),
        )
        // What doc_saveAs does to the options before the PDF filter reads them.
        val afterEngine = json.split(',').joinToString(", ") { it.trim() }

        val parsed = Json.parseToJsonElement(afterEngine).jsonObject
        fun value(name: String) = parsed[name]!!.jsonObject["value"]!!.jsonPrimitive.content
        assertEquals("1-3,5", value("PageRange"))
        assertEquals(password, value("DocumentOpenPassword"))
        assertEquals("true", value("EncryptFile"))
        assertEquals("150", value("MaxImageResolution"))
        parsed.values.forEach { assertTrue(it.jsonObject["type"]!!.jsonPrimitive.content in UnoContract.ENGINE_JSON_TYPES) }
        assertEquals("The engine's own defaults apply", "", LokJson.pdfExportOptions(PdfExportOptions()))
    }

    @Test
    fun dialogEventEscapesUserTextAndOmitsMissingData() {
        val parsed = Json.parseToJsonElement(LokJson.dialogEvent("edit\"1", "change", "a\\b\nc")).jsonObject
        assertEquals("edit\"1", parsed["id"]!!.jsonPrimitive.content)
        assertEquals("a\\b\nc", parsed["data"]!!.jsonPrimitive.content)
        assertEquals(null, Json.parseToJsonElement(LokJson.dialogEvent("ok", "click", null)).jsonObject["data"])
    }
}
