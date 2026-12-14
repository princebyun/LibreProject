package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.XmlText
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbArchiveSummary
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbDatabaseDocument
import com.libreproject.core.model.OdbFormEntry
import com.libreproject.core.model.OdbReportEntry
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbSqlQueryResult
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Interactive `.odb` database repository reading/persisting tables, saved SQL queries,
 * embedded forms, and reports directly inside standards-compliant OpenDocument Database archives.
 */
@Singleton
class OdbDatabaseRepository @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    suspend fun openDatabase(originUri: DocumentUri): Result<OdbDatabaseDocument> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_open_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(originUri, tempFile).getOrThrow()
                val entries = OdfPackage.readEntries(tempFile).associate { it.name to it.bytes }

                val contentXml = entries[CONTENT_XML_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
                val engine = when {
                    entries.keys.any { it.contains("firebird", ignoreCase = true) } ||
                        contentXml.contains("firebird", ignoreCase = true) -> "Embedded Firebird"
                    entries.keys.any { it.contains("hsqldb", ignoreCase = true) || it.startsWith("database/script") } ->
                        "Legacy HSQLDB (Firebird Migration Ready)"
                    else -> "Embedded Firebird / ODB"
                }

                // Only archives written by this app carry editable table data. A desktop .odb keeps its rows
                // inside the embedded engine, which is not readable here: show no tables rather than samples.
                val tablesJson = entries[TABLES_JSON_ENTRY]?.toString(Charsets.UTF_8)
                val isAppManagedArchive = !tablesJson.isNullOrBlank()
                val tables = if (isAppManagedArchive) {
                    val decoded = json.decodeFromString(SerializedOdbPayload.serializer(), tablesJson!!)
                    decoded.tables.map { t ->
                        OdbTableData(
                            name = t.name,
                            columns = t.columns.map { OdbColumnSpec(it.name, it.type, it.isPrimaryKey) },
                            rows = t.rows,
                        )
                    }
                } else {
                    emptyList()
                }

                val savedQueries = parseSavedQueries(contentXml).map { it.query }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbSavedQuery("AllRecords", "SELECT * FROM ${first.name}"))
                    } else {
                        emptyList()
                    }
                }

                // Desktop archives name their forms/reports in content.xml (<db:component db:name xlink:href>).
                val componentNames = parseComponentNames(contentXml)

                val formIds = entries.keys
                    .filter { it.startsWith("forms/") && it.endsWith("/content.xml") }
                    .map { it.removePrefix("forms/").substringBefore('/') }
                    .distinct()
                val forms = formIds.map { formId ->
                    val xml = entries["forms/$formId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val formName = componentNames["forms/$formId"]
                        ?: Regex("""name="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: formId
                    val boundTable = Regex("""table="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: tables.firstOrNull()?.name.orEmpty()
                    val matchedTable = tables.firstOrNull { it.name.equals(boundTable, ignoreCase = true) }
                        ?: tables.firstOrNull()
                    OdbFormEntry(
                        id = formId,
                        name = formName,
                        boundTable = matchedTable?.name ?: boundTable,
                        fields = matchedTable?.columns?.map { it.name }.orEmpty(),
                    )
                }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbFormEntry("Obj11", "${first.name} Entry Form", first.name, first.columns.map { it.name }))
                    } else {
                        emptyList()
                    }
                }

                val reportIds = entries.keys
                    .filter { it.startsWith("reports/") && it.endsWith("/content.xml") }
                    .map { it.removePrefix("reports/").substringBefore('/') }
                    .distinct()
                val reports = reportIds.map { repId ->
                    val xml = entries["reports/$repId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val repName = componentNames["reports/$repId"]
                        ?: Regex("""name="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: repId
                    val source = Regex("""source="([^"]+)"""").find(xml)?.groupValues?.get(1)
                        ?: tables.firstOrNull()?.name.orEmpty()
                    val matchedTable = tables.firstOrNull { it.name.equals(source, ignoreCase = true) }
                        ?: tables.firstOrNull()
                    OdbReportEntry(
                        id = repId,
                        name = repName,
                        sourceTableOrQuery = matchedTable?.name ?: source,
                        summaryColumns = matchedTable?.columns?.map { it.name }.orEmpty(),
                    )
                }.ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbReportEntry("Rep11", "${first.name} Summary Report", first.name, first.columns.map { it.name }))
                    } else {
                        emptyList()
                    }
                }

                val summary = OdbArchiveSummary(
                    displayName = meta.displayName,
                    databaseEngine = engine,
                    tableEntries = tables.map { it.name },
                    queryEntries = savedQueries.map { it.name },
                    formEntries = forms.map { it.name },
                    reportEntries = reports.map { it.name },
                )

                OdbDatabaseDocument(
                    uri = originUri,
                    summary = summary,
                    tables = tables,
                    savedQueries = savedQueries,
                    forms = forms,
                    reports = reports,
                )
            } finally {
                tempFile.delete()
            }
        }
    }

    /**
     * Writes the edited tables/queries back into the origin `.odb` without destroying it: the current
     * origin archive is re-read and every entry this studio does not own (embedded Firebird/HSQLDB
     * database, `META-INF/manifest.xml`, desktop form/report documents, settings, images…) is carried
     * over byte-for-byte. `content.xml` is only touched to update `<db:queries>` when they changed.
     */
    suspend fun saveDatabase(document: OdbDatabaseDocument): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val root = originConnector.workingSessionsRootDir()
            val baseFile = File(root, "odb_base_${System.nanoTime()}.odb")
            val outFile = File(root, "odb_save_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(document.uri, baseFile).getOrThrow()
                // A non-ZIP origin throws here, before anything is written.
                val baseEntries = OdfPackage.readEntries(baseFile)
                val merged = mergeIntoArchive(baseEntries, document)
                OdfPackage.write(outFile, merged.mimeType, merged.entries)
                originConnector.writeFromWorkingFile(outFile, document.uri).getOrThrow()
            } finally {
                baseFile.delete()
                outFile.delete()
            }
        }
    }

    private class MergedArchive(val mimeType: String, val entries: List<OdfPackage.Entry>)

    private fun mergeIntoArchive(base: List<OdfPackage.Entry>, document: OdbDatabaseDocument): MergedArchive {
        val baseByName = base.associateBy { it.name }
        val mimeType = baseByName[OdfPackage.MIMETYPE_ENTRY]?.bytes?.toString(Charsets.US_ASCII)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ODB_MIME_TYPE
        val hasManifest = OdfPackage.MANIFEST_ENTRY in baseByName

        val contentXml = baseByName[CONTENT_XML_ENTRY]
            ?.let { withSavedQueries(it.bytes, document.savedQueries) }
            ?: freshContentXml(document.savedQueries).toByteArray(Charsets.UTF_8)
        val tablesPayload = serializeTables(document).toByteArray(Charsets.UTF_8)

        // Desktop form/report sub-documents are never rewritten; only studio-created ones get a stub.
        val stubs = document.forms
            .filter { form -> base.none { it.name.startsWith("forms/${form.id}/") } }
            .map { form ->
                OdfPackage.Entry(
                    "forms/${form.id}/content.xml",
                    """<form name="${escapeXmlAttr(form.name)}" table="${escapeXmlAttr(form.boundTable)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            } + document.reports
            .filter { report -> base.none { it.name.startsWith("reports/${report.id}/") } }
            .map { report ->
                OdfPackage.Entry(
                    "reports/${report.id}/content.xml",
                    """<report name="${escapeXmlAttr(report.name)}" source="${escapeXmlAttr(report.sourceTableOrQuery)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            }
        val studioOwnedPaths = listOf(CONTENT_XML_ENTRY, TABLES_JSON_ENTRY) + stubs.map { it.name }

        val out = mutableListOf<OdfPackage.Entry>()
        for (entry in base) {
            when {
                entry.name == OdfPackage.MIMETYPE_ENTRY -> Unit // rewritten first, STORED
                entry.name == CONTENT_XML_ENTRY -> out += OdfPackage.Entry(entry.name, contentXml, entry.method)
                entry.name == TABLES_JSON_ENTRY -> out += OdfPackage.Entry(entry.name, tablesPayload, entry.method)
                entry.name == OdfPackage.MANIFEST_ENTRY -> {
                    val patched = OdfPackage.withManifestEntries(entry.bytes.toString(Charsets.UTF_8), studioOwnedPaths)
                    out += OdfPackage.Entry(entry.name, patched.toByteArray(Charsets.UTF_8), entry.method)
                }
                // Earlier builds of this app wrote a fake 23-byte database that desktop LibreOffice rejects.
                !hasManifest && entry.name == FIREBIRD_DB_ENTRY && entry.bytes.contentEquals(LEGACY_FIREBIRD_PLACEHOLDER) -> Unit
                else -> out += entry
            }
        }
        if (CONTENT_XML_ENTRY !in baseByName) out += OdfPackage.Entry(CONTENT_XML_ENTRY, contentXml)
        if (TABLES_JSON_ENTRY !in baseByName) out += OdfPackage.Entry(TABLES_JSON_ENTRY, tablesPayload)
        out += stubs
        if (!hasManifest) {
            val manifest = OdfPackage.buildManifest(mimeType, out.map { it.name })
            out += OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray(Charsets.UTF_8))
        }
        return MergedArchive(mimeType, out)
    }

    /**
     * Patches `<db:queries>` surgically in place only when saved queries actually changed,
     * preserving `<db:queries>` attributes and nested desktop `<db:query-collection>` folders.
     */
    private fun withSavedQueries(contentBytes: ByteArray, queries: List<OdbSavedQuery>): ByteArray {
        val xml = contentBytes.toString(Charsets.UTF_8)
        val existing = parseSavedQueries(xml)
        if (existing.map { it.query } == queries) return contentBytes

        val blockMatch = QUERIES_BLOCK_REGEX.find(xml)
        if (blockMatch == null) {
            val elements = queries.joinToString(separator = "") { query ->
                """<db:query db:name="${escapeXmlAttr(query.name)}" db:command="${escapeXmlAttr(query.sql)}"/>"""
            }
            val block = "<db:queries>$elements</db:queries>"
            val patched = if (xml.contains("</office:database>")) {
                xml.replaceFirst("</office:database>", "$block</office:database>")
            } else {
                throw IOException("content.xml has no <office:database> element; saved queries cannot be stored")
            }
            return patched.toByteArray(Charsets.UTF_8)
        }

        val desiredByName = LinkedHashMap<String, OdbSavedQuery>(queries.size)
        for (q in queries) desiredByName[q.name] = q
        val matchedNames = HashSet<String>()

        val originalBlock = blockMatch.value
        val expandedBlock = if (originalBlock.trimEnd().endsWith("/>")) {
            val openWithoutSlash = originalBlock.trimEnd().removeSuffix("/>")
            "$openWithoutSlash></db:queries>"
        } else {
            originalBlock
        }

        // Update or remove existing <db:query> elements in place without touching surrounding <db:query-collection> folders.
        val patchedInner = QUERY_ELEMENT_REGEX.replace(expandedBlock) { match ->
            val openTag = match.groupValues[1]
            val rawName = Regex("""db:name="([^"]*)"""").find(openTag)?.groupValues?.get(1)
                ?: return@replace match.value
            val name = unescapeXmlAttr(rawName)
            val desired = desiredByName[name]
            if (desired == null) {
                ""
            } else {
                matchedNames += name
                val rawCmd = Regex("""db:command="([^"]*)"""").find(openTag)?.groupValues?.get(1)
                val existingSql = rawCmd?.let(::unescapeXmlAttr)
                if (existingSql == desired.sql) {
                    match.value
                } else {
                    val escapedSql = escapeXmlAttr(desired.sql)
                    val updatedOpenTag = if (rawCmd != null) {
                        Regex("""db:command="[^"]*"""").replaceFirst(
                            openTag,
                            Regex.escapeReplacement("""db:command="$escapedSql""""),
                        )
                    } else {
                        """$openTag db:command="$escapedSql""""
                    }
                    updatedOpenTag + match.value.substring(openTag.length)
                }
            }
        }

        val newQueriesXml = queries
            .filter { it.name !in matchedNames }
            .joinToString(separator = "") { query ->
                """<db:query db:name="${escapeXmlAttr(query.name)}" db:command="${escapeXmlAttr(query.sql)}"/>"""
            }
        val closeIdx = patchedInner.lastIndexOf("</db:queries>")
        val finalBlock = if (closeIdx >= 0 && newQueriesXml.isNotEmpty()) {
            patchedInner.substring(0, closeIdx) + newQueriesXml + patchedInner.substring(closeIdx)
        } else {
            patchedInner
        }

        val patched = xml.substring(0, blockMatch.range.first) + finalBlock + xml.substring(blockMatch.range.last + 1)
        return patched.toByteArray(Charsets.UTF_8)
    }

    private class ParsedQuery(val query: OdbSavedQuery, val elementXml: String)

    private fun parseSavedQueries(contentXml: String): List<ParsedQuery> {
        val scopeXml = QUERIES_BLOCK_REGEX.find(contentXml)?.value ?: return emptyList()
        return QUERY_ELEMENT_REGEX.findAll(scopeXml).mapNotNull { match ->
            val openTag = match.groupValues[1]
            val name = Regex("""db:name="([^"]*)"""").find(openTag)?.groupValues?.get(1) ?: return@mapNotNull null
            val command = Regex("""db:command="([^"]*)"""").find(openTag)?.groupValues?.get(1) ?: return@mapNotNull null
            ParsedQuery(OdbSavedQuery(unescapeXmlAttr(name), unescapeXmlAttr(command)), match.value)
        }.toList()
    }

    /** `forms/Obj11` → `Customers` from `<db:component db:name="Customers" xlink:href="forms/Obj11"/>`. */
    private fun parseComponentNames(contentXml: String): Map<String, String> =
        Regex("""<db:component(?=[\s/>])[^>]*>""").findAll(contentXml).mapNotNull { match ->
            val tag = match.value
            val name = Regex("""db:name="([^"]*)"""").find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
            val href = Regex("""xlink:href="([^"]*)"""").find(tag)?.groupValues?.get(1) ?: return@mapNotNull null
            href.trimEnd('/') to unescapeXmlAttr(name)
        }.toMap()

    private fun freshContentXml(queries: List<OdbSavedQuery>): String {
        val queriesXml = queries.joinToString("\n      ") { q ->
            """<db:query db:name="${escapeXmlAttr(q.name)}" db:command="${escapeXmlAttr(q.sql)}"/>"""
        }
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

    private fun serializeTables(document: OdbDatabaseDocument): String = json.encodeToString(
        SerializedOdbPayload.serializer(),
        SerializedOdbPayload(
            tables = document.tables.map { t ->
                SerializedOdbTable(
                    name = t.name,
                    columns = t.columns.map { SerializedOdbColumn(it.name, it.type, it.isPrimaryKey) },
                    rows = t.rows,
                )
            },
        ),
    )

    fun executeSql(
        document: OdbDatabaseDocument,
        sql: String,
    ): Pair<OdbDatabaseDocument, OdbSqlQueryResult> {
        val (nextTables, result) = OdbSqlEngine.execute(document.tables, sql)
        val updatedDoc = if (nextTables !== document.tables) {
            document.copy(
                tables = nextTables,
                summary = document.summary.copy(tableEntries = nextTables.map { it.name }),
            )
        } else {
            document
        }
        return updatedDoc to result
    }

    private fun escapeXmlAttr(value: String): String = XmlText.escapeAttr(value)

    private fun unescapeXmlAttr(value: String): String = XmlText.unescape(value)

    companion object {
        const val TABLES_JSON_ENTRY = "database/tables_data.json"
        const val ODB_MIME_TYPE = OdfFormats.MIME_ODB
        private const val CONTENT_XML_ENTRY = "content.xml"
        private const val FIREBIRD_DB_ENTRY = "database/firebird.fdb"
        private val LEGACY_FIREBIRD_PLACEHOLDER = "FIREBIRD_EMBEDDED_STORE".toByteArray(Charsets.UTF_8)
        private val QUERIES_BLOCK_REGEX =
            Regex("""<db:queries(?=[\s/>])[^>]*?(?:/>|>.*?</db:queries>)""", RegexOption.DOT_MATCHES_ALL)
        private val QUERY_ELEMENT_REGEX =
            // (?=[\s/>]) keeps <db:query-collection> folders from being read as queries.
            Regex("""(<db:query(?=[\s/>])[^>]*?)(?:/>|>.*?</db:query>)""", RegexOption.DOT_MATCHES_ALL)

        fun defaultStarterTables(): List<OdbTableData> = listOf(
            OdbTableData(
                name = "ITEMS",
                columns = listOf(
                    OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
                    OdbColumnSpec("NAME", "TEXT"),
                    OdbColumnSpec("CATEGORY", "TEXT"),
                    OdbColumnSpec("QTY", "INTEGER"),
                    OdbColumnSpec("PRICE", "REAL"),
                ),
                rows = listOf(
                    listOf("1", "Android Tablet Pro", "Hardware", "14", "890000"),
                    listOf("2", "Stylus Pen Gen2", "Accessory", "42", "129000"),
                    listOf("3", "USB-C Dock 4K", "Accessory", "8", "78000"),
                ),
            ),
            OdbTableData(
                name = "SUPPLIERS",
                columns = listOf(
                    OdbColumnSpec("ID", "INTEGER", isPrimaryKey = true),
                    OdbColumnSpec("COMPANY", "TEXT"),
                    OdbColumnSpec("CITY", "TEXT"),
                ),
                rows = listOf(
                    listOf("10", "Seoul Devices Co.", "Seoul"),
                    listOf("20", "Busan Peripherals", "Busan"),
                ),
            ),
        )
    }
}
