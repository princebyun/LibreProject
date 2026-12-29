package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.ExportFormat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates clean, standards-compliant blank documents in both Microsoft Office Open XML
 * (`.docx`, `.xlsx`, `.pptx`) and OpenDocument (`.odt`, `.ods`, `.odp`, `.odg`, `.odf`, `.odb`)
 * formats across all 6 LibreOffice apps.
 */
@Singleton
class SampleDocumentCreator @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun createNewDocument(
        family: DocumentFamily,
        titleBase: String? = null,
        format: ExportFormat? = null,
        preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
    ): Result<DocumentUri> = withContext(ioDispatcher) {
        suspendRunCatching {
            val docsDir = originConnector.appDocumentsDir().apply { mkdirs() }
            val resolvedExt = resolveCreationExtension(family, format, preference)
            val defaultPrefix = family.name.lowercase().replaceFirstChar { it.uppercase() }
            // Unified NFC sanitizer stripping only known office extensions (#36) + sequential numbering (#56).
            val baseName = if (titleBase.isNullOrBlank()) {
                defaultPrefix
            } else {
                OfficeFormats.sanitizeDocumentBaseName(titleBase, fallback = defaultPrefix)
            }
            val targetFile = uniqueSequentialFile(docsDir, baseName, resolvedExt)
            writeBlankDocumentFile(family, resolvedExt, targetFile)
            DocumentUri(targetFile.toURI().toString())
        }
    }

    private fun uniqueSequentialFile(dir: File, baseName: String, ext: String): File {
        val direct = File(dir, "$baseName.$ext")
        if (!direct.exists()) return direct
        return generateSequence(2) { it + 1 }
            .map { n -> File(dir, "$baseName ($n).$ext") }
            .first { !it.exists() }
    }

    /**
     * Generates a blank document of [family] in [format] and writes it directly to an external
     * SAF `content://` or local `file://` [targetUri] chosen by the user.
     */
    suspend fun createNewDocumentAtUri(
        family: DocumentFamily,
        targetUri: DocumentUri,
        format: ExportFormat? = null,
        preference: DocumentFormatPreference = DocumentFormatPreference.OFFICE_OPEN_XML,
    ): Result<DocumentUri> = withContext(ioDispatcher) {
        suspendRunCatching {
            val resolvedExt = resolveCreationExtension(family, format, preference)
            val tempDir = File(originConnector.workingSessionsRootDir(), ".new_doc_staging").apply { mkdirs() }
            val stagingFile = File(tempDir, "new_${System.nanoTime()}.$resolvedExt")
            try {
                writeBlankDocumentFile(family, resolvedExt, stagingFile)
                originConnector.writeFromWorkingFile(stagingFile, targetUri).getOrThrow()
            } finally {
                runCatching { stagingFile.delete() }
            }
            targetUri
        }
    }

    private fun resolveCreationExtension(
        family: DocumentFamily,
        format: ExportFormat?,
        preference: DocumentFormatPreference,
    ): String {
        if (family == DocumentFamily.BASE) return "odb"
        if (format != null && format in ExportFormat.creatableFormatsFor(family)) {
            return format.extension
        }
        return ExportFormat.defaultCreateFormatFor(family, preference).extension
    }

    private fun writeBlankDocumentFile(family: DocumentFamily, extension: String, targetFile: File) {
        when (extension.lowercase()) {
            "docx" -> OoxmlPackageBuilder.writeBlankDocx(targetFile)
            "xlsx" -> OoxmlPackageBuilder.writeBlankXlsx(targetFile)
            "pptx" -> OoxmlPackageBuilder.writeBlankPptx(targetFile)
            else -> writeBlankOdfFile(family, targetFile)
        }
    }

    private fun writeBlankOdfFile(family: DocumentFamily, targetFile: File) {
        val (_, mime) = OdfFormats.extensionAndMimeFor(family)
        val contentXml = when (family) {
            DocumentFamily.WRITER ->
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                    xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0" office:version="1.3">
                  <office:body><office:text>
                    <text:p/>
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
                    <table:table table:name="Sheet1">
                      <table:table-row>
                        <table:table-cell/>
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
                      <draw:frame draw:style-name="gr1" svg:x="2cm" svg:y="3cm" svg:width="24cm" svg:height="4cm"><draw:text-box>
                        <text:p/>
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
                    <draw:page draw:name="Page 1"/>
                  </office:drawing></office:body>
                </office:document-content>
                """.trimIndent()
            DocumentFamily.MATH ->
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <math xmlns="http://www.w3.org/1998/Math/MathML">
                  <semantics>
                    <annotation encoding="StarMath 5.0">f(x) = x</annotation>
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
    }
}
