package com.libreproject.core.data

import androidx.datastore.core.DataStore
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryDataStore
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.SignatureState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
    fun documentSecurityInspector_encryptDecryptSignVerify() = runTest(testDispatcher) {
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

        // 1. Local self-issued X.509 summary embed + verify (tamper-evident digest, not CA-trusted)
        val signedState = inspector.signDocumentArchive(odtFile.absolutePath, "Alice Kim").getOrThrow()
        assertEquals(SignatureState.UNTRUSTED_CERT, signedState.signatureState)
        assertEquals(1, signedState.signatures.size)
        assertFalse(signedState.signatures[0].isTrusted)
        assertTrue(signedState.signatures[0].subjectDn.contains("Alice Kim"))

        // 2. AES-256-GCM password encryption round-trip (valid password vs wrong password)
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
        val connector = FileOriginConnector(workDir)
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
    fun vaultImport_rejectedFileKeepsTheExistingOneAndBuiltInPrefixStaysReserved() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("vault_atomic_ws")
        val vault = TemplateAndFontVault(FileOriginConnector(workDir), UserPreferencesStore(InMemoryDataStore(UserPreferences())), testDispatcher)
        val sourceDir = tempFolder.newFolder("vault_atomic_src")

        val goodFont = File(sourceDir, "Same.ttf").apply { writeBytes(byteArrayOf(0, 1, 0, 0, 9, 9)) }
        val kept = vault.importFont(DocumentUri(goodFont.toURI().toString())).getOrThrow()
        // A corrupt file with the same name must not replace (or delete) the font already in the vault.
        val badDir = File(sourceDir, "bad").apply { mkdirs() }
        val badFont = File(badDir, "Same.ttf").apply { writeText("NOT_A_FONT") }
        assertTrue(vault.importFont(DocumentUri(badFont.toURI().toString())).isFailure)
        assertTrue(File(kept.localFilePath).readBytes().contentEquals(byteArrayOf(0, 1, 0, 0, 9, 9)))
        assertTrue(vault.customFontsDirectory().listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // A user file named like a built-in becomes an ordinary, deletable template.
        val spoof = File(sourceDir, "builtin_Business_Report.ott")
        java.util.zip.ZipOutputStream(spoof.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("mimetype"))
            zip.write("application/vnd.oasis.opendocument.text-template".toByteArray())
            zip.closeEntry()
        }
        val imported = vault.importTemplate(DocumentUri(spoof.toURI().toString())).getOrThrow()
        assertFalse(imported.isBuiltIn)
        assertEquals("imported_Business_Report.ott", imported.id)
        assertTrue(vault.listTemplates().single { it.id == "builtin_Business_Report.ott" }.isBuiltIn)
    }

    @Test
    fun addTemplate_keepsExistingOnesAndRejectsWhatIsNoArchive() = runTest(testDispatcher) {
        val vault = TemplateAndFontVault(
            FileOriginConnector(tempFolder.newFolder("vault_add_ws")),
            UserPreferencesStore(InMemoryDataStore(UserPreferences())),
            testDispatcher,
        )
        fun archive(text: String): suspend (File) -> Unit = { target ->
            java.util.zip.ZipOutputStream(target.outputStream()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("content.xml"))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
        val first = vault.addTemplate("주간 보고", DocumentFamily.WRITER, archive("<first/>")).getOrThrow()
        assertEquals("주간 보고.ott", first.id)
        val firstBytes = File(first.localFilePath).readBytes()
        val second = vault.addTemplate("주간 보고", DocumentFamily.WRITER, archive("<second/>")).getOrThrow()
        assertEquals("주간 보고_2.ott", second.id)
        assertEquals("주간 보고 2", second.displayName)
        assertTrue(File(first.localFilePath).readBytes().contentEquals(firstBytes))
        // Another application's template may have the same name.
        assertEquals("주간 보고.ots", vault.addTemplate("주간 보고", DocumentFamily.CALC, archive("<c/>")).getOrThrow().id)

        assertTrue(vault.addTemplate("broken", DocumentFamily.WRITER) { it.writeText("NOT_AN_ARCHIVE") }.isFailure)
        assertTrue(vault.addTemplate("failed", DocumentFamily.WRITER) { error("engine") }.isFailure)
        assertTrue(vault.addTemplate("drawing", DocumentFamily.DRAW, archive("<d/>")).isFailure)
        assertFalse(vault.addTemplate("builtin_x", DocumentFamily.WRITER, archive("<x/>")).getOrThrow().isBuiltIn)
        assertEquals(3 + 4, vault.listTemplates().size)
        assertTrue(vault.templatesDirectory().listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // The longest name still leaves room for the name of the document made from it.
        val long = vault.addTemplate("가".repeat(200), DocumentFamily.WRITER, archive("<long/>")).getOrThrow()
        val created = File(URI(vault.createDocumentFromTemplate(long).getOrThrow().raw))
        assertTrue(created.name.toByteArray().size <= 255)
        assertTrue(created.isFile)
    }

    /** A minimal sfnt with only a `name` table holding the given (nameId, platform, language, text) records. */
    private fun syntheticFont(vararg names: List<Any>): ByteArray {
        val strings = names.map { (it[3] as String).toByteArray(if (it[1] == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE) }
        val nameTableHeader = 6 + 12 * names.size
        val nameTable = java.io.ByteArrayOutputStream()
        val nt = java.io.DataOutputStream(nameTable)
        nt.writeShort(0)
        nt.writeShort(names.size)
        nt.writeShort(nameTableHeader)
        var offset = 0
        names.forEachIndexed { i, rec ->
            nt.writeShort(rec[1] as Int) // platform
            nt.writeShort(if (rec[1] == 3) 1 else 0) // encoding
            nt.writeShort(rec[2] as Int) // language
            nt.writeShort(rec[0] as Int) // nameId
            nt.writeShort(strings[i].size)
            nt.writeShort(offset)
            offset += strings[i].size
        }
        strings.forEach { nt.write(it) }
        val out = java.io.ByteArrayOutputStream()
        val o = java.io.DataOutputStream(out)
        o.writeInt(0x00010000)
        o.writeShort(1)
        o.writeShort(16)
        o.writeShort(0)
        o.writeShort(0)
        o.writeBytes("name")
        o.writeInt(0)
        o.writeInt(12 + 16)
        o.writeInt(nameTable.size())
        o.write(nameTable.toByteArray())
        return out.toByteArray()
    }

    @Test
    fun fontFamilyNameReader_prefersTypographicEnglishFamilyAndHandlesCollections() {
        val font = syntheticFont(
            listOf(1, 3, 0x0412, "나눔고딕 Bold"),
            listOf(1, 3, 0x0409, "NanumGothic Bold"),
            listOf(16, 3, 0x0412, "나눔고딕"),
            listOf(16, 3, 0x0409, "NanumGothic"),
        )
        fun families(bytes: ByteArray) = FontFamilyNameReader.readFamilyNames(tempFolder.newFile().apply { writeBytes(bytes) })
        assertEquals(listOf("NanumGothic"), families(font))
        assertEquals(listOf("Pretendard"), families(syntheticFont(listOf(1, 1, 0, "Pretendard"))))

        // A collection: header with the offsets of the fonts placed right after it.
        val inner = listOf("Collected Sans", "Collected Serif", "Collected Sans").map { syntheticFont(listOf(1, 3, 0x0409, it)) }
        val headerSize = 12 + 4 * inner.size
        val collection = java.io.ByteArrayOutputStream().apply {
            val d = java.io.DataOutputStream(this)
            d.writeBytes("ttcf")
            d.writeInt(0x00010000)
            d.writeInt(inner.size)
            inner.runningFold(headerSize) { at, bytes -> at + bytes.size }.dropLast(1).forEach(d::writeInt)
        }.toByteArray()
        // Table offsets inside a font of a collection count from the start of the file.
        var at = headerSize
        val placed = inner.map { bytes ->
            bytes.copyOf().also { java.nio.ByteBuffer.wrap(it).putInt(12 + 8, at + 12 + 16) }.also { at += bytes.size }
        }
        assertEquals(listOf("Collected Sans", "Collected Serif"), families(placed.fold(collection, ByteArray::plus)))
        assertEquals(emptyList<String>(), families("NOT_A_FONT".toByteArray()))
        assertEquals(emptyList<String>(), families(font.copyOf(20)))
    }

    @Test
    fun templateAndFontVault_mirrorsFontsIntoTheEngineProfileUnderTheirRealFamilyName() = runTest(testDispatcher) {
        val workDir = tempFolder.newFolder("font_root", "working_sessions")
        val vault = TemplateAndFontVault(FileOriginConnector(workDir), UserPreferencesStore(InMemoryDataStore(UserPreferences())), testDispatcher)
        val fontFile = tempFolder.newFile("NanumGothicBold.ttf").apply {
            writeBytes(syntheticFont(listOf(1, 3, 0x0409, "NanumGothic")))
        }

        val imported = vault.importFont(DocumentUri(fontFile.toURI().toString())).getOrThrow()
        assertEquals("NanumGothic", imported.familyName)
        val mirrored = File(vault.engineFontsDirectory(), "NanumGothicBold.ttf")
        assertTrue(mirrored.exists())
        assertEquals(File(workDir.parentFile, "lo_user_profile/user/fonts").canonicalPath, mirrored.parentFile.canonicalPath)
        assertEquals(listOf("NanumGothic"), vault.familyNames())

        vault.removeFont(imported.id)
        assertFalse(mirrored.exists())
        assertTrue(vault.familyNames().isEmpty())
    }

    @Test
    fun webDavUploadWithConflictCheck_uploadsDirectlyWhenMatchingAndPreservesConflictCopyWhenEtagDiverges() = runTest(testDispatcher) {
        val localFile = tempFolder.newFile("Proposal.odt").apply { writeText("local-v2") }
        val remoteUrl = WebDavSyncEngine.buildRemoteUrl(
            baseUrl = "https://cloud.example.com/dav",
            rootPath = "/Documents",
            relativePath = "Proposal.odt",
        )

        // 1. Clean upload when ETag matches
        val cleanHttp = FakeWebDavClient(remoteEtag = "\"etag-v1\"")
        val cleanOutcome = WebDavSyncEngine.uploadWithConflictCheck(
            httpClient = cleanHttp,
            remoteUrl = remoteUrl,
            username = "alice",
            password = "pw",
            localFile = localFile,
            expectedEtag = "\"etag-v1\"",
            nowEpochMillis = 1_700_000_000L,
        ).getOrThrow()
        assertFalse(cleanOutcome.uploadedAsConflictCopy)
        assertEquals("https://cloud.example.com/dav/Documents/Proposal.odt", cleanOutcome.targetUrl)
        assertEquals(listOf("https://cloud.example.com/dav/Documents/Proposal.odt"), cleanHttp.uploadedUrls)

        // 2. Conflict detected when remote ETag changed while offline -> uploads conflict copy without clobbering original
        val conflictHttp = FakeWebDavClient(remoteEtag = "\"etag-remote-v2\"")
        val conflictOutcome = WebDavSyncEngine.uploadWithConflictCheck(
            httpClient = conflictHttp,
            remoteUrl = remoteUrl,
            username = "alice",
            password = "pw",
            localFile = localFile,
            expectedEtag = "\"etag-v1\"",
            nowEpochMillis = 1_700_000_000L,
        ).getOrThrow()
        assertTrue(conflictOutcome.uploadedAsConflictCopy)
        assertEquals(
            "https://cloud.example.com/dav/Documents/Proposal_conflict_1700000000.odt",
            conflictOutcome.targetUrl,
        )
        assertEquals(listOf(conflictOutcome.targetUrl), conflictHttp.uploadedUrls)
    }

    @Test
    fun webDavSyncWithStoredBaseline_neverOverwritesARemoteVersionThisDeviceDoesNotKnow() = runTest(testDispatcher) {
        val localFile = tempFolder.newFile("Plan.odt").apply { writeText("local") }
        val remoteUrl = "https://cloud.example.com/dav/Plan.odt"
        val store = object : WebDavEtagStore {
            val etags = mutableMapOf<String, String>()
            override fun etag(accountId: String, remoteUrl: String) = etags["$accountId|$remoteUrl"]
            override fun remember(accountId: String, remoteUrl: String, etag: String) {
                etags["$accountId|$remoteUrl"] = etag
            }
        }
        suspend fun sync(http: FakeWebDavClient, now: Long) = WebDavSyncEngine.syncWithStoredBaseline(
            httpClient = http,
            etagStore = store,
            accountId = "acc",
            remoteUrl = remoteUrl,
            username = "alice",
            password = "pw",
            localFile = localFile,
            nowEpochMillis = now,
        ).getOrThrow()

        // A file already on the server that this device never synced: kept, ours goes beside it.
        val unknown = sync(FakeWebDavClient(remoteEtag = "\"theirs\"", putEtag = "\"copy\""), now = 1L)
        assertTrue(unknown.uploadedAsConflictCopy)
        assertTrue(store.etags.isEmpty())

        // New remote file: uploaded in place, and the server's ETag becomes the baseline.
        val server = FakeWebDavClient(remoteEtag = "", exists = false, putEtag = "\"v1\"")
        assertFalse(sync(server, now = 2L).uploadedAsConflictCopy)
        assertEquals("\"v1\"", store.etags["acc|$remoteUrl"])

        // Next sync replaces only that version (sent as If-Match) and moves the baseline on.
        assertFalse(sync(server, now = 3L).uploadedAsConflictCopy)
        assertEquals("\"v1\"", server.ifMatchSent.last())

        // Someone else saved on the server meanwhile: conflict copy, baseline unchanged.
        server.remoteEtag = "\"colleague\""
        val conflict = sync(server, now = 4L)
        assertTrue(conflict.uploadedAsConflictCopy)
        assertEquals("https://cloud.example.com/dav/Plan_conflict_4.odt", conflict.targetUrl)
        assertEquals("\"v1\"", store.etags["acc|$remoteUrl"])

        // The file was deleted on the server: no version to match, so nothing may demand one.
        server.exists = false
        assertFalse(sync(server, now = 5L).uploadedAsConflictCopy)
        assertEquals(null, server.ifMatchSent.last())

        // Changed between the check and the upload: the server refuses, ours goes beside it.
        server.refuseIfMatch = true
        val raced = sync(server, now = 6L)
        assertTrue(raced.uploadedAsConflictCopy)
        assertEquals(listOf(remoteUrl, "https://cloud.example.com/dav/Plan_conflict_6.odt"), server.uploadedUrls.takeLast(2))

        // A weak ETag can never satisfy If-Match.
        val weak = FakeWebDavClient(remoteEtag = "W/\"1\"").apply { refuseIfMatch = true }
        store.remember("acc", remoteUrl, "W/\"1\"")
        assertFalse(sync(weak, now = 7L).uploadedAsConflictCopy)
    }

    /** Answers one request with [response] and returns the request's head and body. */
    private fun serveOnce(response: String, request: suspend (url: String) -> Unit): Pair<String, ByteArray> {
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val received = java.util.concurrent.CompletableFuture<Pair<String, ByteArray>>()
            val thread = kotlin.concurrent.thread {
                runCatching {
                    server.accept().use { socket ->
                        val input = java.io.DataInputStream(socket.getInputStream())
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(input.readByte().toInt().toChar())
                        val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                        val body = ByteArray(length).also(input::readFully)
                        socket.getOutputStream().write("HTTP/1.1 $response\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        socket.getOutputStream().flush()
                        received.complete(head.toString() to body)
                    }
                }.onFailure(received::completeExceptionally)
            }
            kotlinx.coroutines.runBlocking { request("http://127.0.0.1:${server.localPort}/dav/a.odt") }
            thread.join(5_000)
            return received.get(5, java.util.concurrent.TimeUnit.SECONDS)
        }
    }

    @Test
    fun webDavClient_streamsTheFile_andFollowsNoRedirect() {
        val client = HttpUrlConnectionWebDavClient(kotlinx.coroutines.Dispatchers.IO)
        val file = tempFolder.newFile("big.odt").apply { writeBytes(ByteArray(300_000) { (it % 251).toByte() }) }
        fun put(response: String): Pair<Result<String?>, Pair<String, ByteArray>> {
            var result: Result<String?>? = null
            val received = serveOnce(response) { result = client.uploadFile(it, "kim", "pw", file, "\"v1\"") }
            return result!! to received
        }

        val (created, request) = put("201 Created\r\nETag: \"v2\"")
        assertEquals("\"v2\"", created.getOrThrow())
        assertTrue(request.first.startsWith("PUT /dav/a.odt"))
        assertTrue(request.first.contains("If-Match: \"v1\""))
        assertFalse(request.first.contains("chunked", ignoreCase = true))
        org.junit.Assert.assertArrayEquals(file.readBytes(), request.second)

        val denied = put("401 Unauthorized\r\nWWW-Authenticate: Basic realm=\"x\"").first.exceptionOrNull()
        assertEquals(WebDavUploadFailure.AUTHENTICATION, webDavUploadFailureOf(denied!!))
        val moved = put("301 Moved Permanently\r\nLocation: https://elsewhere.example.com/").first.exceptionOrNull()
        assertEquals(301, (moved as WebDavHttpException).statusCode)
    }

    @Test
    fun webDavUploadStatus_showsAPendingUploadFirst_thenTheOneThatEndedLast() {
        val done = WebDavUploadStatus.Done(finishedAtMillis = 10L, asConflictCopy = false)
        val failed = WebDavUploadStatus.Failed(finishedAtMillis = 20L, failure = WebDavUploadFailure.REJECTED, httpStatus = 409)
        assertEquals(failed, latestUploadStatus(listOf(done, failed)))
        assertEquals(WebDavUploadStatus.Pending, latestUploadStatus(listOf(done, WebDavUploadStatus.Pending, failed)))
        assertEquals(null, latestUploadStatus(emptyList()))

        // Uploading a second document must not cancel the first one's.
        val first = webDavWorkName("acc", "https://dav.example.com/a.odt")
        assertEquals(first, webDavWorkName("acc", "https://dav.example.com/a.odt"))
        org.junit.Assert.assertNotEquals(first, webDavWorkName("acc", "https://dav.example.com/b.odt"))
    }

    @Test
    fun userPreferences_unreadableFileFallsBackToDefaultsInsteadOfThrowingToCollectors() = runTest(testDispatcher) {
        val unreadable = object : DataStore<UserPreferences> {
            override val data: Flow<UserPreferences> = kotlinx.coroutines.flow.flow {
                throw java.io.IOException("disk read failed")
            }
            override suspend fun updateData(transform: suspend (t: UserPreferences) -> UserPreferences) =
                transform(UserPreferences())
        }
        assertEquals(UserPreferences(), UserPreferencesStore(unreadable).preferences.first())
    }

    @Test
    fun webDavUrlEncodingAndFailureClassification_handleUnicodePathsAndPermanentHttpErrors() {
        val url = WebDavSyncEngine.buildRemoteUrl(
            baseUrl = "https://cloud.example.com/dav/",
            rootPath = "/내 문서/2026 Q4/",
            relativePath = "보고서 #1 (100%)?.odt",
        )
        assertEquals(
            "https://cloud.example.com/dav/%EB%82%B4%20%EB%AC%B8%EC%84%9C/2026%20Q4/%EB%B3%B4%EA%B3%A0%EC%84%9C%20%231%20%28100%25%29%3F.odt",
            url,
        )

        // Conflict URL derived from an already-encoded remote URL must NOT double-encode '%20' -> '%2520'
        val conflictUrl = WebDavSyncEngine.buildConflictRemoteUrl(
            "https://cloud.example.com/dav/Docs/Q4%20Budget%20%231.ods",
            1700000000L,
        )
        assertEquals(
            "https://cloud.example.com/dav/Docs/Q4%20Budget%20%231_conflict_1700000000.ods",
            conflictUrl,
        )

        // Permanent 4xx HTTP errors and exhausted retries fail immediately instead of retrying forever
        assertTrue(isPermanentWebDavFailure(WebDavHttpException(401, "Unauthorized"), runAttemptCount = 0))
        assertTrue(isPermanentWebDavFailure(WebDavHttpException(403, "Forbidden"), runAttemptCount = 0))
        assertTrue(isPermanentWebDavFailure(WebDavHttpException(404, "Not Found"), runAttemptCount = 0))
        assertTrue(isPermanentWebDavFailure(WebDavHttpException(415, "Unsupported"), runAttemptCount = 0))
        assertTrue(isPermanentWebDavFailure(java.io.IOException("timeout"), runAttemptCount = WebDavSyncWorker.MAX_RETRY_ATTEMPTS))

        // Neither comes right by waiting: a redirect needs a new address, plain http is blocked by Android.
        assertTrue(isPermanentWebDavFailure(WebDavHttpException(301, "Moved"), runAttemptCount = 0))
        val cleartext = java.net.UnknownServiceException("CLEARTEXT communication not permitted")
        assertTrue(isPermanentWebDavFailure(cleartext, runAttemptCount = 0))
        assertEquals(WebDavUploadFailure.INSECURE_ADDRESS, webDavUploadFailureOf(cleartext))

        // Transient 408/429/5xx and network I/O errors below retry budget remain retryable
        assertFalse(isPermanentWebDavFailure(WebDavHttpException(408, "Timeout"), runAttemptCount = 1))
        assertFalse(isPermanentWebDavFailure(WebDavHttpException(429, "Rate limited"), runAttemptCount = 1))
        assertFalse(isPermanentWebDavFailure(WebDavHttpException(503, "Service Unavailable"), runAttemptCount = 1))
        assertFalse(isPermanentWebDavFailure(java.io.IOException("reset"), runAttemptCount = 2))
    }

    private class FakeWebDavClient(
        var remoteEtag: String,
        var exists: Boolean = true,
        private val putEtag: String? = "\"etag-uploaded\"",
    ) : WebDavHttpClient {
        /** The file changes on the server right after every check. */
        var refuseIfMatch = false
        val uploadedUrls = mutableListOf<String>()
        val ifMatchSent = mutableListOf<String?>()
        override suspend fun headMetadata(url: String, username: String, password: String): Result<RemoteWebDavMetadata> =
            Result.success(
                RemoteWebDavMetadata(
                    exists = exists,
                    etag = remoteEtag.takeIf { exists },
                    lastModifiedMillis = 1_000L,
                    contentLength = 10L,
                ),
            )

        override suspend fun uploadFile(
            url: String,
            username: String,
            password: String,
            sourceFile: File,
            ifMatchEtag: String?,
        ): Result<String?> {
            uploadedUrls += url
            ifMatchSent += ifMatchEtag
            if (refuseIfMatch && ifMatchEtag != null) return Result.failure(WebDavHttpException(412, "Precondition Failed"))
            if (putEtag != null) {
                exists = true
                remoteEtag = putEtag
            }
            return Result.success(putEtag)
        }
    }
}
