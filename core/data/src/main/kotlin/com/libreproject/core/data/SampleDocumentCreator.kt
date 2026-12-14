package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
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
                val (ext, mime) = OdfFormats.extensionAndMimeFor(family)
                val contentXml = when (family) {
                    DocumentFamily.WRITER ->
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
                        """.trimIndent()
                    DocumentFamily.CALC ->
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
                        """.trimIndent()
                    DocumentFamily.IMPRESS ->
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
                            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:automatic-styles>
                            <style:style style:name="gr1" style:family="graphic">
                              <style:graphic-properties draw:fill="none" draw:stroke="none"/>
                            </style:style>
                          </office:automatic-styles>
                          <office:body><office:presentation>
                            <draw:page draw:name="Slide 1">
                              <draw:frame draw:style-name="gr1" svg:x="2cm" svg:y="3cm" svg:width="24cm" svg:height="6cm"><draw:text-box>
                                <text:h>LibreProject Impress</text:h>
                                <text:p>Native Android Presentation Suite</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                            <draw:page draw:name="Slide 2">
                              <draw:frame draw:style-name="gr1" svg:x="2cm" svg:y="2cm" svg:width="24cm" svg:height="10cm"><draw:text-box>
                                <text:h>Architecture Highlights</text:h>
                                <text:p>- Zero-Copy AHardwareBuffer Tiled Rendering</text:p>
                                <text:p>- Adaptive Mobile &amp; Tablet Split-Screen</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                          </office:presentation></office:body>
                        </office:document-content>
                        """.trimIndent()
                    DocumentFamily.DRAW ->
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                            xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0"
                            xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
                            xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                          <office:automatic-styles>
                            <style:style style:name="gr1" style:family="graphic">
                              <style:graphic-properties draw:fill="none" draw:stroke="none"/>
                            </style:style>
                          </office:automatic-styles>
                          <office:body><office:drawing>
                            <draw:page draw:name="Diagram 1">
                              <draw:frame draw:style-name="gr1" svg:x="2cm" svg:y="2cm" svg:width="17cm" svg:height="5cm"><draw:text-box>
                                <text:h>LibreProject Vector Canvas</text:h>
                                <text:p>Layers, Connectors, and Bezier Shapes</text:p>
                              </draw:text-box></draw:frame>
                            </draw:page>
                          </office:drawing></office:body>
                        </office:document-content>
                        """.trimIndent()
                    DocumentFamily.MATH ->
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <math xmlns="http://www.w3.org/1998/Math/MathML">
                          <semantics>
                            <annotation encoding="StarMath 5.0">f(x) = int from {0} to {infinity} e^{-x^2} dx = sqrt{pi} over 2</annotation>
                          </semantics>
                        </math>
                        """.trimIndent()
                    DocumentFamily.BASE ->
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                            xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" office:version="1.3">
                          <office:body><office:database>
                            <db:data-source><db:connection-data><db:connection-resource xlink:href="sdbc:embedded:firebird" xmlns:xlink="http://www.w3.org/1999/xlink"/></db:connection-data></db:data-source>
                            <db:queries><db:query db:name="ActiveInventory" db:command="SELECT * FROM ITEMS"/></db:queries>
                          </office:database></office:body>
                        </office:document-content>
                        """.trimIndent()
                }

                val prefix = titleBase?.takeIf { it.isNotBlank() } ?: family.name.lowercase().replaceFirstChar { it.uppercase() }
                val targetFile = File(docsDir, "${prefix}_$stamp.$ext")
                val entries = mutableListOf(OdfPackage.Entry("content.xml", contentXml.toByteArray(Charsets.UTF_8)))
                if (family == DocumentFamily.BASE) {
                    // No placeholder database file: desktop LibreOffice creates the embedded Firebird
                    // database on first use, whereas a fake database file makes the .odb unopenable.
                    entries += OdfPackage.Entry(
                        OdbDatabaseRepository.TABLES_JSON_ENTRY,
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
                    entries += OdfPackage.Entry(
                        "forms/Obj11/content.xml",
                        """<form name="MainForm" table="ITEMS"/>""".toByteArray(Charsets.UTF_8),
                    )
                    entries += OdfPackage.Entry(
                        "reports/Rep11/content.xml",
                        """<report name="InventorySummary" source="ITEMS"/>""".toByteArray(Charsets.UTF_8),
                    )
                }
                val manifest = OdfPackage.buildManifest(mime, entries.map { it.name })
                entries += OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray(Charsets.UTF_8))
                OdfPackage.writeAtomically(targetFile, mime, entries)
                DocumentUri(targetFile.toURI().toString())
            }
        }
}
