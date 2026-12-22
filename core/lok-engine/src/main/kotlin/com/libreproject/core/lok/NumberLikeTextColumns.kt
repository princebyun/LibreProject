package com.libreproject.core.lok

import java.io.Reader
import java.util.BitSet

/**
 * Finds the CSV columns whose values the engine would read as numbers although turning them into a
 * number loses characters: phone numbers and postal codes (`010…`, `+82…`), and card or account
 * numbers longer than a `Double` can hold. Everything else stays a number, so sums keep working.
 *
 * Fields are split like the engine does it (`ScImportExport::ScanNextFieldFromString`), and a value
 * only counts when the engine takes it for a number (`ScStringUtil::parseSimpleNumber`): text such
 * as `010-1234-5678` or `010.0.0.1` is kept anyway.
 *
 * Runs over the whole file, so it works on characters without creating an object per field.
 */
internal class NumberLikeTextColumns private constructor(private val separator: Char) {
    private val columns = BitSet()
    private var column = 0

    private var fieldStarted = false
    private var insideQuotes = false
    private var quoteClosed = false

    private var plus = false
    private var numeric = true
    private var ended = false
    private var decimal = false
    private var digits = 0
    private var startsWithZero = false
    private var paddedWithZero = false

    private fun accept(char: Char) {
        if (insideQuotes) {
            // A doubled quote closes and reopens the field; it is no digit, so the value is text.
            if (char == QUOTE) {
                insideQuotes = false
                quoteClosed = true
            } else {
                value(char)
            }
            return
        }
        when (char) {
            separator -> {
                endField()
                column++
            }
            '\n', '\r' -> {
                endField()
                column = 0
            }
            QUOTE -> if (!fieldStarted || quoteClosed) {
                if (quoteClosed) numeric = false
                fieldStarted = true
                insideQuotes = true
            } else {
                numeric = false
            }
            ' ' -> if (fieldStarted) value(char)
            else -> {
                fieldStarted = true
                value(char)
            }
        }
    }

    private fun value(char: Char) {
        if (!numeric) return
        when (char) {
            in '0'..'9' -> {
                if (ended) numeric = false
                if (!decimal) {
                    if (digits == 0) startsWithZero = char == '0'
                    if (digits == 1 && startsWithZero) paddedWithZero = true
                    digits++
                }
            }
            // A group separator is dropped by the engine: `0,123` would become 123.
            ',' -> if (digits == 0 || decimal || ended) numeric = false else if (startsWithZero) paddedWithZero = true
            '.' -> if (decimal || ended) numeric = false else decimal = true
            '+', '-' -> if (digits > 0 || decimal || plus || ended) numeric = false else plus = char == '+'
            ' ' -> if (digits > 0 || decimal || plus) ended = true
            else -> numeric = false
        }
    }

    private fun endField() {
        val losesCharacters = paddedWithZero ||
            (!decimal && (digits > MAX_EXACT_DIGITS || (plus && digits >= MIN_PHONE_DIGITS)))
        if (numeric && losesCharacters && column < MAX_COLUMNS) columns.set(column)
        fieldStarted = false
        insideQuotes = false
        quoteClosed = false
        plus = false
        numeric = true
        ended = false
        decimal = false
        digits = 0
        startsWithZero = false
        paddedWithZero = false
    }

    companion object {
        private const val QUOTE = '"'

        /** Integers with more digits are not exact in a `Double` and are shown as `1.23E+15`. */
        private const val MAX_EXACT_DIGITS = 15

        /** Shorter signed values (`+5`) are differences to calculate with, not phone numbers. */
        private const val MIN_PHONE_DIGITS = 8

        /** The engine's sheet width. */
        private const val MAX_COLUMNS = 16_384

        /** Zero-based column indices in ascending order. */
        fun find(reader: Reader, separator: Char): List<Int> {
            val scanner = NumberLikeTextColumns(separator)
            reader.forEachChar(scanner::accept)
            scanner.endField()
            return generateSequence(scanner.columns.nextSetBit(0)) { scanner.columns.nextSetBit(it + 1) }
                .takeWhile { it >= 0 }
                .toList()
        }
    }
}

/** Reads in blocks: a `Reader` locks on every single-character read, which is slow for large files. */
internal inline fun Reader.forEachChar(action: (Char) -> Unit) {
    val buffer = CharArray(16 * 1024)
    while (true) {
        val count = read(buffer)
        if (count < 0) return
        for (index in 0 until count) action(buffer[index])
    }
}
