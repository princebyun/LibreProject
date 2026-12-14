package com.libreproject.app

import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.DocumentFamily
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Validates incoming document URIs and extras for the exported [DocumentActivity].
 *
 * External callers are restricted to Android `content://` URIs (enforced by SAF/ContentProvider
 * grants) and cannot spoof [DocumentActivity.EXTRA_DOCUMENT_FAMILY]. Local `file://` URIs are
 * accepted ONLY when accompanied by the app-private capability token persisted under
 * `filesDir/.internal_launch_token` (unreadable by other apps, preserved across Android Recents
 * restoration after process death) and whose canonical target path stays strictly inside
 * `local_documents/` or `working_sessions/conflicts/`.
 *
 * Note: `Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` is caller-settable by external apps and is
 * never trusted as an authorization bypass.
 */
internal object DocumentIntentValidator {

    private const val TOKEN_FILE_NAME = ".internal_launch_token"
    private const val TOKEN_BYTE_LENGTH = 32

    private val tokenCache = ConcurrentHashMap<String, String>()

    /**
     * Returns the stable 256-bit capability token stored in app-private [filesDir].
     * Using an app-private persisted token lets genuine Recents restorations survive process death
     * without trusting the spoofable `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` flag.
     */
    fun internalLaunchToken(filesDir: File): String {
        val cacheKey = runCatching { filesDir.canonicalPath }.getOrDefault(filesDir.absolutePath)
        tokenCache[cacheKey]?.let { return it }
        return synchronized(this) {
            tokenCache[cacheKey]?.let { return@synchronized it }
            val tokenFile = File(filesDir, TOKEN_FILE_NAME)
            val existing = runCatching { tokenFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.trim() }
                .getOrNull()
                ?.takeIf { it.length >= 32 }
            val resolved = existing ?: generateAndPersistToken(filesDir, tokenFile)
            tokenCache[cacheKey] = resolved
            resolved
        }
    }

    private fun generateAndPersistToken(filesDir: File, tokenFile: File): String {
        val fresh = ByteArray(TOKEN_BYTE_LENGTH).also { SecureRandom().nextBytes(it) }
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        runCatching {
            filesDir.mkdirs()
            val tmp = File(filesDir, "$TOKEN_FILE_NAME.tmp")
            tmp.writeText(fresh, Charsets.UTF_8)
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(tokenFile)) {
                tokenFile.writeText(fresh, Charsets.UTF_8)
                tokenFile.setReadable(false, false)
                tokenFile.setReadable(true, true)
                tokenFile.setWritable(false, false)
                tokenFile.setWritable(true, true)
                tmp.delete()
            }
        }
        return fresh
    }

    fun allowedLocalDocumentRoots(filesDir: File): List<File> = listOf(
        File(filesDir, "local_documents"),
        File(File(filesDir, "working_sessions"), "conflicts"),
    )

    fun hasValidInternalToken(providedToken: String?, expectedToken: String): Boolean =
        !providedToken.isNullOrEmpty() &&
            expectedToken.isNotEmpty() &&
            constantTimeEquals(providedToken, expectedToken)

    fun isAllowedDocumentUri(
        scheme: String?,
        rawPath: String?,
        providedToken: String?,
        allowedLocalRoots: List<File>,
        expectedToken: String,
    ): Boolean {
        if (scheme.equals("content", ignoreCase = true)) {
            return true
        }
        if (!scheme.equals("file", ignoreCase = true)) {
            return false
        }
        if (!hasValidInternalToken(providedToken, expectedToken)) {
            return false
        }
        if (rawPath.isNullOrBlank()) return false
        return isWithinAllowedRoots(File(rawPath), allowedLocalRoots)
    }

    /**
     * Resolves the document suite family. Honors [explicitFamilyExtra] ONLY for authenticated
     * internal launches so external callers cannot force a non-database document into Base Studio
     * or bypass routing via a forged extra.
     */
    fun resolveDocumentFamily(
        explicitFamilyExtra: String?,
        hasValidInternalToken: Boolean,
        fileName: String,
        mimeType: String?,
    ): DocumentFamily {
        if (hasValidInternalToken) {
            val explicit = explicitFamilyExtra
                ?.let { name -> runCatching { DocumentFamily.valueOf(name) }.getOrNull() }
            if (explicit != null) return explicit
        }
        return TwipConverter.inferDocumentFamily(
            fileName = fileName,
            mimeType = mimeType,
        )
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
