package com.libreproject.core.data

import androidx.datastore.core.DataStore
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.WebDavAccount
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class Milestone6DataServicesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun odbSqlEngine_executesSelectWhereOrderLimitInsertUpdateDeleteAndCreateTable() {
        val initial = OdbDatabaseRepository.defaultStarterTables()

        val (_, sel) = OdbSqlEngine.execute(initial, "SELECT NAME, QTY FROM ITEMS WHERE QTY >= 14 ORDER BY QTY DESC LIMIT 1")
        assertFalse(sel.isError)
        assertEquals(listOf("NAME", "QTY"), sel.columns)
        assertEquals(1, sel.rows.size)
        assertEquals("Stylus Pen Gen2", sel.rows[0][0])

        val (afterInsert, insRes) = OdbSqlEngine.execute(
            initial,
            "INSERT INTO ITEMS (ID, NAME, CATEGORY, QTY, PRICE) VALUES ('4', 'Monitor', 'Hardware', '5', '450000')",
        )
        assertFalse(insRes.isError)
        assertEquals(4, afterInsert.first { it.name == "ITEMS" }.rows.size)

        val (afterUpdate, updRes) = OdbSqlEngine.execute(afterInsert, "UPDATE ITEMS SET QTY = '20' WHERE NAME LIKE '%Monitor%'")
        assertFalse(updRes.isError)
        assertEquals(1, updRes.affectedRows)
        assertEquals("20", afterUpdate.first { it.name == "ITEMS" }.rows.last()[3])

        val (afterDelete, delRes) = OdbSqlEngine.execute(afterUpdate, "DELETE FROM ITEMS WHERE ID = '4'")
        assertFalse(delRes.isError)
        assertEquals(1, delRes.affectedRows)
        assertEquals(3, afterDelete.first { it.name == "ITEMS" }.rows.size)

        val (afterCreate, createRes) = OdbSqlEngine.execute(afterDelete, "CREATE TABLE LOGS (ID INTEGER PRIMARY KEY, MSG TEXT)")
        assertFalse(createRes.isError)
        assertTrue(afterCreate.any { it.name == "LOGS" })

        val (_, badRes) = OdbSqlEngine.execute(afterCreate, "DROP TABLE ITEMS")
        assertTrue(badRes.isError)
    }

    @Test
    fun documentSecurityInspector_encryptDecryptSignVerifyAndMacroScan() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)
        val odtFile = tempFolder.newFile("secure_macro.odt")
        ZipOutputStream(odtFile.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("content.xml"))
            zip.write("<office:document-content><text:p>Confidential Contract</text:p></office:document-content>".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("Basic/Standard/Module1.xml"))
            zip.write(
                """<script:module>Sub AutoFormatReport()
MsgBox "Formatted"
End Sub</script:module>""".toByteArray(),
            )
            zip.closeEntry()
        }

        // 1. StarBasic macro scan
        val macros = inspector.scanStarBasicMacros(odtFile.absolutePath)
        assertEquals(1, macros.size)
        assertEquals("AutoFormatReport", macros[0].macroName)
        assertTrue(macros[0].scriptUri.contains("Standard.Module1.AutoFormatReport"))

        // 2. X.509 digital signature embed + verify
        val signedState = inspector.signDocumentArchive(odtFile.absolutePath, "Alice Kim").getOrThrow()
        assertEquals(SignatureState.VALID, signedState.signatureState)
        assertEquals(1, signedState.signatures.size)
        assertTrue(signedState.signatures[0].subjectDn.contains("Alice Kim"))

        // 3. AES-256-GCM password encryption round-trip (valid password vs wrong password)
        val encryptedFile = tempFolder.newFile("encrypted.odt")
        inspector.savePasswordProtectedArchive(odtFile, encryptedFile, "S3curePass!").getOrThrow()
        val encState = inspector.inspectSecurity(encryptedFile.absolutePath)
        assertTrue(encState.isPasswordEncrypted)

        val decrypted = inspector.decryptPasswordProtectedArchive(encryptedFile, "S3curePass!").getOrThrow()
        assertTrue(decrypted.toString(Charsets.UTF_8).contains("Confidential Contract"))
        assertTrue(inspector.decryptPasswordProtectedArchive(encryptedFile, "WrongPass").isFailure)
    }

    @Test
    fun templateAndFontVault_seedsBuiltInsCreatesDocumentAndValidatesFontHeader() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("vault_root", "working_sessions")
        val connector = createFileConnector(workDir)
        val prefsStore = UserPreferencesStore(InMemoryDataStore(UserPreferences()))
        val vault = TemplateAndFontVault(connector, prefsStore, testDispatcher)

        val templates = vault.listTemplates()
        assertEquals(3, templates.size)
        assertTrue(templates.all { it.isBuiltIn })

        val writerTpl = templates.first { it.family == DocumentFamily.WRITER }
        val newDocUri = vault.createDocumentFromTemplate(writerTpl).getOrThrow()
        assertTrue(newDocUri.raw.endsWith(".odt"))
        assertTrue(File(URI(newDocUri.raw)).exists())

        // Valid OpenType font header ("OTTO") imports cleanly
        val validFont = tempFolder.newFile("Pretendard.otf").apply {
            writeBytes(byteArrayOf('O'.code.toByte(), 'T'.code.toByte(), 'T'.code.toByte(), 'O'.code.toByte(), 0, 1, 2, 3))
        }
        val importedFont = vault.importFont(DocumentUri(validFont.toURI().toString())).getOrThrow()
        assertEquals("Pretendard.otf", importedFont.fileName)
        assertEquals(1, prefsStore.preferences.first().customFontPaths.size)

        // Spoofed/corrupt font file is rejected
        val invalidFont = tempFolder.newFile("fake.ttf").apply { writeText("NOT_A_FONT") }
        assertTrue(vault.importFont(DocumentUri(invalidFont.toURI().toString())).isFailure)
    }

    @Test
    fun webDavSyncEngine_uploadsWhenUnchangedAndPreservesConflictCopyWhenRemoteEtagDiverges() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("webdav_root", "working_sessions")
        val connector = createFileConnector(workDir)
        val localFile = tempFolder.newFile("Proposal.odt").apply { writeText("local-v2") }
        val account = WebDavAccount(
            id = "acc-1",
            displayName = "Nextcloud",
            serverBaseUrl = "https://cloud.example.com/dav",
            username = "alice",
            remoteRootPath = "/Documents",
        )

        // 1. Clean upload when ETag matches
        val cleanHttp = FakeWebDavClient(remoteEtag = "\"etag-v1\"")
        val cleanEngine = WebDavSyncEngine(cleanHttp, connector, testDispatcher)
        val cleanRes = cleanEngine.syncWorkingCopy(
            account = account,
            remoteRelativePath = "Proposal.odt",
            localWorkingFile = localFile,
            expectedEtag = "\"etag-v1\"",
            baselineOriginModifiedMillis = 1_000L,
        )
        assertTrue(cleanRes is WebDavSyncResult.Uploaded)
        assertEquals(listOf("https://cloud.example.com/dav/Documents/Proposal.odt"), cleanHttp.uploadedUrls)

        // 2. Conflict detected when remote ETag changed while offline -> conflict copy preserved, original NOT overwritten!
        val conflictHttp = FakeWebDavClient(remoteEtag = "\"etag-remote-v2\"")
        val conflictEngine = WebDavSyncEngine(conflictHttp, connector, testDispatcher)
        val conflictRes = conflictEngine.syncWorkingCopy(
            account = account,
            remoteRelativePath = "Proposal.odt",
            localWorkingFile = localFile,
            expectedEtag = "\"etag-v1\"",
            baselineOriginModifiedMillis = 1_000L,
        )
        assertTrue(conflictRes is WebDavSyncResult.ConflictDetected)
        val conflict = (conflictRes as WebDavSyncResult.ConflictDetected).conflict
        assertTrue(conflict.conflictCopyUri.raw.contains("Proposal_conflict_"))
        assertTrue(File(URI(conflict.conflictCopyUri.raw)).exists())
        // Remote upload went ONLY to the conflict copy URL, never clobbering Proposal.odt
        assertEquals(1, conflictHttp.uploadedUrls.size)
        assertTrue(conflictHttp.uploadedUrls[0].contains("Proposal_conflict_"))
    }

    private fun createFileConnector(workDir: File): DocumentOriginConnector = object : DocumentOriginConnector {
        override fun workingSessionsRootDir(): File = workDir
        override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
            val f = File(URI(uri.raw))
            OriginFileMetadata(f.name, "application/octet-stream", f.length(), f.lastModified())
        }
        override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
            val f = File(URI(uri.raw))
            destinationFile.parentFile?.mkdirs()
            f.copyTo(destinationFile, overwrite = true)
            destinationFile.length()
        }
        override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
            sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
        }
    }

    private class InMemoryDataStore<T>(initial: T) : DataStore<T> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<T> = state
        override suspend fun updateData(transform: suspend (t: T) -> T): T {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }

    private class FakeWebDavClient(private val remoteEtag: String) : WebDavHttpClient {
        val uploadedUrls = mutableListOf<String>()
        override suspend fun headMetadata(url: String, username: String, password: String): Result<RemoteWebDavMetadata> =
            Result.success(RemoteWebDavMetadata(exists = true, etag = remoteEtag, lastModifiedMillis = 1_000L, contentLength = 10L))

        override suspend fun uploadFile(
            url: String,
            username: String,
            password: String,
            sourceFile: File,
            ifMatchEtag: String?,
        ): Result<String?> {
            uploadedUrls += url
            return Result.success("\"etag-uploaded\"")
        }

        override suspend fun downloadFile(url: String, username: String, password: String, destinationFile: File): Result<Unit> {
            destinationFile.writeText("remote-v2-bytes")
            return Result.success(Unit)
        }
    }
}
