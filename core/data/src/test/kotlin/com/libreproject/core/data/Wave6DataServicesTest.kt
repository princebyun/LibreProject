package com.libreproject.core.data

import com.libreproject.core.data.db.RecentDocumentEntity
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class Wave6DataServicesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeZip(file: File, entries: Map<String, String>) {
        ZipOutputStream(file.outputStream()).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
    }

    @Test
    fun drawLayerReaderParsesRealLayersOrderVisibilityAndLock() {
        val odg = tempFolder.newFile("diagram.odg")
        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-styles
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0">
              <office:master-styles>
                <draw:layer-set>
                  <draw:layer draw:name="layout" draw:display="always" draw:protected="false"/>
                  <draw:layer draw:name="controls" draw:display="none" draw:protected="true"/>
                  <draw:layer draw:name="Annotations" draw:display="screen" draw:protected="false"/>
                </draw:layer-set>
              </office:master-styles>
            </office:document-styles>
        """.trimIndent()
        writeZip(odg, mapOf("styles.xml" to stylesXml))

        val layers = DrawLayerReader.read(odg)
        assertNotNull(layers)
        assertEquals(3, layers!!.size)
        assertEquals("layout", layers[0].internalName)
        assertTrue(layers[0].isVisible)
        assertFalse(layers[0].isLocked)
        assertEquals("controls", layers[1].internalName)
        assertFalse(layers[1].isVisible)
        assertTrue(layers[1].isLocked)
        assertEquals("Annotations", layers[2].name)
        assertEquals("Annotations", layers[2].internalName)
        assertTrue(layers[2].isVisible)
    }

    @Test
    fun presentationNotesParserPreservesLineBreaksTabsAndSpaces() {
        val odp = tempFolder.newFile("deck.odp")
        val contentXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"
                xmlns:presentation="urn:oasis:names:tc:opendocument:xmlns:presentation:1.0"
                xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
              <office:body>
                <office:presentation>
                  <draw:page draw:name="page1">
                    <presentation:notes>
                      <draw:frame presentation:class="notes">
                        <draw:text-box>
                          <text:p>Line1<text:line-break/>Line2<text:tab/>Col<text:s text:c="3"/>End</text:p>
                        </draw:text-box>
                      </draw:frame>
                    </presentation:notes>
                  </draw:page>
                </office:presentation>
              </office:body>
            </office:document-content>
        """.trimIndent()
        writeZip(odp, mapOf("content.xml" to contentXml))

        val notes = PresentationNotesParser.read(odp)
        assertEquals("Line1\nLine2\tCol   End", notes[0])
    }

    @Test
    fun documentFontAuditorFindsMissingDesktopFontsAndHonorsCustomVault() {
        val odt = tempFolder.newFile("styled.odt")
        val contentXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content
                xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:style="urn:oasis:names:tc:opendocument:xmlns:style:1.0"
                xmlns:svg="urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0">
              <office:font-face-decls>
                <style:font-face style:name="Liberation Sans" svg:font-family="'Liberation Sans'"/>
                <style:font-face style:name="BatangChe" svg:font-family="BatangChe"/>
                <style:font-face style:name="CompanyBrandSans" svg:font-family="'CompanyBrandSans'"/>
                <style:font-face style:name="Unused" svg:font-family="'Unused Desktop Font'"/>
              </office:font-face-decls>
              <style:style style:name="P1">
                <style:text-properties style:font-name="Liberation Sans" style:font-name-asian="BatangChe"/>
              </style:style>
              <style:style style:name="P2">
                <style:text-properties style:font-name="CompanyBrandSans"/>
              </style:style>
            </office:document-content>
        """.trimIndent()
        writeZip(odt, mapOf("content.xml" to contentXml))

        val missingBefore = DocumentFontAuditor.findMissingFonts(odt, emptyList())
        assertEquals(listOf("BatangChe", "CompanyBrandSans"), missingBefore)

        val missingWithCustom = DocumentFontAuditor.findMissingFonts(odt, listOf("CompanyBrandSans"))
        assertEquals(listOf("BatangChe"), missingWithCustom)
    }

    @Test
    fun storageMaintenanceStoreMeasuresAndClearsVersionsAndTempCaches() = runTest {
        val root = tempFolder.newFolder("app_root")
        val sessionsRoot = File(root, "working_sessions").apply { mkdirs() }
        val connector = FileOriginConnector(sessionsRoot)
        val store = StorageMaintenanceStore(connector, Dispatchers.Unconfined)

        val appDoc = File(connector.appDocumentsDir().apply { mkdirs() }, "doc.odt").apply { writeBytes(ByteArray(1200)) }
        val versionFile = File(File(sessionsRoot, DocumentVersionFiles.VERSIONS_DIR), "v1.odt").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2400))
        }
        val printTemp = File(File(sessionsRoot, WorkingCopyCoordinator.PRINT_SPOOL_DIR), "p1.pdf").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(3600))
            setLastModified(System.currentTimeMillis() - 2L * 60L * 60L * 1000L)
        }
        val beingPrinted = File(printTemp.parentFile, "p2.pdf").apply { writeBytes(ByteArray(10)) }

        val usage = store.measureUsage()
        assertEquals(1200L, usage.appDocumentsBytes)
        assertEquals(2400L, usage.versionsBytes)
        assertEquals(3610L, usage.tempCachesBytes)

        val freedVersions = store.clearVersionHistory()
        assertEquals(2400L, freedVersions)
        assertFalse(versionFile.exists())
        assertTrue(appDoc.exists())

        val freedCaches = store.clearTempCaches()
        assertEquals(3600L, freedCaches)
        assertFalse(printTemp.exists())
        assertTrue("may still be read", beingPrinted.exists())
        assertTrue(appDoc.exists())
    }

    @Test
    fun recentDocumentsStoreRenamesAppDocumentAndPrunesExternalRecentsAt200() = runTest {
        val sessionsRoot = tempFolder.newFolder("sessions_rename")
        val connector = FileOriginConnector(sessionsRoot)
        val dao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val store = RecentDocumentsStore(
            recentDocumentDao = dao,
            sessionJournalDao = journalDao,
            originConnector = connector,
            ioDispatcher = Dispatchers.Unconfined,
        )

        val originalFile = File(connector.appDocumentsDir().apply { mkdirs() }, "Draft.odt").apply { writeText("hello") }
        val originalUri = DocumentUri(originalFile.toURI().toString())
        dao.upsert(
            RecentDocumentEntity(
                uriRaw = originalUri.raw,
                displayName = "Draft.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
                familyName = DocumentFamily.WRITER.name,
                lastOpenedEpochMillis = 100L,
                fileSizeBytes = 5L,
                isPinned = true,
            ),
        )

        val renamedUri = store.renameAppDocument(originalUri, "Final Report").getOrThrow().uri
        assertFalse(originalFile.exists())
        val renamedFile = File(connector.appDocumentsDir(), "Final Report.odt")
        assertTrue(renamedFile.exists())
        assertEquals(renamedFile.toURI().toString(), renamedUri.raw)

        val listed = store.observeRecentDocuments().first()
        assertEquals(1, listed.size)
        assertEquals("Final Report.odt", listed[0].displayName)
        assertTrue(listed[0].isPinned)

        // Seed 205 unpinned external entries and verify recordOpened prunes excess beyond 200 (G8).
        for (i in 1..205) {
            dao.upsert(
                RecentDocumentEntity(
                    uriRaw = "content://provider/doc/$i",
                    displayName = "Ext_$i.docx",
                    mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    familyName = DocumentFamily.WRITER.name,
                    lastOpenedEpochMillis = i.toLong(),
                    fileSizeBytes = 100L,
                    isPinned = false,
                ),
            )
        }
        store.recordOpened(
            uri = DocumentUri("content://provider/doc/999"),
            displayName = "Newest.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            family = DocumentFamily.WRITER,
            sizeBytes = 100L,
        )
        val external = dao.observeAll().first().map { it.uriRaw }.filterNot { it.startsWith("file:") }
        assertEquals(200, external.size)
        assertTrue("content://provider/doc/999" in external)
        assertFalse("content://provider/doc/1" in external)
        assertEquals(1, dao.observeAll().first().count { it.uriRaw == renamedUri.raw })
    }

    @Test
    fun readBoundedUtf8TextRejectsOversizedDroppedFiles() {
        val sessionsRoot = tempFolder.newFolder("bounded_drop")
        val connector = FileOriginConnector(sessionsRoot)

        val small = tempFolder.newFile("small.txt").apply { writeText("Hello\nWorld") }
        val ok = connector.readBoundedUtf8Text(DocumentUri(small.toURI().toString()), maxBytes = 64)
        assertEquals("Hello\nWorld", ok.getOrThrow())

        val large = tempFolder.newFile("large.txt").apply { writeBytes(ByteArray(128) { 'A'.code.toByte() }) }
        val rejected = connector.readBoundedUtf8Text(DocumentUri(large.toURI().toString()), maxBytes = 64)
        assertTrue(rejected.exceptionOrNull() is DroppedTextTooLargeException)
    }

    @Test
    fun safMetadataRulesAndRecentDocumentsStoreRenameExternalDocuments() = runTest {
        assertTrue(SafMetadataRules.canRename(SafDocumentRow(documentFlags = SafMetadataRules.FLAG_SUPPORTS_RENAME)))
        assertFalse(SafMetadataRules.canRename(SafDocumentRow(documentFlags = SafMetadataRules.FLAG_SUPPORTS_WRITE)))
        assertFalse(SafMetadataRules.canRename(SafDocumentRow(documentFlags = null, hasWriteGrant = true)))

        val sessionsRoot = tempFolder.newFolder("sessions_ext_rename")
        val backing = tempFolder.newFile("External.docx").apply { writeText("v1") }
        val oldUri = DocumentUri("content://provider/document/External.docx")
        val newUri = DocumentUri("content://provider/document/Renamed%20Doc.docx")
        var currentUri = oldUri
        var currentName = "External.docx"

        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsRoot
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.success(
                OriginFileMetadata(
                    displayName = if (uri == currentUri) currentName else "External.docx",
                    mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    sizeBytes = backing.length(),
                    lastModifiedMillis = backing.lastModified(),
                    isWritable = true,
                    isRenameable = true,
                ),
            )
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                destinationFile.parentFile?.mkdirs()
                backing.copyTo(destinationFile, overwrite = true).length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(backing, overwrite = true)
            }
            override fun renameOrigin(uri: DocumentUri, newDisplayName: String): Result<DocumentUri> {
                assertEquals(oldUri, uri)
                assertEquals("Renamed Doc.docx", newDisplayName)
                currentUri = newUri
                currentName = newDisplayName
                return Result.success(newUri)
            }
        }
        val dao = InMemoryRecentDocumentDao()
        val journalDao = InMemorySessionJournalDao()
        val versions = DocumentVersionFiles(connector)
        versions.keepCurrent(oldUri)
        dao.upsert(
            RecentDocumentEntity(
                uriRaw = oldUri.raw,
                displayName = "External.docx",
                mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                familyName = DocumentFamily.WRITER.name,
                lastOpenedEpochMillis = 500L,
                fileSizeBytes = backing.length(),
                isPinned = true,
            ),
        )

        val store = RecentDocumentsStore(dao, journalDao, connector, Dispatchers.Unconfined)
        val renamed = store.renameDocument(oldUri, "Renamed Doc").getOrThrow()
        assertEquals(newUri, renamed.uri)
        assertEquals("Renamed Doc.docx", renamed.displayName)
        assertTrue(renamed.isPinned)
        assertFalse(renamed.isStoredInApp)
        assertTrue(versions.list(oldUri).isEmpty())
        assertEquals(1, versions.list(newUri).size)

        // Unsupported external connector fails with DocumentRenameUnsupportedException.
        val readonlyConnector = FileOriginConnector(sessionsRoot, fixedSource = backing, isRenameable = false)
        val readonlyStore = RecentDocumentsStore(dao, journalDao, readonlyConnector, Dispatchers.Unconfined)
        val unsupported = readonlyStore.renameDocument(newUri, "Other")
        assertTrue(unsupported.exceptionOrNull() is DocumentRenameUnsupportedException)
    }
}
