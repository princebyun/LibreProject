package com.libreproject.core.model

/** One recorded change of a Writer document. The engine never gives [id] to another change. */
data class TrackedChange(
    val id: Long,
    val kind: Kind,
    val author: String,
    val dateTime: String,
    /** The changed words, shortened by the engine; blank when it names none. */
    val excerpt: String,
) {
    enum class Kind { INSERTED, DELETED, FORMATTED, PARAGRAPH, TABLE, OTHER }
}
