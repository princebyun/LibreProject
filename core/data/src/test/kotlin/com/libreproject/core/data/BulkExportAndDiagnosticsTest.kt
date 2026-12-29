package com.libreproject.core.data

import com.libreproject.core.data.testing.InMemoryRecentDocumentDao
import com.libreproject.core.data.testing.InMemorySessionJournalDao
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.URI

class BulkExportAndDiagnosticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun exportAllAppDocumentsToTree_copiesAllInternalDocs_andPreservesOriginals() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("app_root")
        val sessionsDir = File(root, "working_sessions").apply { mkdirs() }
        val localDocs = File(root, "local_documents").apply { mkdirs() }
        val targetTree = tempFolder.newFolder("export_tree")
        File(localDocs, "Note.odt").writeText("odt-content")
        File(localDocs, "Sheet.xlsx").writeText("xlsx-content")
        File(localDocs, ".tmp_hidden").writeText("ignore-me")

        val connector = object : DocumentOriginConnector {
            override fun workingSessionsRootDir(): File = sessionsDir
            override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = Result.failure(UnsupportedOperationException())
            override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = Result.failure(UnsupportedOperationException())
            override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
                sourceFile.copyTo(File(URI(targetUri.raw)), overwrite = true)
            }
            override fun exportFileToTree(
                treeUri: DocumentUri,
                displayName: String,
                mimeType: String,
                sourceFile: File,
            ): Result<DocumentUri> = runCatching {
                val out = File(File(URI(treeUri.raw)), displayName)
                sourceFile.copyTo(out, overwrite = true)
                DocumentUri(out.toURI().toString())
            }
        }
        val store = RecentDocumentsStore(InMemoryRecentDocumentDao(), InMemorySessionJournalDao(), connector, dispatcher)

        val result = store.exportAllAppDocumentsToTree(DocumentUri(targetTree.toURI().toString())).getOrThrow()
        assertEquals(2, result.exportedCount)
        assertEquals(0, result.failedCount)
        assertEquals("odt-content", File(targetTree, "Note.odt").readText())
        assertEquals("xlsx-content", File(targetTree, "Sheet.xlsx").readText())
        assertTrue("Originals stay intact", File(localDocs, "Note.odt").isFile)

        val diagTarget = File(tempFolder.root, "diag.txt")
        store.exportDiagnosticsText(DocumentUri(diagTarget.toURI().toString()), "diag-ok").getOrThrow()
        assertEquals("diag-ok", diagTarget.readText())
    }
}
