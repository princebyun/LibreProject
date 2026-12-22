package com.libreproject.core.lok

/** The text of a Writer comment, which the engine sends only as simple HTML (paragraphs, runs, links). */
internal object CommentHtml {
    private val IGNORED_BLOCKS = Regex("(?is)<(style|script|head)\\b.*?</\\1>")
    private val LINE_ENDS = Regex("(?i)<br\\s*/?>|</(p|div|li)>")
    private val TAGS = Regex("(?s)<[^>]*>")
    private val ENTITY = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to "\u00A0")

    fun toPlainText(html: String): String {
        // Line breaks between the tags are layout of the HTML, not of the comment.
        val lines = html.replace(IGNORED_BLOCKS, "").replace(Regex("[\\r\\n]+"), "").replace(LINE_ENDS, "\n")
        // Entities last, so an escaped "&lt;b&gt;" in the comment is not taken for a tag.
        return lines.replace(TAGS, "").replace(ENTITY) { decode(it) }.trim()
    }

    private fun decode(entity: MatchResult): String {
        val name = entity.groupValues[1]
        val code = when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
            name.startsWith("#") -> name.drop(1).toIntOrNull()
            else -> return NAMED[name] ?: entity.value
        }
        return if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else entity.value
    }
}
