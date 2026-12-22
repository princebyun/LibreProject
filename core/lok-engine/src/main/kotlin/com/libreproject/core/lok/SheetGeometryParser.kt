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
 * `sizes` keeps the size a hidden column or row had, so both are needed. `filtered` looks like
 * `hidden` and names those of the hidden ones that a filter took away.
 */
internal object SheetGeometryParser {
    const val COMMAND = ".uno:SheetGeometryData?columns=true&rows=true&sizes=true&hidden=true&filtered=true"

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
        val hidden = FlagSpans(flagSpans(spans(data, "hidden").orEmpty()) ?: return null)
        val filtered = FlagSpans(flagSpans(spans(data, "filtered").orEmpty()) ?: return null)
        val merged = mutableListOf<CalcSizeSpan>()
        var next = 0
        for (span in sizes) {
            while (next <= span.lastIndex) {
                val isHidden = hidden.at(next)
                // Asked for every span: the walk only moves on when it is.
                val isFiltered = filtered.at(next) && isHidden
                val last = minOf(span.lastIndex, hidden.lastIndex, filtered.lastIndex)
                val size = if (isHidden) 0L else span.sizeTwips
                val previous = merged.lastOrNull()
                if (previous?.sizeTwips == size && previous.isFiltered == isFiltered) merged.removeAt(merged.lastIndex)
                merged += CalcSizeSpan(last, size, isFiltered)
                next = last + 1
            }
        }
        return merged
    }

    /** Walks once through spans of a flag, given as the last index of each and its state. */
    private class FlagSpans(private val spans: List<Pair<Int, Boolean>>) {
        private var position = 0

        /** Where the state last returned by [at] ends. */
        val lastIndex: Int get() = spans.getOrNull(position)?.first ?: Int.MAX_VALUE

        /** The state at [index], which never goes back. */
        fun at(index: Int): Boolean {
            while (position < spans.size && spans[position].first < index) position++
            return spans.getOrNull(position)?.second == true
        }
    }

    private fun flagSpans(tokens: List<String>): List<Pair<Int, Boolean>>? {
        var isSet = tokens.firstOrNull()?.startsWith("1:") == true
        return tokens.map { token ->
            val last = token.substringAfter(':').toIntOrNull() ?: return null
            (last to isSet).also { isSet = !isSet }
        }
    }

    private fun spans(data: JsonObject?, name: String): List<String>? =
        (data?.get(name) as? JsonPrimitive)?.contentOrNull?.split(' ')?.filter { it.isNotEmpty() }
}
