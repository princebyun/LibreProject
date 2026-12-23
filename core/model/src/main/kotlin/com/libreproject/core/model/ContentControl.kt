package com.libreproject.core.model

import java.time.LocalDate

/** The form field of a Writer document the cursor is in, when it is filled by choosing. */
data class ContentControl(
    /** The field's name in the document; empty when it has none. */
    val title: String = "",
    /** What a drop-down or combo box offers, in the engine's order. */
    val choices: List<String> = emptyList(),
    val isDate: Boolean = false,
) {
    fun accepts(input: ContentControlInput): Boolean = when (input) {
        is ContentControlInput.Choice -> input.index in choices.indices
        is ContentControlInput.Date -> isDate
    }
}

/** What the user chose for a [ContentControl]. */
sealed interface ContentControlInput {
    data class Choice(val index: Int) : ContentControlInput
    data class Date(val date: LocalDate) : ContentControlInput
}
