package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbArchiveSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates standards-compliant OpenDocument (.odt/.ods/.odp/.odg/.odf/.odb) files
 * for blank creation and immediate on-device verification across all 6 LibreOffice apps.
 */
@Singleton
class SampleDocumentCreator @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun createNewDocument(family: DocumentFamily, titleBase: String? = null): Result<DocumentUri> =
        withContext(ioDispatcher) {
            runCatching {
                val docsDir = File(originConnector.workingSessionsRootDir().parentFile, "local_documents").apply {
                    mkdirs()
                }
                val stamp = System.currentTimeMillis()
                val (ext, mime, contentXml) = when (family) {
                    DocumentFamily.WRITER -> Triple(
                        "odt",
                        "application/vnd.oasis.opendocument.text",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:body><office:text>
                            <text:h>LibreProject Writer Document</text:h>
                            <text:p>Created with LibreOffice Android Native Architecture (Milestone 1).</text:p>
                            <text:p>Pinch to zoom, pan smoothly at 60fps via HardwareBuffer tiles, and inspect pages.</text:p>
                          </office:text></office:body>
                        </office:document-content>
                        """.trimIndent(),
                    )
                    DocumentFamily.CALC -> Triple(
                        "ods",
                        "application/vnd.oasis.opendocument.spreadsheet",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:body><office:spreadsheet>
                            <table:table table:name="Summary">
                              <table:table-row>
                                <table:table-cell><text:p>Category</text:p></table:table-cell>
                                <table:table-cell><text:p>Q1</text:p></table:table-cell>
                                <table:table-cell><text:p>Q2</text:p></table:table-cell>
                                <table:table-cell><text:p>Total</text:p></table:table-cell>
                              </table:table-row>
                              <table:table-row>
                                <table:table-cell><text:p>Engineering</text:p></table:table-cell>
                                <table:table-cell><text:p>420</text:p></table:table-cell>
                                <table:table-cell><text:p>480</text:p></table:table-cell>
                                <table:table-cell><text:p>900</text:p></table:table-cell>
                              </table:table-row>
                            </table:table>
                            <table:table table:name="Forecast">
                              <table:table-row>
                                <table:table-cell><text:p>Quarter</text:p></table:table-cell>
                                <table:table-cell><text:p>Target</text:p></table:table-cell>
                              </table:table-row>
                              <table:table-row>
                                <table:table-cell><text:p>Q3</text:p></table:table-cell>
                                <table:table-cell><text:p>1200</text:p></table:table-cell>
                              </table:table-row>
                            </table:table>
                          </office:spreadsheet></office:body>
                        </office:document-content>
                        """.trimIndent(),
                    )
                    DocumentFamily.IMPRESS -> Triple(
                        "odp",
                        "application/vnd.oasis.opendocument.presentation",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:body><office:presentation>
                            <draw:page draw:name="Slide 1">
                              <draw:frame><draw:text-box>
                                <text:h>LibreProject Impress</text:h>
                                <text:p>Native Android Presentation Suite</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                            <draw:page draw:name="Slide 2">
                              <draw:frame><draw:text-box>
                                <text:h>Architecture Highlights</text:h>
                                <text:p>- Zero-Copy AHardwareBuffer Tiled Rendering</text:p>
                                <text:p>- Adaptive Mobile &amp; Tablet Split-Screen</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                          </office:presentation></office:body>
                        </office:document-content>
                        """.trimIndent(),
                    )
                    DocumentFamily.DRAW -> Triple(
                        "odg",
                        "application/vnd.oasis.opendocument.graphics",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:body><office:drawing>
                            <draw:page draw:name="Diagram 1">
                              <draw:frame><draw:text-box>
                                <text:h>LibreProject Vector Canvas</text:h>
                                <text:p>Layers, Connectors, and Bezier Shapes</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                          </office:drawing></office:body>
                        </office:document-content>
                        """.trimIndent(),
                    )
                    DocumentFamily.MATH -> Triple(
                        "odf",
                        "application/vnd.oasis.opendocument.formula",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <math xmlns="http://www.w3.org/1998/Math/MathML">
                          <semantics>
                            <annotation encoding="StarMath 5.0">f(x) = int from {0} to {infinity} e^{-x^2} dx = sqrt{pi} over 2</annotation>
                          </semantics>
                        </math>
                        """.trimIndent(),
                    )
                    DocumentFamily.BASE -> Triple(
                        "odb",
                        "application/vnd.oasis.opendocument.database",
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" office:version="1.3">
                          <office:body><office:database>
                            <db:data-source><db:connection-data><db:connection-resource xlink:href="sdbc:embedded:firebird" xmlns:xlink="http://www.w3.org/1999/xlink"/></db:connection-data></db:data-source>
                            <db:queries><db:query db:name="ActiveInventory" db:command="SELECT * FROM ITEMS"/></db:queries>
                          </office:database></office:body>
                        </office:document-content>
                        """.trimIndent(),
                    )
                }

                val prefix = titleBase?.takeIf { it.isNotBlank() } ?: family.name.lowercase().replaceFirstChar { it.uppercase() }
                val targetFile = File(docsDir, "${prefix}_$stamp.$ext")
                ZipOutputStream(targetFile.outputStream().buffered()).use { zip ->
                    zip.putNextEntry(ZipEntry("mimetype"))
                    zip.write(mime.toByteArray(Charsets.US_ASCII))
                    zip.closeEntry()

                    zip.putNextEntry(ZipEntry("content.xml"))
                    zip.write(contentXml.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()

                    if (family == DocumentFamily.BASE) {
                        zip.putNextEntry(ZipEntry("database/firebird.fdb"))
                        zip.write("FIREBIRD_EMBEDDED_STORE".toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry(OdbDatabaseRepository.TABLES_JSON_ENTRY))
                        zip.write(
                            """
                            {
                              "tables": [
                                {
                                  "name": "ITEMS",
                                  "columns": [
                                    {"name": "ID", "type": "INTEGER", "isPrimaryKey": true},
                                    {"name": "NAME", "type": "TEXT", "isPrimaryKey": false},
                                    {"name": "CATEGORY", "type": "TEXT", "isPrimaryKey": false},
                                    {"name": "QTY", "type": "INTEGER", "isPrimaryKey": false},
                                    {"name": "PRICE", "type": "REAL", "isPrimaryKey": false}
                                  ],
                                  "rows": [
                                    ["1", "Android Tablet Pro", "Hardware", "14", "890000"],
                                    ["2", "Stylus Pen Gen2", "Accessory", "42", "129000"],
                                    ["3", "USB-C Dock 4K", "Accessory", "8", "78000"]
                                  ]
                                }
                              ]
                            }
                            """.trimIndent().toByteArray(Charsets.UTF_8),
                        )
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("forms/Obj11/content.xml"))
                        zip.write("""<form name="MainForm" table="ITEMS"/>""".toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                        zip.putNextEntry(ZipEntry("reports/Rep11/content.xml"))
                        zip.write("""<report name="InventorySummary" source="ITEMS"/>""".toByteArray(Charsets.UTF_8))
                        zip.closeEntry()
                    }
                }
                DocumentUri(targetFile.toURI().toString())
            }
        }
}

@Singleton
class OdbArchiveInspector @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun inspect(originUri: DocumentUri): Result<OdbArchiveSummary> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val tempFile = File(originConnector.workingSessionsRootDir(), "odb_inspect_${System.nanoTime()}.odb")
            try {
                originConnector.copyToWorkingFile(originUri, tempFile).getOrThrow()
                val entries = mutableListOf<String>()
                var contentXml = ""
                ZipInputStream(tempFile.inputStream().buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        entries += entry.name
                        if (entry.name == "content.xml") {
                            contentXml = zip.readBytes().toString(Charsets.UTF_8)
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                val engine = when {
                    entries.any { it.contains("firebird", ignoreCase = true) } ||
                        contentXml.contains("firebird", ignoreCase = true) -> "Embedded Firebird"
                    entries.any { it.contains("hsqldb", ignoreCase = true) || it.startsWith("database/script") } ->
                        "Legacy HSQLDB (Firebird Migration Required)"
                    else -> "External / Standard ODB"
                }
                val queryRegex = Regex("""db:name="([^"]+)"""")
                val queries = queryRegex.findAll(contentXml).map { it.groupValues[1] }.distinct().toList()
                val tables = entries.filter { it.startsWith("database/") && !it.endsWith("/") }
                val forms = entries.filter { it.startsWith("forms/") && it.endsWith("content.xml") }
                    .map { it.removePrefix("forms/").substringBefore('/') }
                val reports = entries.filter { it.startsWith("reports/") && it.endsWith("content.xml") }
                    .map { it.removePrefix("reports/").substringBefore('/') }

                OdbArchiveSummary(
                    displayName = meta.displayName,
                    databaseEngine = engine,
                    tableEntries = tables,
                    queryEntries = queries,
                    formEntries = forms,
                    reportEntries = reports,
                )
            } finally {
                tempFile.delete()
            }
        }
    }
}
