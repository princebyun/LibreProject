package com.libreproject.core.lok

import com.libreproject.core.model.CalcSheetGeometry
import com.libreproject.core.model.CalcSizeSpan
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads the answer to `.uno:SheetGeometryData`: per axis `sizes` as `"<twips>:<last index> …"` and
 * `hidden` as `"<first state 0|1>:<last index> <last index> …"`, the state flipping at each span.
 * `sizes` keeps the size a hidden column or row had, so both are needed.
 */
internal object SheetGeometryParser {
    const val COMMAND = ".uno:SheetGeometryData?columns=true&rows=true&sizes=true&hidden=true"

    fun parse(json: String?): CalcSheetGeometry? {
        val root = json?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
        return CalcSheetGeometry(
            columns = axis(root["columns"] as? JsonObject) ?: return null,
            rows = axis(root["rows"] as? JsonObject) ?: return null,
        )
    }

    private fun axis(data: JsonObject?): List<CalcSizeSpan>? {
        val sizes = spans(data, "sizes")?.map { token ->
            val (size, last) = token.split(':').takeIf { it.size == 2 } ?: return null
            CalcSizeSpan(last.toIntOrNull() ?: return null, size.toLongOrNull() ?: return null)
        }
        if (sizes.isNullOrEmpty()) return null
        val hidden = hiddenSpans(spans(data, "hidden").orEmpty()) ?: return null
        val merged = mutableListOf<CalcSizeSpan>()
        var hiddenPos = 0
        var next = 0
        for (span in sizes) {
            while (next <= span.lastIndex) {
                while (hiddenPos < hidden.size && hidden[hiddenPos].first < next) hiddenPos++
                val state = hidden.getOrNull(hiddenPos)
                val last = minOf(span.lastIndex, state?.first ?: span.lastIndex)
                val size = if (state?.second == true) 0L else span.sizeTwips
                if (merged.lastOrNull()?.sizeTwips == size) merged.removeAt(merged.lastIndex)
                merged += CalcSizeSpan(last, size)
                next = last + 1
            }
        }
        return merged
    }

    /** Last index of each span and whether it is hidden. */
    private fun hiddenSpans(tokens: List<String>): List<Pair<Int, Boolean>>? {
        var isHidden = tokens.firstOrNull()?.startsWith("1:") == true
        return tokens.map { token ->
            val last = token.substringAfter(':').toIntOrNull() ?: return null
            (last to isHidden).also { isHidden = !isHidden }
        }
    }

    private fun spans(data: JsonObject?, name: String): List<String>? =
        (data?.get(name) as? JsonPrimitive)?.contentOrNull?.split(' ')?.filter { it.isNotEmpty() }
}
