package com.libreproject.core.lok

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
