package com.libreproject.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DocumentIntentValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun contentSchemeIsAllowedWithoutInternalToken() {
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(tempFolder.root)
        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "content",
                rawPath = "/document/primary:docs/spec.odt",
                providedToken = null,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
    }

    @Test
    fun externalFileUrisAreBlockedIncludingPrivateFilesAndLocalDocuments() {
        val filesDir = tempFolder.newFolder("files")
        val localDoc = File(filesDir, "local_documents/Writer_1.odt").apply { parentFile!!.mkdirs(); writeText("doc") }
        val dbFile = File(tempFolder.root, "databases/libre_database").apply { parentFile!!.mkdirs(); writeText("db") }
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir)

        // External caller without internal launch token is blocked even for local_documents
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = null,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
        // Wrong/forged token is blocked
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = "forged-token",
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
        // Internal private database is blocked even with valid token or history flag
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = dbFile.absolutePath,
                providedToken = DocumentIntentValidator.internalLaunchToken,
                isLaunchedFromHistory = true,
                allowedLocalRoots = roots,
            ),
        )
    }

    @Test
    fun internalTokenAllowsOnlyCanonicalPathsInsideAllowedRootsAndRejectsTraversal() {
        val filesDir = tempFolder.newFolder("files_internal")
        val localDoc = File(filesDir, "local_documents/Report.odt").apply { parentFile!!.mkdirs(); writeText("doc") }
        val conflictDoc = File(filesDir, "working_sessions/conflicts/Report_conflict_1.odt").apply {
            parentFile!!.mkdirs()
            writeText("conflict")
        }
        val activeWorkingCopy = File(filesDir, "working_sessions/session-123/document.odt").apply {
            parentFile!!.mkdirs()
            writeText("private sandbox")
        }
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir)
        val token = DocumentIntentValidator.internalLaunchToken

        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = token,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = conflictDoc.absolutePath,
                providedToken = token,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
        // Recents history restore is allowed strictly for allowed roots
        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = null,
                isLaunchedFromHistory = true,
                allowedLocalRoots = roots,
            ),
        )
        // Path traversal escaping local_documents into active working_sessions sandbox is rejected
        val traversalPath = File(filesDir, "local_documents/../working_sessions/session-123/document.odt").path
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = traversalPath,
                providedToken = token,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = activeWorkingCopy.absolutePath,
                providedToken = token,
                isLaunchedFromHistory = false,
                allowedLocalRoots = roots,
            ),
        )
    }

    @Test
    fun nonDocumentSchemesAreRejected() {
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(tempFolder.root)
        for (scheme in listOf(null, "", "http", "https", "javascript", "android.resource")) {
            assertFalse(
                "Scheme '$scheme' must be rejected",
                DocumentIntentValidator.isAllowedDocumentUri(
                    scheme = scheme,
                    rawPath = "/anything",
                    providedToken = DocumentIntentValidator.internalLaunchToken,
                    isLaunchedFromHistory = false,
                    allowedLocalRoots = roots,
                ),
            )
        }
    }
}
