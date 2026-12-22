package com.libreproject.feature.suite.calc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.libreproject.core.designsystem.LibreSpacing

/** Completes the function name being typed in the formula bar. */
internal object CalcFunctionSuggestions {

    /** The functions whose names start with what stands before the caret of [field]; none outside a formula. */
    fun forField(field: TextFieldValue): List<CalcFunctionSpec> {
        val start = nameStart(field) ?: return emptyList()
        val typed = field.text.substring(start, field.selection.end)
        return CALC_FUNCTION_CATALOG.filter { it.name.startsWith(typed, ignoreCase = true) }
    }

    /** [field] with the name before its caret replaced by [function] and the caret behind its bracket. */
    fun complete(field: TextFieldValue, function: CalcFunctionSpec): TextFieldValue {
        val start = nameStart(field) ?: return field
        val head = "${field.text.substring(0, start)}${function.name}("
        return TextFieldValue(head + field.text.substring(field.selection.end), TextRange(head.length))
    }

    private fun nameStart(field: TextFieldValue): Int? {
        val text = field.text
        val caret = field.selection.end
        if (!field.selection.collapsed || !text.startsWith('=')) return null
        // In the middle of a word, or of a name that has its bracket already.
        if (text.getOrNull(caret)?.let { it.isLetterOrDigit() || it == '(' } == true) return null
        val start = text.substring(0, caret).indexOfLast { !it.isLetterOrDigit() && it != '.' && it != '_' } + 1
        if (start !in 1 until caret || !text[start].isLetter()) return null
        // `$A`, `Sheet.A`, `'Sheet 1'.A` and text in quotes are no function names.
        if (text[start - 1] != ' ' && text[start - 1] !in FORMULA_FUNCTION_PREFIX_CHARS) return null
        if (text.substring(0, start).count { it == '"' } % 2 == 1) return null
        return start
    }
}

@Composable
internal fun CalcFunctionSuggestionRow(functions: List<CalcFunctionSpec>, onPick: (CalcFunctionSpec) -> Unit) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = LibreSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(LibreSpacing.xs),
    ) {
        items(functions, key = { it.name }) { function ->
            // The last one left says what it takes.
            SuggestionChip(
                onClick = { onPick(function) },
                label = { Text(if (functions.size == 1) function.signature else function.name) },
            )
        }
    }
}
