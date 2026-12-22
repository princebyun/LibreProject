package com.libreproject.core.model

/** One heading of a Writer document. */
data class DocumentHeading(
    /** 1 for the highest level. */
    val level: Int,
    val title: String,
    /** The heading's exact text, which the engine is asked for. */
    val text: String,
    /**
     * `null` when the engine finds this heading by [text] alone. Otherwise asking for it leads to
     * another one, and this many paragraphs before it have the same text.
     */
    val sameTextBefore: Int? = null,
)

/** The headings the navigator lists, as they were when last read. */
data class DocumentOutlineState(
    val headings: List<DocumentHeading> = emptyList(),
    val status: Status = Status.LOADING,
) {
    enum class Status { LOADING, READY, FAILED }
}
