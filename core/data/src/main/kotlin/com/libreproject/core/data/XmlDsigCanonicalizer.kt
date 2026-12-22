package com.libreproject.core.data

import com.libreproject.core.common.XmlText
import org.w3c.dom.Attr
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.Attributes
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter

/**
 * Inclusive C14N 1.0 (`http://www.w3.org/TR/2001/REC-xml-c14n-20010315`) and
 * Exclusive C14N 1.0 (`http://www.w3.org/2001/10/xml-exc-c14n#`) for ODF XMLDSig / XAdES
 * verification: DOM [Element] subtrees of the signature file, and whole package entries as a stream.
 */
internal object XmlDsigCanonicalizer {

    const val INCLUSIVE_C14N_1_0 = "http://www.w3.org/TR/2001/REC-xml-c14n-20010315"
    const val INCLUSIVE_C14N_1_0_WITH_COMMENTS = "http://www.w3.org/TR/2001/REC-xml-c14n-20010315#WithComments"
    const val INCLUSIVE_C14N_1_1 = "http://www.w3.org/2006/12/xml-c14n11"
    const val INCLUSIVE_C14N_1_1_WITH_COMMENTS = "http://www.w3.org/2006/12/xml-c14n11#WithComments"
    const val EXCLUSIVE_C14N_1_0 = "http://www.w3.org/2001/10/xml-exc-c14n#"
    const val EXCLUSIVE_C14N_1_0_WITH_COMMENTS = "http://www.w3.org/2001/10/xml-exc-c14n#WithComments"

    fun isExclusive(algorithmUri: String?): Boolean =
        algorithmUri != null && algorithmUri.startsWith(EXCLUSIVE_C14N_1_0, ignoreCase = true)

    fun includesComments(algorithmUri: String?): Boolean =
        algorithmUri != null && algorithmUri.endsWith("#WithComments", ignoreCase = true)

    private val SUPPORTED = setOf(
        INCLUSIVE_C14N_1_0,
        INCLUSIVE_C14N_1_0_WITH_COMMENTS,
        INCLUSIVE_C14N_1_1,
        INCLUSIVE_C14N_1_1_WITH_COMMENTS,
        EXCLUSIVE_C14N_1_0,
        EXCLUSIVE_C14N_1_0_WITH_COMMENTS,
    )

    fun isSupported(algorithmUri: String): Boolean = algorithmUri in SUPPORTED

    /**
     * Canonicalizes [element] to UTF-8 bytes under Inclusive or Exclusive C14N, propagating
     * ancestor namespace declarations onto [element] as required by W3C C14N 1.0.
     */
    fun canonicalize(
        element: Element,
        algorithmUri: String? = INCLUSIVE_C14N_1_0,
        inclusivePrefixes: Set<String> = emptySet(),
    ): ByteArray {
        val out = StringBuilder(512)
        writeElement(element, C14nWriter(out, algorithmUri, inclusivePrefixes, collectAncestorNamespaces(element)))
        return out.toString().toByteArray(Charsets.UTF_8)
    }

    /**
     * Canonicalizes the whole XML document read from [input] into [output] as it is parsed, for
     * package entries too large for a DOM.
     */
    fun canonicalizeDocument(
        input: InputStream,
        output: OutputStream,
        algorithmUri: String,
        inclusivePrefixes: Set<String> = emptySet(),
    ) {
        val out = OutputStreamWriter(output, Charsets.UTF_8).buffered()
        XmlText.parseEvents(input, DocumentEvents(C14nWriter(out, algorithmUri, inclusivePrefixes)))
        out.flush()
    }

    /** Feeds the parser's events for one document to [writer]. */
    private class DocumentEvents(private val writer: C14nWriter) : XmlText.EventHandler() {
        /** Declarations reported ahead of the start tag they belong to. */
        private val pendingNamespaces = ArrayList<Pair<String, String>>()

        override fun startPrefixMapping(prefix: String?, uri: String?) {
            pendingNamespaces += prefix.orEmpty() to uri.orEmpty()
        }

        override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
            val regular = (0 until attributes.length)
                .filterNot { isNamespaceDeclaration(attributes.getQName(it)) }
                .map { C14nAttribute(attributes.getQName(it), attributes.getURI(it).orEmpty(), attributes.getValue(it).orEmpty()) }
            writer.startElement(qName, pendingNamespaces.toList(), regular)
            pendingNamespaces.clear()
        }

        override fun endElement(uri: String?, localName: String?, qName: String) = writer.endElement(qName)
        override fun characters(ch: CharArray, start: Int, length: Int) = writer.text(String(ch, start, length))
        override fun ignorableWhitespace(ch: CharArray, start: Int, length: Int) = writer.text(String(ch, start, length))
        override fun comment(ch: CharArray, start: Int, length: Int) = writer.comment(String(ch, start, length))
        override fun processingInstruction(target: String, data: String?) = writer.processingInstruction(target, data.orEmpty())
    }

    private fun isNamespaceDeclaration(name: String): Boolean = name == "xmlns" || name.startsWith("xmlns:")

    private fun collectAncestorNamespaces(target: Element): Map<String, String> {
        val chain = ArrayList<Element>()
        var parent = target.parentNode
        while (parent is Element) {
            chain += parent
            parent = parent.parentNode
        }
        val namespaces = linkedMapOf<String, String>()
        for (i in chain.lastIndex downTo 0) {
            val attrs = chain[i].attributes ?: continue
            for (a in 0 until attrs.length) {
                val attr = attrs.item(a) as? Attr ?: continue
                parseNamespaceDecl(attr)?.let { (prefix, uri) ->
                    if (prefix.isEmpty() && uri.isEmpty()) {
                        namespaces.remove("")
                    } else {
                        namespaces[prefix] = uri
                    }
                }
            }
        }
        return namespaces
    }

    private fun writeElement(el: Element, writer: C14nWriter) {
        val declarations = ArrayList<Pair<String, String>>()
        val regular = ArrayList<C14nAttribute>()
        val attrs = el.attributes
        for (i in 0 until (attrs?.length ?: 0)) {
            val attr = attrs.item(i) as? Attr ?: continue
            val declaration = parseNamespaceDecl(attr)
            if (declaration != null) {
                declarations += declaration
            } else {
                regular += C14nAttribute(attr.name, attr.namespaceURI.orEmpty(), attr.value.orEmpty())
            }
        }
        writer.startElement(el.nodeName, declarations, regular)
        val children = el.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            when (child.nodeType) {
                Node.ELEMENT_NODE -> writeElement(child as Element, writer)
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> writer.text(child.nodeValue.orEmpty())
                Node.COMMENT_NODE -> writer.comment(child.nodeValue.orEmpty())
                Node.PROCESSING_INSTRUCTION_NODE ->
                    writer.processingInstruction(child.nodeName, child.nodeValue.orEmpty())
            }
        }
        writer.endElement(el.nodeName)
    }

    private fun parseNamespaceDecl(attr: Attr): Pair<String, String>? {
        val name = attr.name
        return when {
            name == "xmlns" -> "" to attr.value.orEmpty()
            name.startsWith("xmlns:") -> name.substring(6) to attr.value.orEmpty()
            else -> null
        }
    }
}

internal class C14nAttribute(val name: String, val namespaceUri: String, val value: String) {
    val prefix: String get() = name.substringBefore(':', "")
    val localName: String get() = name.substringAfter(':')
}

/**
 * Writes one element subtree or document in canonical form (W3C C14N 1.0 §2.3, Exclusive C14N §3)
 * from its events. [ancestorNamespaces] are the bindings in scope around the first element.
 *
 * Text arrives as the parser reports it: line ends are already `\n`, so a remaining `\r` came from a
 * character reference and has to be written back as one.
 */
internal class C14nWriter(
    private val out: Appendable,
    algorithmUri: String?,
    private val inclusivePrefixes: Set<String>,
    ancestorNamespaces: Map<String, String> = emptyMap(),
) {
    private val exclusive = XmlDsigCanonicalizer.isExclusive(algorithmUri)
    private val withComments = XmlDsigCanonicalizer.includesComments(algorithmUri)

    /** Namespace bindings by prefix: declared so far, and already written to the output. */
    private class Scope(val declared: Map<String, String>, val rendered: Map<String, String>)

    private val scopes = ArrayDeque<Scope>().apply { addLast(Scope(ancestorNamespaces, emptyMap())) }
    private var rootClosed = false
    private val inElement get() = scopes.size > 1

    fun startElement(name: String, declarations: List<Pair<String, String>>, attributes: List<C14nAttribute>) {
        val outer = scopes.last()
        val declared = if (declarations.isEmpty()) outer.declared else withBindings(outer.declared, declarations)
        val toWrite = if (exclusive) {
            visiblyUsedNamespaces(name, attributes, declared, outer.rendered)
        } else {
            changedNamespaces(declared, outer.rendered)
        }
        val rendered = when {
            // Inclusive C14N writes every binding, so the output now has exactly those declared.
            !exclusive -> declared
            toWrite.isEmpty() -> outer.rendered
            else -> withBindings(outer.rendered, toWrite)
        }
        scopes.addLast(Scope(declared, rendered))

        out.append('<').append(name)
        // The default namespace sorts first: its prefix is empty.
        for ((prefix, uri) in toWrite.sortedBy { it.first }) {
            out.append(if (prefix.isEmpty()) " xmlns" else " xmlns:$prefix").append("=\"")
            appendAttributeValue(uri)
            out.append('"')
        }
        for (attr in attributes.sortedWith(compareBy({ it.namespaceUri }, { it.localName }))) {
            out.append(' ').append(attr.name).append("=\"")
            appendAttributeValue(attr.value)
            out.append('"')
        }
        out.append('>')
    }

    fun endElement(name: String) {
        out.append("</").append(name).append('>')
        scopes.removeLast()
        if (!inElement) rootClosed = true
    }

    fun text(value: String) {
        if (!inElement) return
        for (ch in value) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '\r' -> out.append("&#xD;")
                else -> out.append(ch)
            }
        }
    }

    fun comment(value: String) {
        if (withComments) outsideRootOnOwnLine { out.append("<!--").append(value).append("-->") }
    }

    fun processingInstruction(target: String, data: String) = outsideRootOnOwnLine {
        out.append("<?").append(target)
        if (data.isNotEmpty()) out.append(' ').append(data)
        out.append("?>")
    }

    /** Comments and processing instructions beside the root element are set off from it by a line break. */
    private inline fun outsideRootOnOwnLine(write: () -> Unit) {
        if (!inElement && rootClosed) out.append('\n')
        write()
        if (!inElement && !rootClosed) out.append('\n')
    }

    /** Inclusive C14N: every binding in scope that the output does not already have. */
    private fun changedNamespaces(declared: Map<String, String>, rendered: Map<String, String>): List<Pair<String, String>> {
        if (declared === rendered) return emptyList()
        val changed = declared.filter { (prefix, uri) -> rendered[prefix] != uri }.toList()
        return if ("" !in declared && "" in rendered) changed + ("" to "") else changed
    }

    /** Exclusive C14N: only the prefixes this start tag uses, and those listed in `PrefixList`. */
    private fun visiblyUsedNamespaces(
        name: String,
        attributes: List<C14nAttribute>,
        declared: Map<String, String>,
        rendered: Map<String, String>,
    ): List<Pair<String, String>> {
        val used = linkedSetOf(name.substringBefore(':', ""))
        attributes.mapNotNullTo(used) { attr -> attr.prefix.takeUnless { it.isEmpty() || it == "xml" } }
        inclusivePrefixes.filterTo(used) { it in declared }
        return used.mapNotNull { prefix ->
            val uri = declared[prefix].orEmpty()
            when {
                uri == rendered[prefix].orEmpty() -> null
                uri.isEmpty() && prefix.isNotEmpty() -> null
                else -> prefix to uri
            }
        }
    }

    /** [base] with [changes] applied; an empty URI takes the binding away (`xmlns=""`). */
    private fun withBindings(base: Map<String, String>, changes: List<Pair<String, String>>): Map<String, String> {
        val next = HashMap(base)
        for ((prefix, uri) in changes) if (uri.isEmpty()) next.remove(prefix) else next[prefix] = uri
        return next
    }

    private fun appendAttributeValue(value: String) {
        for (ch in value) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '"' -> out.append("&quot;")
                '\t' -> out.append("&#x9;")
                '\n' -> out.append("&#xA;")
                '\r' -> out.append("&#xD;")
                else -> out.append(ch)
            }
        }
    }
}
