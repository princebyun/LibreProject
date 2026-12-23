package com.libreproject.core.data

import com.libreproject.core.common.XmlText
import com.libreproject.core.common.XmlText.byLocalName
import com.libreproject.core.model.ReadingParagraph
import com.libreproject.core.model.ReadingParagraph.Role
import com.libreproject.core.model.ReadingText
import org.xml.sax.Attributes
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Reads the text of an `.odt` paragraph by paragraph. What hangs on a paragraph (notes, text boxes,
 * pictures) comes right after it. Comments, deleted text, hidden sections, headers and footers are
 * left out; the file does not hold the numbers of numbered lists and headings.
 */
internal object OdtReadingParser {

    fun read(
        file: File,
        maxParagraphs: Int = MAX_PARAGRAPHS,
        maxCharacters: Int = MAX_CHARACTERS,
    ): ReadingText = ZipFile(file).use { zip ->
        val collector = ParagraphCollector(maxParagraphs, maxCharacters)
        if (!zip.parsePart(OdfContent.PATH, collector)) throw IOException("The document has no ${OdfContent.PATH}")
        collector.result()
    }

    /** [depth] tells what is inside a frame or note from what is around it. */
    private class Paragraph(val role: Role, val depth: Int) {
        val text = StringBuilder()

        fun isEmpty(): Boolean = role != Role.Picture && text.isBlank()
    }

    private class Table(val depth: Int) {
        var row = 0
        var column = 0
    }

    private class ListItem(val depth: Int) {
        /** Only the first paragraph of an item has its bullet or number. */
        var isStarted = false
    }

    private class Note(val isEndnote: Boolean) {
        val label = StringBuilder()
    }

    private class Frame {
        var hasImage = false
        var isDescribed = false
    }

    private class ParagraphCollector(
        private val maxParagraphs: Int,
        private val maxCharacters: Int,
    ) : XmlText.EventHandler() {
        /** In the order they begin, so that a paragraph comes before what hangs on it. */
        private val found = ArrayList<Paragraph>()
        private val open = ArrayDeque<Paragraph>()
        private val tables = ArrayDeque<Table>()
        private val listItems = ArrayDeque<ListItem>()
        private val frames = ArrayDeque<Frame>()
        private var note: Note? = null
        private var isInCitation = false
        private var depth = 0
        private var skipDepth = 0
        private var characterCount = 0
        private var isTruncated = false

        fun result(): ReadingText = ReadingText(
            paragraphs = found.filterNot { it.isEmpty() }.flatMap { paragraph ->
                pieces(paragraph.text.trim().toString()).map { ReadingParagraph(it, paragraph.role) }
            },
            isTruncated = isTruncated,
        )

        private fun current(): Paragraph? = open.lastOrNull()?.takeIf { it.depth == depth }

        override fun startElement(uri: String, localName: String, qName: String?, attributes: Attributes) {
            if (skipDepth > 0) {
                skipDepth++
                return
            }
            when (uri) {
                OdfContent.TEXT_NS -> startTextElement(localName, attributes)
                OdfContent.TABLE_NS -> startTableElement(localName, attributes)
                OdfContent.DRAW_NS -> {
                    depth++
                    if (localName == "frame") frames.addLast(Frame())
                    if (localName == "image") frames.lastOrNull()?.hasImage = true
                }
                OdfContent.SVG_NS -> if (localName == "title" || localName == "desc") {
                    frames.lastOrNull()?.isDescribed = true
                    begin(Role.Picture)
                }
                OdfContent.OFFICE_NS -> if (localName == "annotation" || localName == "forms") skipDepth = 1
            }
        }

        private fun startTextElement(localName: String, attributes: Attributes) {
            when (localName) {
                "tracked-changes", "ruby-text", "number", "script" -> skipDepth = 1
                "section" -> if (attributes.isHiddenSection()) skipDepth = 1
                "p" -> begin(roleOfText())
                "h" -> begin(noteRole() ?: Role.Heading(attributes.byLocalName("outline-level")?.toIntOrNull()?.coerceAtLeast(1) ?: 1))
                "list-item" -> listItems.addLast(ListItem(depth))
                "note" -> {
                    depth++
                    note = Note(isEndnote = attributes.byLocalName("note-class") == "endnote")
                }
                "note-citation" -> isInCitation = true
                "s", "tab" -> current()?.let(::appendSpace)
                "line-break" -> current()?.text?.append('\n')
            }
        }

        private fun startTableElement(localName: String, attributes: Attributes) {
            when (localName) {
                "table" -> tables.addLast(Table(depth))
                "table-row" -> tables.lastOrNull()?.let {
                    it.row++
                    it.column = 0
                }
                "table-cell", "covered-table-cell" -> tables.lastOrNull()?.let { it.column++ }
            }
        }

        private fun noteRole(): Role? = note?.let { Role.Note(it.label.toString().trim(), it.isEndnote) }

        private fun roleOfText(): Role {
            noteRole()?.let { return it }
            tables.lastOrNull()?.takeIf { it.depth == depth }?.let { return Role.TableCell(it.row, it.column) }
            val item = listItems.lastOrNull()?.takeIf { it.depth == depth && !it.isStarted } ?: return Role.Body
            item.isStarted = true
            return Role.ListItem
        }

        private fun begin(role: Role) {
            open.addLast(add(role))
        }

        private fun add(role: Role): Paragraph {
            if (found.size >= maxParagraphs) truncate()
            return Paragraph(role, depth).also(found::add)
        }

        private fun truncate(): Nothing {
            isTruncated = true
            stop()
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skipDepth > 0) return
            if (isInCitation) {
                note?.label?.append(ch, start, length)
                return
            }
            val paragraph = current() ?: return
            for (i in start until start + length) {
                when (val char = ch[i]) {
                    ' ', '\t', '\n', '\r' -> appendSpace(paragraph)
                    else -> {
                        if (characterCount >= maxCharacters) truncate()
                        characterCount++
                        paragraph.text.append(char)
                    }
                }
            }
        }

        private fun appendSpace(paragraph: Paragraph) {
            val last = paragraph.text.lastOrNull() ?: return
            if (last != ' ' && last != '\n') paragraph.text.append(' ')
        }

        override fun endElement(uri: String, localName: String, qName: String?) {
            if (skipDepth > 0) {
                skipDepth--
                return
            }
            when (uri) {
                OdfContent.TEXT_NS -> when (localName) {
                    "p", "h" -> finish()
                    "list-item" -> listItems.removeLastOrNull()
                    "note-citation" -> isInCitation = false
                    "note" -> {
                        depth--
                        note = null
                    }
                }
                OdfContent.TABLE_NS -> if (localName == "table") tables.removeLastOrNull()
                OdfContent.DRAW_NS -> {
                    if (localName == "frame") {
                        val frame = frames.removeLastOrNull()
                        if (frame != null && frame.hasImage && !frame.isDescribed) add(Role.Picture)
                    }
                    depth--
                }
                OdfContent.SVG_NS -> if (localName == "title" || localName == "desc") finish()
            }
        }

        private fun finish() {
            val paragraph = open.removeLastOrNull() ?: return
            // Empty lines do not use up the limit.
            if (found.lastOrNull() === paragraph && paragraph.isEmpty()) found.removeAt(found.lastIndex)
        }
    }

    /** [text] in parts short enough to lay out, cut between words. */
    private fun pieces(text: String): List<String> = buildList {
        var start = 0
        while (text.length - start > MAX_PIECE) {
            val end = start + MAX_PIECE
            val space = text.lastIndexOf(' ', end)
            val cut = when {
                space > start -> space
                text[end - 1].isHighSurrogate() -> end - 1
                else -> end
            }
            add(text.substring(start, cut))
            start = if (cut == space) cut + 1 else cut
        }
        add(text.substring(start))
    }

    private const val MAX_PARAGRAPHS = 20_000
    private const val MAX_CHARACTERS = 2_000_000
    private const val MAX_PIECE = 4_000
}
