package com.libreproject.feature.editorshell

import com.libreproject.core.model.UnoArgValue

/**
 * Cell input the engine would turn into a number although that loses characters: phone numbers and
 * codes with leading zeros, `+82…`, and integers longer than a `Double` can hold. Giving the cell
 * the "Text" format before the input ends keeps them as typed. An apostrophe in front would not do:
 * a cell that already has the "Text" format stores it as part of the value.
 */
internal object CellTextEntry {
    // [0-9], not \d: Android's regular expressions also match the digits of other scripts with \d.
    private const val LONG_NUMBER = "[0-9]{16,}|\\+[0-9]{8,}"
    private val COMPLETE = Regex("0[0-9]+|$LONG_NUMBER")
    private val WHILE_TYPING = Regex("0[0-9]{2,}|$LONG_NUMBER")

    /** `NF_STANDARD_FORMAT_TEXT`, the engine's fixed index of the "Text" (`@`) number format. */
    val TEXT_FORMAT_ARGS = mapOf("NumberFormatValue" to UnoArgValue.Int32(100))

    fun isTextWhenComplete(input: String): Boolean = COMPLETE.matches(input)

    /** Stricter than [isTextWhenComplete]: `09` may still become `09:30` or `09/01`. */
    fun isTextWhileTyping(input: String): Boolean = WHILE_TYPING.matches(input)

    /** The "Text" format would apply to every selected cell, not only to the one being edited. */
    fun isSingleCell(addressLabel: String): Boolean = ':' !in addressLabel

    private val CELL = Regex("\\$?([A-Z]{1,3})\\$?([0-9]{1,7})")

    /** A cell or a range of cells that every sheet has (up to `XFD1048576`); names and other sheets are not. */
    fun isCellReference(input: String): Boolean = input.uppercase().split(':').let { ends ->
        ends.size <= 2 && ends.all { end ->
            val (letters, digits) = CELL.matchEntire(end)?.destructured ?: return@all false
            letters.fold(0) { column, letter -> column * 26 + (letter - 'A' + 1) } <= 16_384 && digits.toInt() in 1..1_048_576
        }
    }
}

/**
 * Follows the text the engine reports for the current cell and tells once per input when it needs
 * the "Text" format. Moving onto a cell reports its content the same way, so only text that grew
 * out of the previous one while the user was typing counts.
 */
internal class CellTypingTracker {
    private var cell: Any? = null
    private var textOnEntry = ""
    private var lastText = ""
    private var typed = false
    private var handled = false

    fun onTyped() {
        typed = true
    }

    /** [cell] identifies the cell across sheets and documents; [isCaretVisible] means a cell is being edited. */
    fun needsTextFormat(cell: Any, text: String, isCaretVisible: Boolean): Boolean {
        if (cell != this.cell) {
            this.cell = cell
            textOnEntry = text
            lastText = text
            typed = false
            handled = false
            return false
        }
        val grew = text.length > lastText.length && text.startsWith(lastText)
        lastText = text
        if (text.isEmpty()) handled = false
        if (handled || !grew || text == textOnEntry || !(typed || isCaretVisible)) return false
        handled = CellTextEntry.isTextWhileTyping(text)
        return handled
    }
}
