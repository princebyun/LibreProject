package com.libreproject.feature.editorshell

internal const val MAX_SPOKEN_CELL_CHARS = 200

private val WHITESPACE = Regex("\\s+")

/** What a screen reader says for a cell; `null` when it is empty. */
internal fun spokenCellText(engineText: String): String? {
    val text = engineText.replace(WHITESPACE, " ").trim()
    return when {
        text.isEmpty() -> null
        text.length <= MAX_SPOKEN_CELL_CHARS -> text
        else -> text.take(MAX_SPOKEN_CELL_CHARS) + "…"
    }
}
