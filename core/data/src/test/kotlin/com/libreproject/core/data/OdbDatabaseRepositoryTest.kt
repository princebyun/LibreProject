package com.libreproject.core.data

import com.libreproject.core.common.OdfPackage
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentFormatPreference
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbColumnSpec
import com.libreproject.core.model.OdbSavedQuery
import com.libreproject.core.model.OdbTableData
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class OdbDatabaseRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val desktopContentXml = """
        <?xml version="1.0" encoding="UTF-8"?>
        <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" xmlns:xlink="http://www.w3.org/1999/xlink" office:version="1.3">
          <office:body><office:database>
            <db:data-source><db:connection-data><db:connection-resource xlink:href="sdbc:embedded:firebird"/></db:connection-data><db:application-connection-settings db:is-table-name-length-limited="false"/></db:data-source>
            <db:forms><db:component db:name="Customers" xlink:href="forms/Obj11" db:as-template="false"/></db:forms>
            <db:queries><db:query db:name="Recent" db:command="SELECT * FROM &quot;ORDERS&quot; WHERE &quot;ID&quot; &gt; 10" db:escape-processing="false"><db:order-statement db:command="ID"/></db:query></db:queries>
          </office:database></office:body>
        </office:document-content>
    """.trimIndent()

    private val desktopManifest = """
        <?xml version="1.0" encoding="UTF-8"?>
        <manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">
         <manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="application/vnd.oasis.opendocument.database"/>
         <manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/>
         <manifest:file-entry manifest:full-path="settings.xml" manifest:media-type="text/xml"/>
         <manifest:file-entry manifest:full-path="database/firebird.fdb" manifest:media-type=""/>
         <manifest:file-entry manifest:full-path="forms/Obj11/content.xml" manifest:media-type="text/xml"/>
        </manifest:manifest>
    """.trimIndent()

    private val firebirdBytes = Random(42).nextBytes(64 * 1024)
    private val desktopFormXml = """<office:document-content office:version="1.3"><form:form form:name="Standard" form:command="CUSTOMERS"/></office:document-content>"""

    @Test
    fun sameQueryNameInDifferentFolders_staysTwoQueries_andOnlyTheEditedOneChanges() {
        val content = """<office:database><db:queries><db:query-collection db:name="Sales"><db:query db:name="Top" db:command="SELECT 1"/>""" +
            """<db:query-collection db:name="2026 &amp; on"><db:query db:name="Top" db:command="SELECT 2"><x/></db:query></db:query-collection>""" +
            """<db:query-collection db:name="Empty"/></db:query-collection><db:query db:command="SELECT 3" db:name="Top"/></db:queries></office:database>"""
        val queries = OdbContentXml.savedQueries(content)
        assertEquals(listOf("Sales/Top", "Sales/2026 & on/Top", "Top"), queries.map { it.path })
        assertEquals(null, OdbContentXml.withSavedQueries(content, queries))

        val edited = queries.map { if (it.sql == "SELECT 2") it.copy(sql = "SELECT 22") else it }
        val patched = OdbContentXml.withSavedQueries(content, edited)!!
        assertEquals(edited, OdbContentXml.savedQueries(patched))
        assertEquals(content.replace("SELECT 2", "SELECT 22"), patched)

        val removed = OdbContentXml.withSavedQueries(content, queries.filterNot { it.folder == "Sales" })!!
        assertEquals(listOf("Sales/2026 & on/Top", "Top"), OdbContentXml.savedQueries(removed).map { it.path })
    }

    @Test
    fun tablesWithTheSameName_areToldApartWhenOpened() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val connector = FileOriginConnector(tempFolder.newFolder("same"))
        val uri = SampleDocumentCreator(connector, dispatcher).createNewDocument(DocumentFamily.BASE, "Same").getOrThrow()
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val opened = repo.openDatabase(uri).getOrThrow()
        val columns = listOf(OdbColumnSpec("ID", "INTEGER", true))
        val tables = listOf("A", "a", "A_2", "B").mapIndexed { index, name -> OdbTableData(name, columns, listOf(listOf("$index"))) }
        repo.saveDatabase(opened.copy(tables = tables)).getOrThrow()

        val reopened = repo.openDatabase(uri).getOrThrow().tables
        assertEquals(listOf("A", "a_3", "A_2", "B"), reopened.map { it.name })
        assertEquals(tables.map { it.rows }, reopened.map { it.rows })
    }

    @Test
    fun formAndReportNames_areReadWithoutTheirXmlEscapes() {
        assertEquals(mapOf("forms/Obj1" to "Q&A \"새\""), OdbContentXml.componentNames("""<db:component xlink:href="forms/Obj1/" db:name="Q&amp;A &quot;새&quot;"/>"""))
        assertEquals("R&D", OdbContentXml.firstAttribute("""<form name="x" table="R&amp;D"/>""", "table"))
    }

    @Test
    fun desktopOdb_opensWithoutFakeTables_andSavePreservesEveryEntryItDoesNotOwn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = writeDesktopOdb(tempFolder.newFile("Shop.odb"))
        val repo = OdbDatabaseRepository(FileOriginConnector(tempFolder.newFolder("work")), dispatcher)
        val uri = DocumentUri(origin.toURI().toString())

        val opened = repo.openDatabase(uri).getOrThrow()
        assertTrue("no sample tables for a desktop archive", opened.tables.isEmpty())
        assertEquals(listOf(OdbSavedQuery("Recent", """SELECT * FROM "ORDERS" WHERE "ID" > 10""")), opened.savedQueries)
        assertEquals(listOf("Customers"), opened.forms.map { it.name })
        assertTrue(opened.reports.isEmpty())

        val edited = opened.copy(
            tables = listOf(OdbTableData("NOTES", listOf(OdbColumnSpec("ID", "INTEGER", true)), listOf(listOf("1")))),
            savedQueries = opened.savedQueries + OdbSavedQuery("AllNotes", "SELECT * FROM NOTES"),
        )
        repo.saveDatabase(edited).getOrThrow()

        ZipFile(origin).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertEquals("mimetype", names.first())
            assertEquals(ZipEntry.STORED, zip.getEntry("mimetype").method)
            assertArrayEquals(firebirdBytes, zip.read("database/firebird.fdb"))
            assertEquals(desktopFormXml, zip.read("forms/Obj11/content.xml").decodeToString())
            assertEquals("<settings/>", zip.read("settings.xml").decodeToString())

            val manifest = zip.read(OdfPackage.MANIFEST_ENTRY).decodeToString()
            assertTrue(manifest.contains("""manifest:full-path="database/firebird.fdb""""))
            assertTrue(manifest.contains("""manifest:full-path="${OdbDatabaseRepository.TABLES_JSON_ENTRY}""""))

            val content = zip.read("content.xml").decodeToString()
            assertTrue("data source kept", content.contains("db:application-connection-settings"))
            assertTrue("form registry kept", content.contains("""<db:component db:name="Customers""""))
            assertTrue(
                "unchanged query keeps its original element",
                content.contains("""db:escape-processing="false"><db:order-statement db:command="ID"/></db:query>"""),
            )
            assertTrue(content.contains("""<db:query db:name="AllNotes" db:command="SELECT * FROM NOTES"/>"""))
            assertFalse(names.any { it.startsWith("forms/") && it != "forms/Obj11/content.xml" })
        }

        val reopened = repo.openDatabase(uri).getOrThrow()
        assertEquals(listOf("NOTES"), reopened.tables.map { it.name })
        assertEquals(listOf("Recent", "AllNotes"), reopened.savedQueries.map { it.name })
    }

    @Test
    fun embeddedDatabaseLargerThanAnInMemoryEntry_opensAndSurvivesSaveByStreaming() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        // Bigger than the 64 MiB a whole-archive in-memory read allows for one entry.
        val bigSize = 80L * 1024L * 1024L
        val bigCrc = CRC32()
        val chunk = ByteArray(1024 * 1024) { (it % 251).toByte() }
        val storedBytes = Random(7).nextBytes(100_000)
        val origin = tempFolder.newFile("Big.odb")
        ZipOutputStream(origin.outputStream().buffered()).use { zip ->
            val mime = "application/vnd.oasis.opendocument.database".toByteArray()
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                },
            )
            zip.write(mime); zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml")); zip.write(desktopContentXml.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("database/firebird.fdb"))
            repeat((bigSize / chunk.size).toInt()) { zip.write(chunk); bigCrc.update(chunk) }
            zip.closeEntry()
            zip.putNextEntry(
                ZipEntry("database/stored.bin").apply {
                    method = ZipEntry.STORED
                    size = storedBytes.size.toLong()
                    compressedSize = storedBytes.size.toLong()
                    crc = CRC32().apply { update(storedBytes) }.value
                },
            )
            zip.write(storedBytes); zip.closeEntry()
            zip.putNextEntry(ZipEntry(OdfPackage.MANIFEST_ENTRY)); zip.write(desktopManifest.toByteArray()); zip.closeEntry()
        }
        val repo = OdbDatabaseRepository(FileOriginConnector(tempFolder.newFolder("work_big")), dispatcher)
        val uri = DocumentUri(origin.toURI().toString())

        val opened = repo.openDatabase(uri).getOrThrow()
        repo.saveDatabase(opened.copy(savedQueries = opened.savedQueries + OdbSavedQuery("Q", "SELECT 1"))).getOrThrow()

        ZipFile(origin).use { zip ->
            val big = zip.getEntry("database/firebird.fdb")
            assertEquals(bigSize, big.size)
            assertEquals(bigCrc.value, big.crc)
            val stored = zip.getEntry("database/stored.bin")
            assertEquals(ZipEntry.STORED, stored.method)
            assertArrayEquals(storedBytes, zip.read("database/stored.bin"))
            assertTrue(zip.read("content.xml").decodeToString().contains("db:name=\"Q\""))
        }
    }

    @Test
    fun saveWithUnchangedQueries_leavesContentXmlByteIdentical() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = writeDesktopOdb(tempFolder.newFile("Same.odb"))
        val repo = OdbDatabaseRepository(FileOriginConnector(tempFolder.newFolder("work_same")), dispatcher)
        val opened = repo.openDatabase(DocumentUri(origin.toURI().toString())).getOrThrow()

        repo.saveDatabase(opened).getOrThrow()

        ZipFile(origin).use { zip ->
            assertEquals(desktopContentXml, zip.read("content.xml").decodeToString())
        }
    }

    @Test
    fun nonZipOrigin_failsBeforeWritingAnything() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("NotAZip.odb").apply { writeText("this is not a zip archive") }
        val repo = OdbDatabaseRepository(FileOriginConnector(tempFolder.newFolder("work_bad")), dispatcher)
        val doc = repo.openDatabase(DocumentUri(origin.toURI().toString()))
        assertTrue(doc.isFailure)

        // Even with a document from elsewhere, saving onto a non-ODF file must not clobber it.
        val good = writeDesktopOdb(tempFolder.newFile("Good.odb"))
        val loaded = repo.openDatabase(DocumentUri(good.toURI().toString())).getOrThrow()
        val result = repo.saveDatabase(loaded.copy(uri = DocumentUri(origin.toURI().toString())))

        assertTrue(result.isFailure)
        assertEquals("this is not a zip archive", origin.readText())
    }

    @Test
    fun legacyAppArchive_dropsPlaceholderDatabaseAndGainsManifest() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val origin = tempFolder.newFile("Legacy.odb")
        ZipOutputStream(origin.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype")); zip.write("application/vnd.oasis.opendocument.database".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml")); zip.write(desktopContentXml.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("database/firebird.fdb")); zip.write("FIREBIRD_EMBEDDED_STORE".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry(OdbDatabaseRepository.TABLES_JSON_ENTRY))
            zip.write("""{"tables":[{"name":"ITEMS","columns":[{"name":"ID","type":"INTEGER","isPrimaryKey":true}],"rows":[["1"]]}]}""".toByteArray())
            zip.closeEntry()
        }
        val repo = OdbDatabaseRepository(FileOriginConnector(tempFolder.newFolder("work_legacy")), dispatcher)
        val opened = repo.openDatabase(DocumentUri(origin.toURI().toString())).getOrThrow()
        assertEquals(listOf("ITEMS"), opened.tables.map { it.name })

        repo.saveDatabase(opened).getOrThrow()

        ZipFile(origin).use { zip ->
            assertNull(zip.getEntry("database/firebird.fdb"))
            assertEquals(ZipEntry.STORED, zip.getEntry("mimetype").method)
            val manifest = zip.read(OdfPackage.MANIFEST_ENTRY).decodeToString()
            assertTrue(manifest.contains("""manifest:full-path="content.xml""""))
            assertTrue(manifest.contains("""manifest:full-path="${OdbDatabaseRepository.TABLES_JSON_ENTRY}""""))
            assertFalse(manifest.contains("firebird.fdb"))
        }
    }

    @Test
    fun sampleDocuments_followOdfAndOoxmlPackagingRules() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val creator = SampleDocumentCreator(FileOriginConnector(tempFolder.newFolder("samples", "working_sessions")), dispatcher)

        // OpenDocument preference generates valid STORED-mimetype ODF archives for every family.
        for (family in DocumentFamily.entries) {
            val file = File(
                URI(
                    creator.createNewDocument(
                        family = family,
                        preference = DocumentFormatPreference.OPEN_DOCUMENT,
                    ).getOrThrow().raw,
                ),
            )
            ZipFile(file).use { zip ->
                val first = zip.entries().nextElement()
                assertEquals("mimetype", first.name)
                assertEquals("$family mimetype must be STORED", ZipEntry.STORED, first.method)
                assertTrue(zip.getEntry(OdfPackage.MANIFEST_ENTRY) != null)
                if (family == DocumentFamily.BASE) assertNull(zip.getEntry("database/firebird.fdb"))
            }
        }

        // Default MS Office preference generates standards-compliant OOXML archives for Writer/Calc/Impress.
        val docx = File(URI(creator.createNewDocument(DocumentFamily.WRITER).getOrThrow().raw))
        assertEquals("docx", docx.extension)
        ZipFile(docx).use { zip ->
            assertTrue(zip.getEntry("[Content_Types].xml") != null)
            assertTrue(zip.getEntry("_rels/.rels") != null)
            assertTrue(zip.getEntry("word/document.xml") != null)
            assertTrue(zip.getEntry("word/styles.xml") != null)
        }

        val xlsx = File(URI(creator.createNewDocument(DocumentFamily.CALC).getOrThrow().raw))
        assertEquals("xlsx", xlsx.extension)
        ZipFile(xlsx).use { zip ->
            assertTrue(zip.getEntry("[Content_Types].xml") != null)
            assertTrue(zip.getEntry("xl/workbook.xml") != null)
            assertTrue(zip.getEntry("xl/worksheets/sheet1.xml") != null)
            assertTrue(zip.getEntry("xl/styles.xml") != null)
        }

        val pptx = File(URI(creator.createNewDocument(DocumentFamily.IMPRESS).getOrThrow().raw))
        assertEquals("pptx", pptx.extension)
        ZipFile(pptx).use { zip ->
            assertTrue(zip.getEntry("[Content_Types].xml") != null)
            assertTrue(zip.getEntry("ppt/presentation.xml") != null)
            assertTrue(zip.getEntry("ppt/slides/slide1.xml") != null)
            assertTrue(zip.getEntry("ppt/slideMasters/slideMaster1.xml") != null)
            assertTrue(zip.getEntry("ppt/theme/theme1.xml") != null)
        }
    }

    @Test
    fun multilineQuery_desktopBannerFlag_readOnly_saveAs_andCloudRestampHash_workCorrectly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sessionsDir = tempFolder.newFolder("odb_bundle5")
        val desktopFile = writeDesktopOdb(File(tempFolder.root, "desktop_b5.odb"))
        var currentModified = 10_000L
        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
                val f = File(URI(uri.raw))
                OriginFileMetadata(f.name, OdbDatabaseRepository.ODB_MIME_TYPE, f.length(), currentModified, isWritable = true)
            }
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
                val f = File(URI(uri.raw))
                f.copyTo(destinationFile, overwrite = true)
                f.length()
            }
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
            }
        }
        val repo = OdbDatabaseRepository(connector, dispatcher)
        val uri = DocumentUri(desktopFile.toURI().toString())
        val opened = repo.openDatabase(uri).getOrThrow()
        assertTrue("Desktop Firebird archive must set hasDesktopEmbeddedDatabase (#41)", opened.hasDesktopEmbeddedDatabase)
        assertFalse(opened.isReadOnly)

        // Multiline SQL survives content.xml attribute round-trip (#57).
        val multilineSql = "SELECT *\nFROM ITEMS\nWHERE QTY > 5"
        val updated = opened.copy(savedQueries = opened.savedQueries + OdbSavedQuery("Multiline", multilineSql))
        repo.saveDatabase(updated, baselineOriginModifiedMillis = 10_000L, sessionKey = "sess-1").getOrThrow()

        // Cloud provider re-stamps our exact written bytes: second save in same session must NOT falsely conflict (#40).
        currentModified = 20_000L
        repo.saveDatabase(updated, baselineOriginModifiedMillis = 10_000L, sessionKey = "sess-1").getOrThrow()

        val reopened = repo.openDatabase(uri).getOrThrow()
        assertEquals(multilineSql, reopened.savedQueries.first { it.name == "Multiline" }.sql)

        // Save As writes a standalone copy to another target URI (#40).
        val copyFile = File(tempFolder.root, "desktop_copy.odb")
        repo.saveDatabaseAs(reopened, DocumentUri(copyFile.toURI().toString())).getOrThrow()
        assertTrue(copyFile.isFile && copyFile.length() > 0L)
        val reopenedCopy = repo.openDatabase(DocumentUri(copyFile.toURI().toString())).getOrThrow()
        assertEquals(multilineSql, reopenedCopy.savedQueries.first { it.name == "Multiline" }.sql)
    }

    private fun writeDesktopOdb(target: File): File {
        ZipOutputStream(target.outputStream()).use { zip ->
            val mime = "application/vnd.oasis.opendocument.database".toByteArray()
            zip.putNextEntry(
                ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mime.size.toLong()
                    compressedSize = mime.size.toLong()
                    crc = CRC32().apply { update(mime) }.value
                },
            )
            zip.write(mime); zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml")); zip.write(desktopContentXml.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("settings.xml")); zip.write("<settings/>".toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry("database/firebird.fdb")); zip.write(firebirdBytes); zip.closeEntry()
            zip.putNextEntry(ZipEntry("forms/Obj11/content.xml")); zip.write(desktopFormXml.toByteArray()); zip.closeEntry()
            zip.putNextEntry(ZipEntry(OdfPackage.MANIFEST_ENTRY)); zip.write(desktopManifest.toByteArray()); zip.closeEntry()
        }
        return target
    }

    private fun ZipFile.read(name: String): ByteArray = getInputStream(getEntry(name)!!).use { it.readBytes() }
}
