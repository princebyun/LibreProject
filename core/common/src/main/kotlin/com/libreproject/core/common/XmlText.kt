package com.libreproject.core.common

import org.w3c.dom.Document
import org.xml.sax.Attributes
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.InputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.SAXParserFactory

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
     * expand internal entities ("billion laughs"). Of all documents only formulas saved by
     * OpenOffice.org carry one.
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

    /**
     * Calls [onElement] for every start tag of [bytes] in order, with its local name and attributes,
     * without building a document: for parts too large for a DOM. Refuses a DOCTYPE like [parseDocument].
     */
    fun forEachElement(bytes: ByteArray, onElement: (localName: String, attributes: Attributes) -> Unit) {
        if (declaresDoctype(bytes)) throw SAXException("XML with a DOCTYPE declaration is not accepted")
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(
            ByteArrayInputStream(bytes),
            object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String, qName: String?, attributes: Attributes) =
                    onElement(localName, attributes)
            },
        )
    }

    /** SAX callbacks for [parseEvents], comments included; refuses a DOCTYPE like [parseDocument]. */
    abstract class EventHandler : DefaultHandler2() {
        final override fun startDTD(name: String?, publicId: String?, systemId: String?): Nothing =
            throw SAXException("XML with a DOCTYPE declaration is not accepted")
    }

    /** Streams [input] through [handler] without holding the document in memory. */
    fun parseEvents(input: InputStream, handler: EventHandler) {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newSAXParser()
        parser.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
        parser.parse(input, handler)
    }

    /** The attribute with [localName] in whatever namespace, or `null`. */
    fun Attributes.byLocalName(localName: String): String? =
        (0 until length).firstOrNull { getLocalName(it) == localName }?.let(::getValue)

    internal fun declaresDoctype(bytes: ByteArray): Boolean {
        val utf16 = bytes.size >= 2 &&
            ((bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) || (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()))
        // Latin-1 maps every byte to one char, so ASCII markup is found in any ASCII-compatible encoding.
        val text = String(bytes, if (utf16) Charsets.UTF_16 else Charsets.ISO_8859_1)
        return text.contains("<!DOCTYPE", ignoreCase = true)
    }
}
