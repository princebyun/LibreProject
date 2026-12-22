package com.libreproject.feature.suite.calc

internal enum class SheetNameProblem { TAKEN, FORBIDDEN_CHARACTER }

/** The first free `SheetN`, counting from the number of sheets: after a deletion that one can be taken. */
fun nextSheetName(existingNames: List<String>): String =
    generateSequence(existingNames.size + 1) { it + 1 }
        .map { "Sheet$it" }
        .first { candidate -> existingNames.none { it.equals(candidate, ignoreCase = true) } }

/** Why Calc would refuse [name], or `null`. An empty name is no problem yet, only not finished. */
internal fun sheetNameProblem(name: String, takenNames: List<String>): SheetNameProblem? {
    val trimmed = name.trim()
    return when {
        trimmed.any { it in FORBIDDEN_SHEET_NAME_CHARS } || trimmed.startsWith('\'') || trimmed.endsWith('\'') ->
            SheetNameProblem.FORBIDDEN_CHARACTER
        takenNames.any { it.equals(trimmed, ignoreCase = true) } -> SheetNameProblem.TAKEN
        else -> null
    }
}

private const val FORBIDDEN_SHEET_NAME_CHARS = "[]*?:/\\"
