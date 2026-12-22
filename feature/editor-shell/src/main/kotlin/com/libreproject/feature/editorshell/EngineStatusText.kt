package com.libreproject.feature.editorshell

import com.libreproject.core.model.CalcSelectionSummary
import com.libreproject.core.model.WordCount

/**
 * Reads the values out of the status bar sentences the engine sends for its desktop UI. Only the
 * numbers and their order are used, not the words, which depend on the engine's language.
 */
internal object EngineStatusText {

    private val NUMBER = Regex("""\d+(?:[.,'\u2019\u00A0\u202F]\d{3})*""")
    private val SUMMARY = Regex("""^[^:;]+: ?(.*?); [^:;]+: ?(.*)$""")

    /** `1,234 words, 5,678 characters`, or `Selected: 3 words, 15 characters` for a selection. */
    fun wordCount(state: String): WordCount? {
        val numbers = NUMBER.findAll(state).toList()
        if (numbers.size != 2) return null
        val (words, characters) = numbers.map { match -> match.value.filter(Char::isDigit).toIntOrNull() ?: return null }
        return WordCount(words, characters, isSelection = numbers.first().range.first > 0)
    }

    /** `Average: 2; Sum: 6`; a cell with an error reports the error text instead. */
    fun calcSummary(state: String): CalcSelectionSummary? {
        val (average, sum) = SUMMARY.find(state)?.destructured ?: return null
        if (sum.isBlank()) return null
        return CalcSelectionSummary(sum = sum.trim(), average = average.trim().ifEmpty { null })
    }

    /** A color state: the RGB value, or null for automatic / none (-1) and for no value. */
    fun rgb(state: String): Int? = state.toIntOrNull()?.takeIf { it != -1 }?.and(0xFFFFFF)
}
