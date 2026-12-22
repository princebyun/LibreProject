package com.libreproject.core.lok

import com.libreproject.core.model.StyleFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Parses `getCommandValues(".uno:StyleApply")`: names by family, next to entries that are no styles at all. */
internal object StyleNamesParser {
    const val COMMAND = ".uno:StyleApply"

    fun parse(rawJson: String): Map<StyleFamily, List<String>> {
        val values = (Json.parseToJsonElement(rawJson) as? JsonObject)?.get("commandValues") as? JsonObject
            ?: return emptyMap()
        return buildMap {
            for (family in StyleFamily.entries) {
                val names = (values[family.engineName] as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
                    .distinct()
                if (names.isNotEmpty()) put(family, names)
            }
        }
    }
}
