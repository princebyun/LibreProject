package com.libreproject.core.data

internal enum class SqlTokenKind { WORD, QUOTED, NUMBER, OPERATOR, SYMBOL }

/** [text] is the token's meaning (quotes removed, doubled quotes collapsed); [start]..<[end] its source. */
internal class SqlToken(
    val kind: SqlTokenKind,
    val text: String,
    val start: Int,
    val end: Int,
    private val quote: Char? = null,
) {
    /** `"Column"`: a double-quoted name, as LibreOffice Base writes identifiers. */
    val isQuotedName: Boolean get() = quote == '"'

    fun isWord(word: String): Boolean = kind == SqlTokenKind.WORD && text.equals(word, ignoreCase = true)

    fun isSymbol(symbol: String): Boolean = kind == SqlTokenKind.SYMBOL && text == symbol
}

/**
 * The tokens of [sql], or `null` when a quote is never closed. The only place that knows how SQL
 * quoting works: [OdbSqlEngine] derives clause matching, comma splitting and values from it.
 */
internal fun tokenizeSql(sql: String): List<SqlToken>? {
    val tokens = ArrayList<SqlToken>()
    var i = 0
    while (i < sql.length) {
        val start = i
        val ch = sql[i]
        when {
            ch.isWhitespace() -> i++
            ch == '\'' || ch == '"' -> {
                val text = StringBuilder()
                i++
                while (true) {
                    if (i >= sql.length) return null
                    if (sql[i] == ch) {
                        if (sql.getOrNull(i + 1) != ch) break
                        i++
                    }
                    text.append(sql[i++])
                }
                i++
                tokens += SqlToken(SqlTokenKind.QUOTED, text.toString(), start, i, quote = ch)
            }
            ch in "<>=!" -> {
                val two = sql.substring(i, minOf(i + 2, sql.length))
                i += if (two in TWO_CHARACTER_OPERATORS) 2 else 1
                val kind = if (ch == '!' && i == start + 1) SqlTokenKind.SYMBOL else SqlTokenKind.OPERATOR
                tokens += SqlToken(kind, sql.substring(start, i), start, i)
            }
            ch.isDigit() || (ch == '-' && sql.getOrNull(i + 1)?.isDigit() == true) -> {
                i++
                while (i < sql.length && (sql[i].isDigit() || sql[i] == '.')) i++
                tokens += SqlToken(SqlTokenKind.NUMBER, sql.substring(start, i), start, i)
            }
            ch.isLetter() || ch == '_' -> {
                i++
                while (i < sql.length && sql[i].isIdentifierPart()) i++
                tokens += SqlToken(SqlTokenKind.WORD, sql.substring(start, i), start, i)
            }
            else -> {
                i++
                tokens += SqlToken(SqlTokenKind.SYMBOL, ch.toString(), start, i)
            }
        }
    }
    return tokens
}

private val TWO_CHARACTER_OPERATORS = setOf("<=", ">=", "<>", "!=")

/** Letters, `_` and every kind of digit (`\p{N}`), such as the circled ones used in Korean names. */
private fun Char.isIdentifierPart(): Boolean =
    this == '_' || isLetter() || category == CharCategory.DECIMAL_DIGIT_NUMBER ||
        category == CharCategory.LETTER_NUMBER || category == CharCategory.OTHER_NUMBER
