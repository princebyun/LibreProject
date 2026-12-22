package com.libreproject.core.data

import com.libreproject.core.common.BoundedInputStream
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.XmlText.byLocalName
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.model.DocumentHeading
import org.xml.sax.Attributes
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Reads the headings of an `.odt` and works out how the engine gets to each one.
 *
 * The engine looks a heading up by its text and takes the first with that text, those in frames
 * before those in the body. One that starts like "1." is looked up by chapter number first, which
 * can be another heading. A heading it would miss is reached by searching for its paragraph instead.
 */
internal object OdtOutlineParser {

    fun read(file: File): List<DocumentHeading> = ZipFile(file).use { zip ->
        val content = zip.getEntry(CONTENT) ?: throw IOException("The document has no $CONTENT")
        val collector = HeadingCollector()
        BoundedInputStream(zip.getInputStream(content), ZipReadLimits.PACKAGE_LIMITS.maxEntryBytes, CONTENT)
            .use { XmlText.parseEvents(it, collector) }
        reachableHeadings(collector.headings)
    }

    private fun reachableHeadings(found: List<FoundHeading>): List<DocumentHeading> {
        val (inFrames, inBody) = found.partition { it.inFrame }
        val byText = (inFrames + inBody).groupBy { it.text }
        return found.mapNotNull { heading ->
            val sameText = byText.getValue(heading.text)
            val foundByText = !startsWithNumber(heading.text) && sameText.first() === heading
            val sameTextBefore = when {
                heading.isHidden -> return@mapNotNull null
                // The file does not tell in which order the engine keeps its frames.
                heading.inFrame -> if (foundByText && sameText.count { it.inFrame } == 1) null else return@mapNotNull null
                foundByText -> null
                // Without a search that finds it, asking by text is the closest there is.
                else -> heading.sameTextBefore?.takeIf { it <= MAX_SAME_TEXT_BEFORE }
            }
            DocumentHeading(
                level = heading.level,
                title = heading.text.trim().replace(WHITESPACE, " "),
                text = heading.text,
                sameTextBefore = sameTextBefore,
            )
        }
    }

    /** What the engine takes for a chapter number: digits, or nothing, before the first period. */
    private fun startsWithNumber(text: String): Boolean =
        '.' in text && text.substringBefore('.').all { it in '0'..'9' }

    private class FoundHeading(
        val level: Int,
        val text: String,
        val inFrame: Boolean,
        val isHidden: Boolean,
        /** `null` when a search for [text] would not find this paragraph. */
        val sameTextBefore: Int?,
    )

    private class Paragraph(
        /** `null` for body text. */
        val level: Int?,
        val drawDepth: Int,
        val isHidden: Boolean,
    ) {
        val text = StringBuilder()

        /** Every character of the paragraph is in [text], and nothing else. */
        var isPlain = true
        var dropsSpace = true
    }

    private class HeadingCollector : XmlText.EventHandler() {
        val headings = mutableListOf<FoundHeading>()

        /** How many visible body paragraphs had each text so far. */
        private val seenTexts = HashMap<String, Int>()

        /** A paragraph can hold a frame with paragraphs of its own. */
        private val paragraphs = ArrayDeque<Paragraph>()
        private val hiddenSections = ArrayDeque<Boolean>()
        private var drawDepth = 0
        private var skipDepth = 0

        /** The paragraph text belongs to now; not the one around a frame while inside that frame. */
        private fun current(): Paragraph? = paragraphs.lastOrNull()?.takeIf { it.drawDepth == drawDepth }

        override fun startElement(uri: String, localName: String, qName: String?, attributes: Attributes) {
            if (skipDepth > 0) {
                skipDepth++
                return
            }
            when (uri) {
                TEXT_NS -> startTextElement(localName, attributes)
                DRAW_NS -> {
                    // Any other frame hangs on the paragraph without a character in it.
                    if (attributes.byLocalName("anchor-type") == "as-char") current()?.isPlain = false
                    drawDepth++
                }
                OFFICE_NS -> if (localName == "annotation") skipDepth = 1
                else -> current()?.isPlain = false
            }
        }

        private fun startTextElement(localName: String, attributes: Attributes) {
            when (localName) {
                "tracked-changes", "ruby-text", "number" -> skipDepth = 1
                "note" -> {
                    current()?.isPlain = false
                    skipDepth = 1
                }
                "section" -> hiddenSections.addLast(
                    attributes.byLocalName("display") == "none" || attributes.byLocalName("is-hidden") == "true",
                )
                "p" -> startParagraph(level = null)
                "h" -> startParagraph(attributes.byLocalName("outline-level")?.toIntOrNull()?.coerceAtLeast(1) ?: 1)
                "s" -> current()?.let {
                    val count = attributes.byLocalName("c")?.toIntOrNull() ?: 1
                    it.text.append(" ".repeat(count.coerceIn(0, MAX_SEARCHED_LENGTH)))
                    it.dropsSpace = false
                }
                "tab" -> current()?.let {
                    it.text.append('\t')
                    it.dropsSpace = false
                }
                "line-break" -> current()?.let {
                    it.text.append('\n')
                    it.isPlain = false
                    it.dropsSpace = false
                }
                !in WITHOUT_CHARACTERS -> current()?.isPlain = false
            }
        }

        private fun startParagraph(level: Int?) {
            paragraphs.addLast(Paragraph(level, drawDepth, isHidden = hiddenSections.any { it }))
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skipDepth > 0) return
            val paragraph = current() ?: return
            for (i in start until start + length) {
                val isSpace = ch[i] == ' ' || ch[i] == '\t' || ch[i] == '\n' || ch[i] == '\r'
                // OpenDocument writes further spaces as elements; these are only line breaks of the file.
                if (isSpace && paragraph.dropsSpace) continue
                paragraph.text.append(if (isSpace) ' ' else ch[i])
                paragraph.dropsSpace = isSpace
            }
        }

        override fun endElement(uri: String, localName: String, qName: String?) {
            if (skipDepth > 0) {
                skipDepth--
                return
            }
            when {
                uri == DRAW_NS -> drawDepth--
                uri != TEXT_NS -> Unit
                localName == "section" -> hiddenSections.removeLastOrNull()
                localName == "p" || localName == "h" -> paragraphs.removeLastOrNull()?.let(::finish)
            }
        }

        private fun finish(paragraph: Paragraph) {
            val text = paragraph.text.toString()
            if (text.isBlank()) return
            val inFrame = paragraph.drawDepth > 0
            val isSearchable = paragraph.isPlain && !inFrame && !paragraph.isHidden &&
                text.length <= MAX_SEARCHED_LENGTH && SOFT_HYPHEN !in text
            val before = if (isSearchable) seenTexts[text] ?: 0 else null
            if (before != null) seenTexts[text] = before + 1
            if (paragraph.level != null) {
                headings += FoundHeading(paragraph.level, text, inFrame, paragraph.isHidden, before)
            }
        }
    }

    private const val CONTENT = "content.xml"
    private const val TEXT_NS = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    private const val DRAW_NS = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
    private const val OFFICE_NS = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"

    /** The engine's search leaves it out of the text it compares. */
    private const val SOFT_HYPHEN = '\u00AD'
    private const val MAX_SEARCHED_LENGTH = 500

    /** Each one costs a search. */
    private const val MAX_SAME_TEXT_BEFORE = 200
    private val WHITESPACE = Regex("\\s+")

    /** Elements that add no character of their own; any other stands for one the file does not show. */
    private val WITHOUT_CHARACTERS = setOf(
        "span",
        "a",
        "ruby",
        "ruby-base",
        "bookmark",
        "bookmark-start",
        "bookmark-end",
        "reference-mark-start",
        "reference-mark-end",
        "change-start",
        "change-end",
        "soft-page-break",
    )
}
