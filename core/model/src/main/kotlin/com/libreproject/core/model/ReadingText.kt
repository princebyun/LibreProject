package com.libreproject.core.model

/** One paragraph of a Writer document, for reading it as plain text. */
data class ReadingParagraph(
    /** Empty only for a picture without a description. */
    val text: String,
    val role: Role = Role.Body,
) {
    sealed interface Role {
        data object Body : Role

        /** [level] is 1 for the highest. */
        data class Heading(val level: Int) : Role
        data object ListItem : Role

        /** Both count from 1. */
        data class TableCell(val row: Int, val column: Int) : Role

        /** [label] is the mark in the text the note belongs to. */
        data class Note(val label: String, val isEndnote: Boolean) : Role
        data object Picture : Role
    }
}

/** The text of a document in reading order. */
data class ReadingText(
    val paragraphs: List<ReadingParagraph> = emptyList(),
    /** The document is longer than what is read of it. */
    val isTruncated: Boolean = false,
)
