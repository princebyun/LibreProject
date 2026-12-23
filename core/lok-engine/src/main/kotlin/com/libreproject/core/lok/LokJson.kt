package com.libreproject.core.lok

import com.libreproject.core.model.ContentControlInput
import com.libreproject.core.model.PdfExportOptions
import com.libreproject.core.model.PdfImageQuality
import com.libreproject.core.model.UnoArgValue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * JSON payloads for LibreOfficeKit, built with a real JSON encoder: hand-concatenated strings left
 * backslashes, newlines and control characters unescaped, so a regex search such as `\d+` or a
 * multi-line value produced invalid JSON that LOK rejected.
 */
internal object LokJson {

    /**
     * `.uno:` command arguments: `{"Name":{"type":"string","value":"…"}, …}`; empty for none.
     * The engine silently drops a value whose type it does not know (it has no `double` or
     * `unsigned long`): see `JsonToPropertyValues` in LibreOffice `comphelper`.
     */
    fun unoArgs(args: Map<String, UnoArgValue>): String {
        if (args.isEmpty()) return ""
        return buildJsonObject {
            for ((key, value) in args) {
                putJsonObject(key) {
                    when (value) {
                        is UnoArgValue.Str -> {
                            put("type", "string")
                            put("value", value.value)
                        }
                        is UnoArgValue.Int32 -> {
                            put("type", "long")
                            put("value", value.value)
                        }
                        is UnoArgValue.Float64 -> {
                            put("type", "float")
                            // JSON has no NaN/Infinity; LOK would reject the whole command.
                            put("value", JsonPrimitive(value.value.takeIf { it.isFinite() } ?: 0.0))
                        }
                        is UnoArgValue.Bool -> {
                            put("type", "boolean")
                            put("value", value.value)
                        }
                        is UnoArgValue.UnsignedInt32 -> {
                            put("type", "uint32")
                            put("value", JsonPrimitive(value.value.toLong()))
                        }
                    }
                }
            }
        }.toString()
    }

    /**
     * Filter data for the engine's PDF export, or an empty string when [options] change nothing.
     * With filter data the engine no longer reads its own configuration, so what that sets
     * differently from the filter's built-in values is repeated here.
     */
    fun pdfExportOptions(options: PdfExportOptions): String {
        if (options == PdfExportOptions()) return ""
        val entries = buildList {
            fun flag(name: String, value: Boolean) = add(filterEntry(name, "boolean", value.toString()))
            fun number(name: String, value: Int) = add(filterEntry(name, "long", value.toString()))
            fun text(name: String, value: String) = add(filterEntry(name, "string", escapeAll(value)))

            flag("UseTaggedPDF", true)
            flag("ExportBookmarks", true)
            flag("ExportFormFields", false)
            flag("UseTransitionEffects", true)
            flag("DisplayPDFDocumentTitle", true)
            if (options.pageRange.isNotEmpty()) text("PageRange", options.pageRange)
            when (options.imageQuality) {
                PdfImageQuality.SMALL -> {
                    number("Quality", 60)
                    flag("ReduceImageResolution", true)
                    number("MaxImageResolution", 150)
                }
                PdfImageQuality.STANDARD -> Unit
                PdfImageQuality.ORIGINAL -> {
                    flag("UseLosslessCompression", true)
                    flag("ReduceImageResolution", false)
                }
            }
            if (options.isArchive) number("SelectPdfVersion", PDF_A_2B)
            if (options.password.isNotEmpty()) {
                flag("EncryptFile", true)
                text("DocumentOpenPassword", options.password)
            }
        }
        return entries.joinToString(",", "{", "}")
    }

    private fun filterEntry(name: String, type: String, value: String) =
        """"$name":{"type":"$type","value":"$value"}"""

    /**
     * Everything but plain letters and digits as `\uXXXX`: before the engine reads the options as JSON
     * it splits them at commas, trims the parts and joins them again, inside quoted text as well.
     */
    private fun escapeAll(text: String): String = buildString {
        for (char in text) {
            if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9') {
                append(char)
            } else {
                append("\\u").append(char.code.toString(16).padStart(4, '0'))
            }
        }
    }

    private const val PDF_A_2B = 2

    /** What `sendContentControlEvent` takes: the engine reads every value as a string. */
    fun contentControlEvent(input: ContentControlInput): String = buildJsonObject {
        when (input) {
            is ContentControlInput.Choice -> {
                put("type", "drop-down")
                put("selected", input.index.toString())
            }
            is ContentControlInput.Date -> {
                put("type", "date")
                put("selected", "${input.date}T00:00:00Z")
            }
        }
    }.toString()

    /** A JSDialog widget event: `{"id":…,"type":…,"cmd":…,"data":…}` (`type`/`data` omitted when blank/null). */
    fun dialogEvent(
        widgetId: String,
        action: String,
        data: String?,
        widgetType: String = "",
    ): String = buildJsonObject {
        put("id", widgetId)
        if (widgetType.isNotBlank()) put("type", widgetType)
        put("cmd", action)
        if (data != null) put("data", data)
    }.toString()
}
