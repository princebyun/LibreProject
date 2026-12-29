package com.libreproject.feature.suite.calc

/** Puts the address of a tapped cell into the formula being typed. */
object CalcReferencePicking {

    /** [pickedStart] is where the address starts that the last tap put in: the next tap replaces it. */
    data class Picked(val formula: String, val cursor: Int, val pickedStart: Int)

    /**
     * Whether an address can stand at [cursor]. Elsewhere a tap on a cell ends the edit, as it does
     * for plain values.
     */
    fun canPick(formula: String, cursor: Int, pickedStart: Int?): Boolean {
        if (!formula.startsWith('=') || cursor !in 1..formula.length) return false
        val start = replacedFrom(cursor, pickedStart)
        val before = formula.substring(0, start)
        if (before.trimEnd().last() !in FORMULA_FUNCTION_PREFIX_CHARS) return false
        if (before.count { it == '"' } % 2 == 1) return false
        // Right in front of a name or a number the two would run together.
        val next = formula.substring(cursor).firstOrNull { it != ' ' } ?: return true
        return next == ')' || next in FORMULA_FUNCTION_PREFIX_CHARS - '('
    }

    /**
     * [address] at [cursor]. [sheetName] names the sheet when it is not the one the formula is on;
     * the end of a range is on the sheet its start names.
     */
    fun pick(formula: String, cursor: Int, pickedStart: Int?, address: String, sheetName: String?): Picked {
        val start = replacedFrom(cursor, pickedStart)
        val before = formula.substring(0, start)
        val isRangeEnd = before.trimEnd().endsWith(':')
        val reference = if (sheetName == null || isRangeEnd) {
            address
        } else {
            "\$'${sheetName.replace("'", "''")}'.$address"
        }
        return Picked(before + reference + formula.substring(cursor), start + reference.length, start)
    }

    private fun replacedFrom(cursor: Int, pickedStart: Int?): Int = pickedStart?.takeIf { it in 1 until cursor } ?: cursor
}
