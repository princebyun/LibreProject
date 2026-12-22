package com.libreproject.core.lok

import com.libreproject.core.model.SlideViewMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What LibreOfficeKit `getPartInfo` tells about one sheet or slide. */
internal data class LokPartInfo(
    val isVisible: Boolean = true,
    val isProtected: Boolean = false,
    /** Impress/Draw: the slide's id, which comments refer to as `parthash`. */
    val pageId: String? = null,
    /** Impress/Draw: what the view shows, whichever slide was asked about. */
    val viewMode: SlideViewMode = SlideViewMode.NORMAL,
) {
    companion object {
        fun parse(json: String?): LokPartInfo {
            val info = json?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
                ?: return LokPartInfo()
            fun value(name: String): String? = (info[name] as? JsonPrimitive)?.contentOrNull
            return LokPartInfo(
                isVisible = value("visible") != "0",
                isProtected = value("protected") == "1",
                pageId = value("hash")?.takeIf { it.isNotEmpty() },
                viewMode = SlideViewMode.ofEngine(value("mode")?.toIntOrNull()),
            )
        }
    }
}
