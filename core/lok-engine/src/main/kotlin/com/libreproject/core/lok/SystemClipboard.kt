package com.libreproject.core.lok

import com.libreproject.core.common.XmlText
import java.io.InputStream
import java.util.Base64

/** The clipboard shared with other apps. The engine has one of its own per document view. */
interface SystemClipboard {
    /** Replaces the content; [token] comes back from [read] as long as nothing else was copied. */
    suspend fun write(copy: ClipboardCopy, token: String)

    /** `null` when it is empty or may not be read. */
    suspend fun read(): ClipboardContent?

    /** For tests of everything else. */
    object None : SystemClipboard {
        override suspend fun write(copy: ClipboardCopy, token: String) = Unit
        override suspend fun read(): ClipboardContent? = null
    }
}

sealed interface ClipboardCopy {
    data class Text(val text: String, val html: String?) : ClipboardCopy
    class PngImage(val bytes: ByteArray) : ClipboardCopy

    /** Too much for Android's clipboard: only the document it was copied in can paste it. */
    data object TooLarge : ClipboardCopy
}

class ClipboardContent(
    /** Set by [SystemClipboard.write]; `null` for what another app copied. */
    val token: String?,
    val text: String?,
    val html: String?,
    val image: Image?,
) {
    class Image(val extension: String, val open: () -> InputStream?)

    companion object {
        /** Image formats the engine can insert, by MIME type. */
        val IMAGE_EXTENSIONS = mapOf(
            "image/png" to "png",
            "image/jpeg" to "jpg",
            "image/gif" to "gif",
            "image/webp" to "webp",
            "image/bmp" to "bmp",
            "image/svg+xml" to "svg",
        )
    }
}

/** Translates between what the engine and what other apps put on a clipboard. */
internal object ClipboardFormats {
    const val PLAIN_TEXT = "text/plain;charset=utf-8"
    const val HTML = "text/html"

    /** Clipboard content crosses process borders in one transaction of at most 1 MB, two bytes per character. */
    const val MAX_CHARS = 200_000

    private const val EMBEDDED_PNG = "\"data:image/png;base64,"

    /**
     * What to hand to other apps for a selection, or `null` when nothing is selected. A selected
     * picture has no text; the engine then wraps the picture into the [html].
     */
    fun copyOf(text: String?, html: String?): ClipboardCopy? {
        if (text.isNullOrEmpty()) {
            if (html.isNullOrEmpty()) return null
            val start = html.indexOf(EMBEDDED_PNG)
            if (start >= 0) {
                val base64 = html.substring(start + EMBEDDED_PNG.length).substringBefore('"')
                return ClipboardCopy.PngImage(Base64.getMimeDecoder().decode(base64))
            }
        }
        val plain = text.orEmpty()
        return when {
            plain.length > MAX_CHARS -> ClipboardCopy.TooLarge
            // The text alone still fits: better without its formatting than not at all.
            plain.length + (html?.length ?: 0) > MAX_CHARS -> ClipboardCopy.Text(plain, html = null)
            else -> ClipboardCopy.Text(plain, html)
        }
    }

    /**
     * [html] in plain ASCII: other apps hand it over as text, so a charset it names may not be the
     * one it is passed to the engine in.
     */
    fun toAsciiHtml(html: String): String {
        if (html.all { it.code < 0x80 }) return html
        return buildString(html.length + html.length / 2) {
            var index = 0
            while (index < html.length) {
                val codePoint = html.codePointAt(index)
                if (codePoint < 0x80) append(codePoint.toChar()) else append("&#").append(codePoint).append(';')
                index += Character.charCount(codePoint)
            }
        }
    }

    /** Whether Calc would ask how to split [text] into cells, in a dialog this app does not have. */
    fun spansCells(text: String): Boolean = text.trimEnd('\r', '\n').contains('\n')

    /** Lines and tabs of [text] as the rows and cells of an HTML table. */
    fun toHtmlTable(text: String): String = buildString {
        append("<html><body><table>")
        text.trimEnd('\r', '\n').lineSequence().forEach { line ->
            append("<tr>")
            line.split('\t').forEach { cell -> append("<td>").append(XmlText.escapeText(cell)).append("</td>") }
            append("</tr>")
        }
        append("</table></body></html>")
    }
}
