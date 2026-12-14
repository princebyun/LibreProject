package com.libreproject.app

import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * Validates incoming document URIs for the exported [DocumentActivity].
 *
 * External callers are restricted to Android `content://` URIs (enforced by SAF/ContentProvider
 * grants). Local `file://` URIs are accepted ONLY for verified internal app launches (or Android
 * Recents history restoration) whose canonical target path stays strictly inside the app's
 * user-document directories (`local_documents/` or `working_sessions/conflicts/`), blocking
 * arbitrary read/overwrite access to private databases, preferences, or session sandboxes.
 */
internal object DocumentIntentValidator {

    /** Process-scoped random capability token attached exclusively by [DocumentActivity.createWindowIntent]. */
    val internalLaunchToken: String = ByteArray(32).also { SecureRandom().nextBytes(it) }
        .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    fun allowedLocalDocumentRoots(filesDir: File): List<File> = listOf(
        File(filesDir, "local_documents"),
        File(File(filesDir, "working_sessions"), "conflicts"),
    )

    fun isAllowedDocumentUri(
        scheme: String?,
        rawPath: String?,
        providedToken: String?,
        isLaunchedFromHistory: Boolean,
        allowedLocalRoots: List<File>,
        expectedToken: String = internalLaunchToken,
    ): Boolean {
        if (scheme.equals("content", ignoreCase = true)) {
            return true
        }
        if (!scheme.equals("file", ignoreCase = true)) {
            return false
        }
        val tokenValid = !providedToken.isNullOrEmpty() && constantTimeEquals(providedToken, expectedToken)
        if (!tokenValid && !isLaunchedFromHistory) {
            return false
        }
        if (rawPath.isNullOrBlank()) return false
        return isWithinAllowedRoots(File(rawPath), allowedLocalRoots)
    }

    private fun isWithinAllowedRoots(target: File, allowedRoots: List<File>): Boolean {
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return false
        val targetPath = canonicalTarget.path
        return allowedRoots.any { root ->
            val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return@any false
            val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separatorChar
            targetPath.startsWith(rootPrefix)
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].code xor b[i].code)
        }
        return diff == 0
    }
}
