package com.libreproject.app

import com.libreproject.core.model.DocumentFamily
import org.junit.Assert.assertEquals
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
        val filesDir = tempFolder.newFolder("files_content")
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir)
        val expectedToken = DocumentIntentValidator.internalLaunchToken(filesDir)
        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "content",
                rawPath = "/document/primary:docs/spec.odt",
                providedToken = null,
                allowedLocalRoots = roots,
                expectedToken = expectedToken,
            ),
        )
    }

    @Test
    fun externalFileUrisAreBlockedEvenIfCallerForgesHistoryLaunch() {
        val filesDir = tempFolder.newFolder("files_ext")
        val localDoc = File(filesDir, "local_documents/Writer_1.odt").apply { parentFile!!.mkdirs(); writeText("doc") }
        val dbFile = File(tempFolder.root, "databases/libre_database").apply { parentFile!!.mkdirs(); writeText("db") }
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir)
        val expectedToken = DocumentIntentValidator.internalLaunchToken(filesDir)

        // External caller without internal launch token is blocked unconditionally (no history-flag bypass).
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = null,
                allowedLocalRoots = roots,
                expectedToken = expectedToken,
            ),
        )
        // Wrong/forged token is blocked.
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = "forged-token",
                allowedLocalRoots = roots,
                expectedToken = expectedToken,
            ),
        )
        // Private database and the persisted token file itself are blocked even with the valid token.
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = dbFile.absolutePath,
                providedToken = expectedToken,
                allowedLocalRoots = roots,
                expectedToken = expectedToken,
            ),
        )
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = File(filesDir, ".internal_launch_token").absolutePath,
                providedToken = expectedToken,
                allowedLocalRoots = roots,
                expectedToken = expectedToken,
            ),
        )
    }

    @Test
    fun persistedInternalTokenSurvivesAcrossLookupsAndRestrictsToAllowedRoots() {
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
        val tokenFirstRead = DocumentIntentValidator.internalLaunchToken(filesDir)
        val tokenSecondRead = DocumentIntentValidator.internalLaunchToken(filesDir)
        assertEquals(tokenFirstRead, tokenSecondRead)
        assertTrue(File(filesDir, ".internal_launch_token").isFile)

        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = localDoc.absolutePath,
                providedToken = tokenFirstRead,
                allowedLocalRoots = roots,
                expectedToken = tokenSecondRead,
            ),
        )
        assertTrue(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = conflictDoc.absolutePath,
                providedToken = tokenFirstRead,
                allowedLocalRoots = roots,
                expectedToken = tokenSecondRead,
            ),
        )
        // Path traversal escaping local_documents into active working_sessions sandbox is rejected.
        val traversalPath = File(filesDir, "local_documents/../working_sessions/session-123/document.odt").path
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = traversalPath,
                providedToken = tokenFirstRead,
                allowedLocalRoots = roots,
                expectedToken = tokenSecondRead,
            ),
        )
        assertFalse(
            DocumentIntentValidator.isAllowedDocumentUri(
                scheme = "file",
                rawPath = activeWorkingCopy.absolutePath,
                providedToken = tokenFirstRead,
                allowedLocalRoots = roots,
                expectedToken = tokenSecondRead,
            ),
        )
    }

    @Test
    fun resolveDocumentFamily_ignoresSpoofedExtraFromExternalCallersAndHonorsInternalExtra() {
        // External caller passes EXTRA_DOCUMENT_FAMILY="BASE" with a .odt file -> must be ignored!
        assertEquals(
            DocumentFamily.WRITER,
            DocumentIntentValidator.resolveDocumentFamily(
                explicitFamilyExtra = DocumentFamily.BASE.name,
                hasValidInternalToken = false,
                fileName = "contract.odt",
                mimeType = "application/vnd.oasis.opendocument.text",
            ),
        )
        // External caller with spreadsheet MIME and opaque content path -> infers CALC despite spoofed BASE extra.
        assertEquals(
            DocumentFamily.CALC,
            DocumentIntentValidator.resolveDocumentFamily(
                explicitFamilyExtra = DocumentFamily.BASE.name,
                hasValidInternalToken = false,
                fileName = "42",
                mimeType = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            ),
        )
        // Authenticated internal launch honors explicit EXTRA_DOCUMENT_FAMILY.
        assertEquals(
            DocumentFamily.BASE,
            DocumentIntentValidator.resolveDocumentFamily(
                explicitFamilyExtra = DocumentFamily.BASE.name,
                hasValidInternalToken = true,
                fileName = "42",
                mimeType = "application/octet-stream",
            ),
        )
    }

    @Test
    fun nonDocumentSchemesAreRejected() {
        val filesDir = tempFolder.newFolder("files_schemes")
        val roots = DocumentIntentValidator.allowedLocalDocumentRoots(filesDir)
        val token = DocumentIntentValidator.internalLaunchToken(filesDir)
        for (scheme in listOf(null, "", "http", "https", "javascript", "android.resource")) {
            assertFalse(
                "Scheme '$scheme' must be rejected",
                DocumentIntentValidator.isAllowedDocumentUri(
                    scheme = scheme,
                    rawPath = "/anything",
                    providedToken = token,
                    allowedLocalRoots = roots,
                    expectedToken = token,
                ),
            )
        }
    }
}
