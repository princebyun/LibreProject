package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import org.w3c.dom.Element
import java.io.File

/**
 * Extracts authentic slide speaker notes from `.odp`/`.otp` (`<presentation:notes>`) and
 * `.pptx`/`.ppsx` (`ppt/notesSlides/notesSlide*.xml`) archives using [BoundedZipReader]
 * so Presenter Console notes reflect what is stored in the presentation document.
 */
internal object PresentationNotesParser {

    fun read(file: File): Map<Int, String> {
        if (!file.isFile || file.length() == 0L) return emptyMap()
        val ext = file.extension.lowercase()
        return runCatching {
            when (ext) {
                "odp", "otp" -> readOdpNotes(file)
                "pptx", "ppsx", "potx" -> readPptxNotes(file)
                else -> emptyMap()
            }
        }.getOrDefault(emptyMap())
    }

    private fun readOdpNotes(file: File): Map<Int, String> {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
            name == "content.xml"
        }
        val xmlBytes = entries["content.xml"] ?: return emptyMap()
        val doc = parseXml(xmlBytes)
        val pages = doc.getElementsByTagNameNS("*", "page")
        val notesBySlide = linkedMapOf<Int, String>()
        for (slideIdx in 0 until pages.length) {
            val pageEl = pages.item(slideIdx) as? Element ?: continue
            val notesNodes = pageEl.getElementsByTagNameNS("*", "notes")
            val notesEl = notesNodes.item(0) as? Element ?: continue
            val text = extractOdpNotesText(notesEl)
            if (text.isNotEmpty()) {
                notesBySlide[slideIdx] = text
            }
        }
        return notesBySlide
    }

    private fun extractOdpNotesText(notesEl: Element): String {
        val frames = notesEl.getElementsByTagNameNS("*", "frame")
        val paragraphs = mutableListOf<String>()
        var foundExplicitNotesFrame = false

        for (i in 0 until frames.length) {
            val frame = frames.item(i) as? Element ?: continue
            val presClass = frame.getAttributeNS("*", "class")
                .ifBlank { frame.getAttribute("presentation:class") }
                .lowercase()
            if (presClass == "notes") {
                foundExplicitNotesFrame = true
                collectParagraphs(frame, setOf("p", "h"), paragraphs)
            }
        }
        if (!foundExplicitNotesFrame) {
            for (i in 0 until frames.length) {
                val frame = frames.item(i) as? Element ?: continue
                val presClass = frame.getAttributeNS("*", "class")
                    .ifBlank { frame.getAttribute("presentation:class") }
                    .lowercase()
                if (presClass == "page" || presClass == "header" || presClass == "footer" || presClass == "date-time" || presClass == "page-number") {
                    continue
                }
                collectParagraphs(frame, setOf("p", "h"), paragraphs)
            }
        }
        return paragraphs.joinToString("\n").trim()
    }

    private fun readPptxNotes(file: File): Map<Int, String> {
        val entries = BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
            (name.startsWith("ppt/slides/_rels/slide") && name.endsWith(".xml.rels")) ||
                (name.startsWith("ppt/notesSlides/notesSlide") && name.endsWith(".xml"))
        }
        if (entries.isEmpty()) return emptyMap()

        val notesBySlide = linkedMapOf<Int, String>()
        val slideRelEntries = entries.keys
            .filter { it.startsWith("ppt/slides/_rels/slide") && it.endsWith(".xml.rels") }
            .sortedBy { extractTrailingNumber(it.substringAfterLast('/').removeSuffix(".xml.rels")) }

        for (relPath in slideRelEntries) {
            val slideNum = extractTrailingNumber(relPath.substringAfterLast('/').removeSuffix(".xml.rels"))
            if (slideNum <= 0) continue
            val relDoc = parseXml(entries.getValue(relPath))
            val relationships = relDoc.getElementsByTagNameNS("*", "Relationship")
            var notesTarget: String? = null
            for (i in 0 until relationships.length) {
                val rel = relationships.item(i) as? Element ?: continue
                val type = rel.getAttribute("Type")
                val target = rel.getAttribute("Target")
                if (type.endsWith("/notesSlide") && target.isNotBlank()) {
                    notesTarget = resolvePptxRelativeTarget(target)
                    break
                }
            }
            val notesXml = notesTarget?.let { entries[it] } ?: continue
            val text = extractPptxNotesText(parseXml(notesXml))
            if (text.isNotEmpty()) {
                notesBySlide[slideNum - 1] = text
            }
        }
        return notesBySlide
    }

    private fun extractPptxNotesText(doc: org.w3c.dom.Document): String {
        val shapes = doc.getElementsByTagNameNS("*", "sp")
        val paragraphs = mutableListOf<String>()
        for (i in 0 until shapes.length) {
            val shape = shapes.item(i) as? Element ?: continue
            val phNodes = shape.getElementsByTagNameNS("*", "ph")
            val phType = (phNodes.item(0) as? Element)?.getAttribute("type").orEmpty().lowercase()
            if (phType == "sldimg" || phType == "sldnum" || phType == "hdr" || phType == "ftr" || phType == "dt") {
                continue
            }
            val pNodes = shape.getElementsByTagNameNS("*", "p")
            for (p in 0 until pNodes.length) {
                val pEl = pNodes.item(p) as? Element ?: continue
                val line = extractPptxParagraphText(pEl).trim()
                if (line.isNotEmpty()) paragraphs += line
            }
        }
        return paragraphs.joinToString("\n").trim()
    }

    /** Preserves explicit `<a:br/>` line breaks inside PPTX notes paragraphs (#54). */
    private fun extractPptxParagraphText(pEl: Element): String {
        val sb = StringBuilder()
        fun walk(node: org.w3c.dom.Node) {
            when (node.nodeType) {
                org.w3c.dom.Node.ELEMENT_NODE -> {
                    val local = node.localName ?: node.nodeName.substringAfter(':')
                    when (local) {
                        "br" -> sb.append('\n')
                        "tab" -> sb.append('\t')
                        "t" -> sb.append(node.textContent.orEmpty())
                        else -> {
                            val children = node.childNodes
                            for (i in 0 until children.length) walk(children.item(i))
                        }
                    }
                }
            }
        }
        walk(pEl)
        return sb.toString()
    }

    private fun resolvePptxRelativeTarget(target: String): String {
        val cleaned = target.trim().replace('\\', '/')
        return when {
            cleaned.startsWith("../") -> "ppt/${cleaned.removePrefix("../")}"
            cleaned.startsWith("/") -> cleaned.removePrefix("/")
            cleaned.startsWith("ppt/") -> cleaned
            else -> "ppt/slides/$cleaned"
        }
    }

    private fun extractTrailingNumber(name: String): Int =
        name.takeLastWhile { it.isDigit() }.toIntOrNull() ?: -1

    private fun collectParagraphs(el: Element, localNames: Set<String>, out: MutableList<String>) {
        val children = el.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            val local = child.localName ?: child.nodeName.substringAfter(':')
            if (local in localNames) {
                val text = extractOdfInlineText(child).trim()
                if (text.isNotEmpty()) out += text
            } else {
                collectParagraphs(child, localNames, out)
            }
        }
    }

    /** Preserves `<text:line-break/>`, `<text:tab/>`, and `<text:s text:c="N"/>` inside ODP notes (#54). */
    private fun extractOdfInlineText(node: org.w3c.dom.Node): String {
        val sb = StringBuilder()
        fun walk(cur: org.w3c.dom.Node) {
            when (cur.nodeType) {
                org.w3c.dom.Node.TEXT_NODE, org.w3c.dom.Node.CDATA_SECTION_NODE -> sb.append(cur.nodeValue.orEmpty())
                org.w3c.dom.Node.ELEMENT_NODE -> {
                    val local = cur.localName ?: cur.nodeName.substringAfter(':')
                    when (local) {
                        "line-break" -> sb.append('\n')
                        "tab" -> sb.append('\t')
                        "s" -> {
                            val count = (cur as? Element)?.let { el ->
                                el.getAttributeNS("*", "c").ifBlank { el.getAttribute("text:c") }.toIntOrNull()
                            }?.coerceIn(1, 64) ?: 1
                            repeat(count) { sb.append(' ') }
                        }
                        else -> {
                            val kids = cur.childNodes
                            for (i in 0 until kids.length) walk(kids.item(i))
                        }
                    }
                }
            }
        }
        walk(node)
        return sb.toString()
    }

    private fun parseXml(bytes: ByteArray): org.w3c.dom.Document =
        XmlText.parseDocument(bytes, namespaceAware = true)
}
