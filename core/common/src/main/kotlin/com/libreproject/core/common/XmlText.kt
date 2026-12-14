package com.libreproject.core.common

import org.w3c.dom.Document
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

    /** Parses [bytes] into a DOM [Document] with DTDs and external entities strictly disabled (XXE-safe). */
    fun parseDocument(bytes: ByteArray, namespaceAware: Boolean = true): Document {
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
}
