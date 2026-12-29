package com.libreproject.core.data

import com.libreproject.core.common.XmlText
import com.libreproject.core.model.OdbSavedQuery
import java.io.IOException

/**
 * The parts of an `.odb`'s `content.xml` and form/report documents the Base studio reads and
 * patches. Works on the text so that everything it does not own stays byte-for-byte as it was.
 */
internal object OdbContentXml {

    /** The saved queries with the desktop folder each one lives in, in document order. */
    fun savedQueries(contentXml: String): List<OdbSavedQuery> {
        val block = QUERIES_BLOCK_REGEX.find(contentXml)?.value ?: return emptyList()
        val found = ArrayList<OdbSavedQuery>()
        rewriteQueries(block) { folder, element ->
            val openTag = element.groupValues[1]
            val name = attribute(openTag, "db:name")
            val command = attribute(openTag, "db:command")
            if (name != null && command != null) found += OdbSavedQuery(name, command, folder)
            element.value
        }
        return found
    }

    /**
     * [contentXml] with `<db:queries>` patched in place, preserving its attributes and nested desktop
     * `<db:query-collection>` folders, or `null` when the saved queries are already [queries].
     */
    fun withSavedQueries(contentXml: String, queries: List<OdbSavedQuery>): String? {
        if (savedQueries(contentXml) == queries) return null

        val blockMatch = QUERIES_BLOCK_REGEX.find(contentXml)
        if (blockMatch == null) {
            if (!contentXml.contains("</office:database>")) {
                throw IOException("content.xml has no <office:database> element; saved queries cannot be stored")
            }
            val block = "<db:queries>${queries.joinToString("", transform = ::queryElement)}</db:queries>"
            return contentXml.replaceFirst("</office:database>", "$block</office:database>")
        }

        // Matched by folder and name: two folders may each hold a query of the same name.
        val desired = queries.associateBy { it.folder to it.name }
        val matched = HashSet<Pair<String, String>>()
        val block = blockMatch.value.trimEnd()
        val expandedBlock = if (block.endsWith("/>")) "${block.removeSuffix("/>")}></db:queries>" else block

        val patchedBlock = rewriteQueries(expandedBlock) { folder, element ->
            val openTag = element.groupValues[1]
            val name = attribute(openTag, "db:name") ?: return@rewriteQueries element.value
            val query = desired[folder to name] ?: return@rewriteQueries ""
            matched += folder to name
            if (attribute(openTag, "db:command") == query.sql) return@rewriteQueries element.value
            withAttribute(openTag, "db:command", query.sql) + element.value.substring(openTag.length)
        }
        val added = queries.filter { (it.folder to it.name) !in matched }.joinToString("", transform = ::queryElement)
        val closeIdx = patchedBlock.lastIndexOf("</db:queries>")
        val finalBlock = if (closeIdx < 0) patchedBlock else patchedBlock.substring(0, closeIdx) + added + patchedBlock.substring(closeIdx)
        return contentXml.replaceRange(blockMatch.range, finalBlock)
    }

    /** `forms/Obj11` → `Customers` from `<db:component db:name="Customers" xlink:href="forms/Obj11"/>`. */
    fun componentNames(contentXml: String): Map<String, String> =
        COMPONENT_REGEX.findAll(contentXml).mapNotNull { match ->
            val name = attribute(match.value, "db:name") ?: return@mapNotNull null
            val href = attribute(match.value, "xlink:href") ?: return@mapNotNull null
            href.trimEnd('/') to name
        }.toMap()

    /** The first non-empty `…[localName]="…"` anywhere in a form or report document. */
    fun firstAttribute(documentXml: String, localName: String): String? =
        Regex("""\b${Regex.escape(localName)}="([^"]+)"""").find(documentXml)?.groupValues?.get(1)?.let(XmlText::unescape)

    /** The value, possibly empty, of [name] inside the single tag [tag]. */
    private fun attribute(tag: String, name: String): String? =
        attributeRegex(name).find(tag)?.groupValues?.get(1)?.let(XmlText::unescape)

    private fun withAttribute(openTag: String, name: String, value: String): String {
        val written = """$name="${escapeQueryAttr(value)}""""
        val existing = attributeRegex(name).find(openTag) ?: return "$openTag $written"
        return openTag.replaceRange(existing.range, written)
    }

    private fun attributeRegex(name: String) = Regex("""(?<![\w:.-])${Regex.escape(name)}="([^"]*)"""")

    private fun queryElement(query: OdbSavedQuery): String =
        """<db:query db:name="${XmlText.escapeAttr(query.name)}" db:command="${escapeQueryAttr(query.sql)}"/>"""

    /**
     * Escapes XML attribute characters AND preserves newlines (`\n` -> `&#10;`, `\r` -> `&#13;`)
     * so multiline saved SQL queries survive XML attribute-value normalization (#57), without
     * altering [XmlText.escapeAttr] which is shared with XMLDSig.
     */
    private fun escapeQueryAttr(value: String): String =
        XmlText.escapeAttr(value)
            .replace("\r", "&#13;")
            .replace("\n", "&#10;")

    /** [block] with every query element replaced by what [rewrite] returns for it and its folder path. */
    private fun rewriteQueries(block: String, rewrite: (folder: String, element: MatchResult) -> String): String {
        val folders = ArrayDeque<String>()
        return QUERY_OR_FOLDER_REGEX.replace(block) { match ->
            when {
                match.groupValues[1].isNotEmpty() -> rewrite(folders.joinToString("/"), match)
                match.value.startsWith("</") -> match.value.also { folders.removeLastOrNull() }
                match.value.endsWith("/>") -> match.value
                else -> match.value.also { folders.addLast(attribute(it, "db:name").orEmpty()) }
            }
        }
    }

    /** A complete `content.xml` for a new package holding [queries]. */
    fun fresh(queries: List<OdbSavedQuery>): String {
        val queriesXml = queries.joinToString("\n      ", transform = ::queryElement)
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" office:version="1.3">
              <office:body><office:database>
                <db:data-source><db:connection-data><db:connection-resource xlink:href="sdbc:embedded:firebird" xmlns:xlink="http://www.w3.org/1999/xlink"/></db:connection-data></db:data-source>
                <db:queries>
                  $queriesXml
                </db:queries>
              </office:database></office:body>
            </office:document-content>
        """.trimIndent()
    }

    private val COMPONENT_REGEX = Regex("""<db:component(?=[\s/>])[^>]*>""")
    private val QUERIES_BLOCK_REGEX =
        Regex("""<db:queries(?=[\s/>])[^>]*?(?:/>|>.*?</db:queries>)""", RegexOption.DOT_MATCHES_ALL)
    private val QUERY_OR_FOLDER_REGEX = Regex(
        // Group 1: a query's start tag without its end. (?=[\s/>]) keeps folders from being read as queries.
        """(<db:query(?=[\s/>])[^>]*?)(?:/>|>.*?</db:query>)|</?db:query-collection(?=[\s/>])[^>]*>""",
        RegexOption.DOT_MATCHES_ALL,
    )
}
