package com.libreproject.core.common

import org.w3c.dom.Document
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Shared XML escaping, entity unescaping, and XXE-hardened DOM parsing helpers used across
 * `core:data` and `core:lok-engine`.
 */
object XmlText {

    private val NUMERIC_ENTITY_REGEX = Regex("""&#(?:x([0-9A-Fa-f]+)|(\d+));""")

    fun escapeAttr(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    fun escapeText(value: String): String =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    /** Unescapes standard XML named and numeric character entities (resolving `&amp;` last). */
    fun unescape(value: String): String {
        if ('&' !in value) return value
        val numericResolved = NUMERIC_ENTITY_REGEX.replace(value) { match ->
            val hex = match.groupValues[1]
            val dec = match.groupValues[2]
            val codePoint = if (hex.isNotEmpty()) hex.toIntOrNull(16) else dec.toIntOrNull(10)
            if (codePoint != null && Character.isValidCodePoint(codePoint)) {
                String(Character.toChars(codePoint))
            } else {
                match.value
            }
        }
        return numericResolved
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }

    /**
     * Parses [bytes] into a DOM [Document] with DTDs and external entities strictly disabled (XXE-safe).
     *
     * A document declaring a DTD is refused before parsing: Android's DocumentBuilderFactory rejects
     * the feature switches below (so they only take effect on the JVM), and its parser would still
     * expand internal entities ("billion laughs"). ODF/OOXML parts never carry a DOCTYPE.
     */
    fun parseDocument(bytes: ByteArray, namespaceAware: Boolean = true): Document {
        if (declaresDoctype(bytes)) throw SAXException("XML with a DOCTYPE declaration is not accepted")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = namespaceAware
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            isXIncludeAware = false
            isExpandEntityReferences = false
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    internal fun declaresDoctype(bytes: ByteArray): Boolean {
        val utf16 = bytes.size >= 2 &&
            ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) || (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))
        // Latin-1 maps every byte to one char, so ASCII markup is found in any ASCII-compatible encoding.
        val text = String(bytes, if (utf16) Charsets.UTF_16 else Charsets.ISO_8859_1)
        return text.contains("<!DOCTYPE", ignoreCase = true)
    }
}
