package com.libreproject.core.data

import org.w3c.dom.Attr
import org.w3c.dom.Element
import org.w3c.dom.Node

/**
 * Pure-JVM Inclusive C14N 1.0 (`http://www.w3.org/TR/2001/REC-xml-c14n-20010315`) and
 * Exclusive C14N 1.0 (`http://www.w3.org/2001/10/xml-exc-c14n#`) serializer for DOM [Element]
 * subtrees used in ODF XMLDSig / XAdES verification.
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

    /**
     * Canonicalizes [element] to UTF-8 bytes under Inclusive or Exclusive C14N, propagating
     * ancestor namespace declarations onto [element] as required by W3C C14N 1.0.
     */
    fun canonicalize(
        element: Element,
        algorithmUri: String? = INCLUSIVE_C14N_1_0,
        inclusivePrefixes: Set<String> = emptySet(),
    ): ByteArray {
        val exclusive = isExclusive(algorithmUri)
        val withComments = includesComments(algorithmUri)
        val ancestorNamespaces = collectAncestorNamespaces(element)
        val out = StringBuilder(512)
        renderElement(
            el = element,
            inScope = ancestorNamespaces,
            rendered = emptyMap(),
            exclusive = exclusive,
            withComments = withComments,
            inclusivePrefixes = inclusivePrefixes,
            out = out,
        )
        return out.toString().toByteArray(Charsets.UTF_8)
    }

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

    private fun renderElement(
        el: Element,
        inScope: Map<String, String>,
        rendered: Map<String, String>,
        exclusive: Boolean,
        withComments: Boolean,
        inclusivePrefixes: Set<String>,
        out: StringBuilder,
    ) {
        val localNs = linkedMapOf<String, String>()
        val regularAttrs = ArrayList<Attr>()
        val attrs = el.attributes
        if (attrs != null) {
            for (i in 0 until attrs.length) {
                val attr = attrs.item(i) as? Attr ?: continue
                val nsDecl = parseNamespaceDecl(attr)
                if (nsDecl != null) {
                    localNs[nsDecl.first] = nsDecl.second
                } else {
                    regularAttrs += attr
                }
            }
        }

        val effectiveInScope = HashMap(inScope)
        for ((prefix, uri) in localNs) {
            if (prefix.isEmpty() && uri.isEmpty()) {
                effectiveInScope.remove("")
            } else {
                effectiveInScope[prefix] = uri
            }
        }

        val nsToEmit = linkedMapOf<String, String>()
        if (exclusive) {
            val visiblyUsed = LinkedHashSet<String>()
            visiblyUsed += el.prefix.orEmpty()
            for (attr in regularAttrs) {
                val p = attr.prefix
                if (!p.isNullOrEmpty() && p != "xml") visiblyUsed += p
            }
            for (prefix in inclusivePrefixes) {
                if (prefix in effectiveInScope) visiblyUsed += prefix
            }
            for (prefix in visiblyUsed) {
                val uri = effectiveInScope[prefix] ?: ""
                val prev = rendered[prefix]
                if (prefix.isEmpty()) {
                    if (uri.isEmpty() && prev != null && prev.isNotEmpty()) {
                        nsToEmit[""] = ""
                    } else if (uri.isNotEmpty() && prev != uri) {
                        nsToEmit[""] = uri
                    }
                } else if (uri.isNotEmpty() && prev != uri) {
                    nsToEmit[prefix] = uri
                }
            }
        } else {
            // Inclusive C14N: emit default xmlns="" only if an ancestor rendered a non-empty default namespace;
            // emit every in-scope namespace whose rendered binding differs.
            val prevDefault = rendered[""]
            val curDefault = effectiveInScope[""]
            if (curDefault == null && prevDefault != null && prevDefault.isNotEmpty()) {
                nsToEmit[""] = ""
            }
            for ((prefix, uri) in effectiveInScope) {
                if (uri.isEmpty()) continue
                if (rendered[prefix] != uri) {
                    nsToEmit[prefix] = uri
                }
            }
        }

        val nextRendered = HashMap(rendered)
        for ((prefix, uri) in nsToEmit) {
            if (prefix.isEmpty() && uri.isEmpty()) {
                nextRendered.remove("")
            } else {
                nextRendered[prefix] = uri
            }
        }

        out.append('<').append(el.nodeName)

        // Sort namespace declarations: default xmlns first, then lexicographically by prefix.
        nsToEmit.entries
            .sortedWith(compareBy<Map.Entry<String, String>> { if (it.key.isEmpty()) "" else "\u0001${it.key}" })
            .forEach { (prefix, uri) ->
                if (prefix.isEmpty()) {
                    out.append(" xmlns=\"").append(escapeC14nAttr(uri)).append('"')
                } else {
                    out.append(" xmlns:").append(prefix).append("=\"").append(escapeC14nAttr(uri)).append('"')
                }
            }

        // Sort attributes by (namespaceURI ?: "", localName) per W3C C14N 1.0 Section 2.2.
        regularAttrs.sortWith(
            compareBy<Attr> { it.namespaceURI.orEmpty() }
                .thenBy { it.localName ?: it.name },
        )
        for (attr in regularAttrs) {
            out.append(' ').append(attr.name).append("=\"").append(escapeC14nAttr(attr.value.orEmpty())).append('"')
        }
        out.append('>')

        val children = el.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            when (child.nodeType) {
                Node.ELEMENT_NODE -> renderElement(
                    el = child as Element,
                    inScope = effectiveInScope,
                    rendered = nextRendered,
                    exclusive = exclusive,
                    withComments = withComments,
                    inclusivePrefixes = inclusivePrefixes,
                    out = out,
                )
                Node.TEXT_NODE, Node.CDATA_SECTION_NODE -> {
                    out.append(escapeC14nText(child.nodeValue.orEmpty()))
                }
                Node.COMMENT_NODE -> {
                    if (withComments) {
                        out.append("<!--").append(normalizeLineEndings(child.nodeValue.orEmpty())).append("-->")
                    }
                }
                Node.PROCESSING_INSTRUCTION_NODE -> {
                    out.append("<?").append(child.nodeName)
                    val data = normalizeLineEndings(child.nodeValue.orEmpty())
                    if (data.isNotEmpty()) out.append(' ').append(data)
                    out.append("?>")
                }
            }
        }

        out.append("</").append(el.nodeName).append('>')
    }

    private fun parseNamespaceDecl(attr: Attr): Pair<String, String>? {
        val name = attr.name
        return when {
            name == "xmlns" -> "" to attr.value.orEmpty()
            name.startsWith("xmlns:") -> name.substring(6) to attr.value.orEmpty()
            else -> null
        }
    }

    private fun normalizeLineEndings(value: String): String =
        value.replace("\r\n", "\n").replace("\r", "\n")

    private fun escapeC14nText(raw: String): String {
        val normalized = normalizeLineEndings(raw)
        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '\r' -> sb.append("&#xD;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun escapeC14nAttr(raw: String): String {
        val normalized = normalizeLineEndings(raw)
        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '"' -> sb.append("&quot;")
                '\t' -> sb.append("&#x9;")
                '\n' -> sb.append("&#xA;")
                '\r' -> sb.append("&#xD;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
