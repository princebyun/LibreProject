package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.lok.DelimitedTextFormat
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
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/** The origin `.odb` changed outside the app since it was read; nothing was written. */
class OdbOriginChangedException : IOException("The original database changed outside the app")

/**
 * Interactive `.odb` database repository reading/persisting tables, saved SQL queries,
 * embedded forms, and reports directly inside standards-compliant OpenDocument Database archives.
 */
@OptIn(ExperimentalSerializationApi::class)
@Singleton
class OdbDatabaseRepository @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /** Compact JSON without pretty-printing reduces file size and heap allocation on large tables (#39). */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }
    private val versions = DocumentVersionFiles(originConnector)

    /** Session id -> SHA-256 of the `.odb` that session last wrote, to suppress false cloud re-stamp conflicts (#40). */
    private val lastWrittenHashes = ConcurrentHashMap<String, String>()

    suspend fun openDatabase(originUri: DocumentUri): Result<OdbDatabaseDocument> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_open_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(originUri, tempFile).getOrThrow()
                // The embedded database (often the bulk of the file) is never decompressed: only
                // the names and the few small entries the studio shows are read.
                val entryNames = BoundedZipReader.listEntryNames(tempFile, ZipReadLimits.PACKAGE_LIMITS.maxEntries)
                val entries = BoundedZipReader.readFilteredEntries(tempFile, ZipReadLimits.PACKAGE_LIMITS) { name ->
                    name == CONTENT_XML_ENTRY || isComponentContent(name)
                }

                val contentXml = entries[CONTENT_XML_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
                val hasFirebird = entryNames.any {
                    it.equals(FIREBIRD_DB_ENTRY, ignoreCase = true) ||
                        it.contains("firebird.fbk", ignoreCase = true)
                }
                val hasHsqldb = entryNames.any {
                    it.startsWith("database/script", ignoreCase = true) ||
                        it.startsWith("database/data", ignoreCase = true) ||
                        it.startsWith("database/properties", ignoreCase = true)
                }
                val hasRealDesktopEmbedded = hasHsqldb || (hasFirebird && !isLegacyPlaceholderFirebird(tempFile))

                // Stream tables_data.json directly from ZipFile without buffering a full UTF-8 String copy (#39).
                val decodedPayload = readTablesStream(tempFile)
                val isAppManagedArchive = decodedPayload != null
                val tables = decodedPayload?.tables?.map { it.toDomain() }.orEmpty().withUniqueNames()
                val engine = when {
                    hasRealDesktopEmbedded && hasHsqldb -> "Kotlin SQL (Desktop HSQLDB preserved)"
                    hasRealDesktopEmbedded -> "Kotlin SQL (Desktop Firebird preserved)"
                    else -> "Kotlin SQL (.odb)"
                }

                val savedQueries = OdbContentXml.savedQueries(contentXml).ifEmpty {
                    val first = tables.firstOrNull()
                    if (isAppManagedArchive && first != null) {
                        listOf(OdbSavedQuery("AllRecords", "SELECT * FROM ${first.name}"))
                    } else {
                        emptyList()
                    }
                }

                // Desktop archives name their forms/reports in content.xml (<db:component db:name xlink:href>).
                val componentNames = OdbContentXml.componentNames(contentXml)

                val forms = componentIds(entries.keys, "forms/").map { formId ->
                    val xml = entries["forms/$formId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val formName = componentNames["forms/$formId"]
                        ?: OdbContentXml.firstAttribute(xml, "name")
                        ?: formId
                    val boundTable = OdbContentXml.firstAttribute(xml, "table")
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

                val reports = componentIds(entries.keys, "reports/").map { repId ->
                    val xml = entries["reports/$repId/content.xml"]?.toString(Charsets.UTF_8).orEmpty()
                    val repName = componentNames["reports/$repId"]
                        ?: OdbContentXml.firstAttribute(xml, "name")
                        ?: repId
                    val source = OdbContentXml.firstAttribute(xml, "source")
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
                    originModifiedMillis = meta.lastModifiedMillis,
                    isReadOnly = !meta.isWritable,
                    hasDesktopEmbeddedDatabase = hasRealDesktopEmbedded,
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
     *
     * Tables and queries are replaced as a whole, so an origin modified after
     * [baselineOriginModifiedMillis] is left untouched and the save fails with
     * [OdbOriginChangedException]. `0L` writes unconditionally.
     */
    suspend fun saveDatabase(
        document: OdbDatabaseDocument,
        baselineOriginModifiedMillis: Long = 0L,
        sessionKey: String? = null,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            requireOriginUnchanged(document.uri, baselineOriginModifiedMillis, sessionKey)
            val root = originConnector.workingSessionsRootDir()
            val baseFile = File(root, "odb_base_${System.nanoTime()}.odb")
            val outFile = File(root, "odb_save_${System.nanoTime()}.odb")
            val tablesFile = File(root, "odb_tables_${System.nanoTime()}.json")
            try {
                originConnector.copyToWorkingFile(document.uri, baseFile).getOrThrow()
                writeTablesToFile(document, tablesFile)
                // A non-ZIP origin throws here, before anything is written. An empty one is a new package.
                val baseZip = if (baseFile.length() > 0L) ZipFile(baseFile) else null
                try {
                    val merged = mergeIntoArchive(BaseArchive(baseZip), document, tablesFile)
                    writeMergedArchive(outFile, baseZip, merged)
                } finally {
                    baseZip?.close()
                }
                // Copying and merging a large archive takes a while: look again right before writing.
                requireOriginUnchanged(document.uri, baselineOriginModifiedMillis, sessionKey)
                versions.keepCurrent(document.uri)
                val writtenHash = LocalFileState.of(outFile).contentHash
                originConnector.writeFromWorkingFile(outFile, document.uri).getOrThrow()
                if (sessionKey != null) lastWrittenHashes[sessionKey] = writtenHash
            } finally {
                baseFile.delete()
                outFile.delete()
                tablesFile.delete()
            }
        }
    }

    /** Saves [document] to a new target [targetUri] (Save As, #40). */
    suspend fun saveDatabaseAs(
        document: OdbDatabaseDocument,
        targetUri: DocumentUri,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val root = originConnector.workingSessionsRootDir()
            val baseFile = File(root, "odb_base_${System.nanoTime()}.odb")
            val outFile = File(root, "odb_saveas_${System.nanoTime()}.odb")
            val tablesFile = File(root, "odb_tables_${System.nanoTime()}.json")
            try {
                originConnector.copyToWorkingFile(document.uri, baseFile).getOrThrow()
                writeTablesToFile(document, tablesFile)
                val baseZip = if (baseFile.length() > 0L) ZipFile(baseFile) else null
                try {
                    val merged = mergeIntoArchive(BaseArchive(baseZip), document, tablesFile)
                    writeMergedArchive(outFile, baseZip, merged)
                } finally {
                    baseZip?.close()
                }
                originConnector.writeFromWorkingFile(outFile, targetUri).getOrThrow()
            } finally {
                baseFile.delete()
                outFile.delete()
                tablesFile.delete()
            }
        }
    }

    fun forgetSessionWriteHash(sessionKey: String) {
        lastWrittenHashes.remove(sessionKey)
    }

    /** Reads the CSV/TSV file at [source]; its separator and encoding are detected. */
    suspend fun readCsv(source: DocumentUri): Result<CsvContent> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(source).getOrThrow()
            if (meta.sizeBytes > OdbCsv.MAX_FILE_BYTES) throw CsvTooLargeException()
            val extension = if (meta.displayName.substringAfterLast('.').lowercase() in TAB_SEPARATED_EXTENSIONS) "tsv" else "csv"
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_csv_${System.nanoTime()}.$extension")
            try {
                originConnector.copyToWorkingFile(source, tempFile).getOrThrow()
                // Not every provider reports a size beforehand.
                if (tempFile.length() > OdbCsv.MAX_FILE_BYTES) throw CsvTooLargeException()
                val format = checkNotNull(DelimitedTextFormat.detect(tempFile))
                val records = tempFile.inputStream().use { input ->
                    if (format.hasBom) repeat(format.encoding.bom.size) { input.read() }
                    OdbCsv.parse(input.reader(format.encoding.charset ?: Charsets.UTF_8), format.separator)
                }
                CsvContent(name = meta.displayName.substringBeforeLast('.'), records = records)
            } finally {
                tempFile.delete()
            }
        }
    }

    /**
     * Writes [table] to [target] as CSV: UTF-8 with a byte order mark, without which Excel shows
     * Korean text garbled. Returns how many values were guarded against running as a formula.
     */
    suspend fun writeCsv(table: OdbTableData, target: DocumentUri): Result<Int> = withContext(ioDispatcher) {
        runCatching {
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_csv_${System.nanoTime()}.csv")
            try {
                val guarded = tempFile.outputStream().use { out ->
                    out.write(DelimitedTextFormat.Encoding.UTF_8.bom)
                    out.bufferedWriter(Charsets.UTF_8).use { OdbCsv.write(table, it) }
                }
                originConnector.writeFromWorkingFile(tempFile, target).getOrThrow()
                guarded
            } finally {
                tempFile.delete()
            }
        }
    }

    private fun requireOriginUnchanged(uri: DocumentUri, baselineModifiedMillis: Long, sessionKey: String?) {
        val current = originConnector.resolveMetadata(uri).getOrNull() ?: return
        if (!current.isModifiedSince(baselineModifiedMillis)) return
        if (sessionKey != null && holdsOurLastWrite(uri, sessionKey)) return
        throw OdbOriginChangedException()
    }

    /** Suppresses false conflicts when a cloud provider re-stamps our own written bytes (#40). */
    private fun holdsOurLastWrite(uri: DocumentUri, sessionKey: String): Boolean {
        val expectedHash = lastWrittenHashes[sessionKey] ?: return false
        val checkFile = File(originConnector.workingSessionsRootDir(), ".odb_origin_check_${System.nanoTime()}")
        return try {
            originConnector.copyToWorkingFile(uri, checkFile).isSuccess &&
                LocalFileState.of(checkFile).contentHash == expectedHash
        } finally {
            checkFile.delete()
        }
    }

    private fun isLegacyPlaceholderFirebird(zipFile: File): Boolean = runCatching {
        ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry(FIREBIRD_DB_ENTRY) ?: return@use false
            if (entry.size != LEGACY_FIREBIRD_PLACEHOLDER.size.toLong()) return@use false
            zip.getInputStream(entry).use { it.readBytes().contentEquals(LEGACY_FIREBIRD_PLACEHOLDER) }
        }
    }.getOrDefault(false)

    /** Tables are told apart by name; the later of two with the same one gets a number. */
    private fun List<OdbTableData>.withUniqueNames(): List<OdbTableData> {
        val taken = map { it.name.lowercase() }.toMutableSet()
        val seen = mutableSetOf<String>()
        return map { table ->
            if (seen.add(table.name.lowercase())) return@map table
            val name = generateSequence(2) { it + 1 }.map { "${table.name}_$it" }.first { taken.add(it.lowercase()) }
            table.copy(name = name)
        }
    }

    private fun readTablesStream(zipFile: File): SerializedOdbPayload? = ZipFile(zipFile).use { zip ->
        val entry = zip.getEntry(TABLES_JSON_ENTRY) ?: return@use null
        if (entry.size > MAX_TABLES_JSON_BYTES) {
            throw ZipLimitExceededException("Tables entry exceeds ${MAX_TABLES_JSON_BYTES / (1024 * 1024)} MiB limit")
        }
        zip.getInputStream(entry).buffered().use { input ->
            val bounded = BoundedInputStream(input, MAX_TABLES_JSON_BYTES, TABLES_JSON_ENTRY)
            json.decodeFromStream(SerializedOdbPayload.serializer(), bounded)
        }
    }

    private fun writeTablesToFile(document: OdbDatabaseDocument, targetFile: File) {
        FileOutputStream(targetFile).buffered().use { out ->
            json.encodeToStream(
                SerializedOdbPayload.serializer(),
                SerializedOdbPayload(tables = document.tables.map { it.toSerialized() }),
                out,
            )
            out.flush()
        }
        if (targetFile.length() > MAX_TABLES_JSON_BYTES) {
            throw ZipLimitExceededException("Tables too large to save")
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val limit: Long,
        private val entryName: String,
    ) : InputStream() {
        private var seen = 0L
        override fun read(): Int {
            val b = delegate.read()
            if (b >= 0 && ++seen > limit) throw ZipLimitExceededException("Entry '$entryName' exceeded $limit bytes")
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = delegate.read(b, off, len)
            if (n > 0) {
                seen += n
                if (seen > limit) throw ZipLimitExceededException("Entry '$entryName' exceeded $limit bytes")
            }
            return n
        }

        override fun close() = delegate.close()
    }

    /**
     * The origin archive being saved over, read lazily: entry metadata comes from the central
     * directory, and only the small entries the studio rewrites are ever decompressed into memory.
     */
    private class BaseArchive(private val zip: ZipFile?) {
        val entries: List<ZipEntry> = zip?.let { BoundedZipReader.listEntries(it) }.orEmpty()
        private val byName = entries.associateBy { it.name }

        operator fun contains(name: String) = name in byName

        fun read(name: String): ByteArray? = byName[name]?.let { entry ->
            zip!!.getInputStream(entry).use {
                BoundedZipReader.readBoundedStream(it, ZipReadLimits.PACKAGE_LIMITS.maxEntryBytes, entry.name)
            }
        }
    }

    /** One entry of the saved archive: new bytes, or an entry of the origin copied through as is. */
    private sealed interface MergedEntry {
        val name: String
        class StreamedFile(override val name: String, val file: File, val method: Int = ZipEntry.DEFLATED) : MergedEntry
        class Fresh(val entry: OdfPackage.Entry) : MergedEntry { override val name get() = entry.name }
        class CopiedFromBase(val source: ZipEntry) : MergedEntry { override val name: String get() = source.name }
    }

    private class MergedArchive(val mimeType: String, val entries: List<MergedEntry>)

    private fun mergeIntoArchive(base: BaseArchive, document: OdbDatabaseDocument, tablesFile: File): MergedArchive {
        val mimeType = base.read(OdfPackage.MIMETYPE_ENTRY)?.toString(Charsets.US_ASCII)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: ODB_MIME_TYPE
        val hasManifest = OdfPackage.MANIFEST_ENTRY in base

        val contentXml = base.read(CONTENT_XML_ENTRY)
            ?.let { bytes ->
                OdbContentXml.withSavedQueries(bytes.toString(Charsets.UTF_8), document.savedQueries)
                    ?.toByteArray(Charsets.UTF_8) ?: bytes
            }
            ?: OdbContentXml.fresh(document.savedQueries).toByteArray(Charsets.UTF_8)

        // Desktop form/report sub-documents are never rewritten; only studio-created ones get a stub.
        val stubs = document.forms
            .filter { form -> base.entries.none { it.name.startsWith("forms/${form.id}/") } }
            .map { form ->
                OdfPackage.Entry(
                    "forms/${form.id}/content.xml",
                    """<form name="${XmlText.escapeAttr(form.name)}" table="${XmlText.escapeAttr(form.boundTable)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            } + document.reports
            .filter { report -> base.entries.none { it.name.startsWith("reports/${report.id}/") } }
            .map { report ->
                OdfPackage.Entry(
                    "reports/${report.id}/content.xml",
                    """<report name="${XmlText.escapeAttr(report.name)}" source="${XmlText.escapeAttr(report.sourceTableOrQuery)}"/>"""
                        .toByteArray(Charsets.UTF_8),
                )
            }
        val studioOwnedPaths = listOf(CONTENT_XML_ENTRY, TABLES_JSON_ENTRY) + stubs.map { it.name }

        val out = mutableListOf<MergedEntry>()
        fun fresh(name: String, bytes: ByteArray, method: Int = ZipEntry.DEFLATED) {
            out += MergedEntry.Fresh(OdfPackage.Entry(name, bytes, method))
        }
        for (entry in base.entries) {
            when {
                entry.name == OdfPackage.MIMETYPE_ENTRY -> Unit // rewritten first, STORED
                entry.name == CONTENT_XML_ENTRY -> fresh(entry.name, contentXml, BoundedZipReader.writableMethod(entry))
                entry.name == TABLES_JSON_ENTRY ->
                    out += MergedEntry.StreamedFile(entry.name, tablesFile, BoundedZipReader.writableMethod(entry))
                entry.name == OdfPackage.MANIFEST_ENTRY -> {
                    val patched = OdfPackage.withManifestEntries(base.read(entry.name)!!.toString(Charsets.UTF_8), studioOwnedPaths)
                    fresh(entry.name, patched.toByteArray(Charsets.UTF_8), BoundedZipReader.writableMethod(entry))
                }
                // Earlier builds of this app wrote a fake 23-byte database that desktop LibreOffice rejects.
                !hasManifest && entry.name == FIREBIRD_DB_ENTRY &&
                    entry.size == LEGACY_FIREBIRD_PLACEHOLDER.size.toLong() &&
                    base.read(entry.name)!!.contentEquals(LEGACY_FIREBIRD_PLACEHOLDER) -> Unit
                else -> out += MergedEntry.CopiedFromBase(entry)
            }
        }
        if (CONTENT_XML_ENTRY !in base) fresh(CONTENT_XML_ENTRY, contentXml)
        if (TABLES_JSON_ENTRY !in base) out += MergedEntry.StreamedFile(TABLES_JSON_ENTRY, tablesFile)
        stubs.forEach { out += MergedEntry.Fresh(it) }
        if (!hasManifest) {
            val manifest = OdfPackage.buildManifest(mimeType, out.map { it.name })
            fresh(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray(Charsets.UTF_8))
        }
        return MergedArchive(mimeType, out)
    }

    /**
     * Writes [merged] to [target]: `mimetype` first and STORED, new entries from memory, and every
     * entry kept from [baseZip] streamed straight across (bounded), so an embedded database of any
     * size never has to fit in the heap.
     */
    private fun writeMergedArchive(target: File, baseZip: ZipFile?, merged: MergedArchive) {
        FileOutputStream(target).use { fos ->
            OdfPackage.writeOdf(fos, merged.mimeType.toByteArray(Charsets.US_ASCII)) { out ->
                var copiedBytes = 0L
                for (item in merged.entries) {
                    when (item) {
                        is MergedEntry.Fresh -> out.put(item.entry)
                        is MergedEntry.StreamedFile -> out.putStream(item.name, item.method) { sink ->
                            item.file.inputStream().buffered().use { input -> input.copyTo(sink) }
                        }
                        is MergedEntry.CopiedFromBase -> out.putCopy(item.source) { sink ->
                            baseZip!!.getInputStream(item.source).use { input ->
                                copiedBytes += copyBounded(input, sink, MAX_COPIED_ARCHIVE_BYTES - copiedBytes, item.name)
                            }
                        }
                    }
                }
            }
            fos.fd.sync()
        }
    }

    private fun copyBounded(input: InputStream, output: OutputStream, budget: Long, entryName: String): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return total
            total += read
            if (total > budget) throw ZipLimitExceededException("ODB archive too large to save (at $entryName)")
            output.write(buffer, 0, read)
        }
    }

    /** The ids (`Obj11`) of the form or report documents under [folder], in archive order. */
    private fun componentIds(entryNames: Set<String>, folder: String): List<String> =
        entryNames.filter { it.startsWith(folder) && it.endsWith("/content.xml") }
            .map { it.removePrefix(folder).substringBefore('/') }
            .distinct()

    private fun isComponentContent(name: String): Boolean =
        (name.startsWith("forms/") || name.startsWith("reports/")) && name.endsWith("/content.xml")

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

    companion object {
        const val TABLES_JSON_ENTRY = "database/tables_data.json"
        const val ODB_MIME_TYPE = OdfFormats.MIME_ODB
        private const val CONTENT_XML_ENTRY = "content.xml"
        private val TAB_SEPARATED_EXTENSIONS = setOf("tsv", "tab")
        private const val FIREBIRD_DB_ENTRY = "database/firebird.fdb"

        /** Upper bound for streamed `database/tables_data.json` (#39). */
        private const val MAX_TABLES_JSON_BYTES = 64L * 1024L * 1024L

        /** Decompressed bytes one save may carry across from the origin (embedded database included). */
        private const val MAX_COPIED_ARCHIVE_BYTES = 2L * 1024L * 1024L * 1024L
        private val LEGACY_FIREBIRD_PLACEHOLDER = "FIREBIRD_EMBEDDED_STORE".toByteArray(Charsets.UTF_8)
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
