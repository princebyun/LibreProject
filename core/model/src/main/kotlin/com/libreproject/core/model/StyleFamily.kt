package com.libreproject.core.model

/** The kinds of style that can be applied to a selection, by the name the engine has for them. */
enum class StyleFamily(val engineName: String) {
    PARAGRAPH("ParagraphStyles"),
    CHARACTER("CharacterStyles"),
    LIST("NumberingStyles"),
    CELL("CellStyles"),
    ;

    /** `.uno:StyleApply` arguments for the style [name] as the engine lists it. */
    fun applyArgs(name: String): Map<String, UnoArgValue> = mapOf(
        "Style" to UnoArgValue.Str(name),
        "FamilyName" to UnoArgValue.Str(engineName),
    )
}
