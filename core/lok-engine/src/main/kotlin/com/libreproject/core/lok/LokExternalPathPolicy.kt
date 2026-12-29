package com.libreproject.core.lok

import java.io.File

/**
 * Builds the `LOK_ALLOWED_EXTREF_PATHS` allowlist passed to LibreOfficeKit on Android (#46).
 *
 * Restricts external document/image references to the specific working/runtime subdirectories the
 * engine needs (document working copies, comparison/image staging, engine temp files, fontconfig
 * cache, unpacked runtime assets, and user fonts) while strictly excluding the app data root,
 * Room databases, shared preferences (WebDAV credentials), DataStore preferences, and stored
 * in-app documents (`local_documents/`).
 */
internal object LokExternalPathPolicy {

    const val PATH_SEPARATOR = ":"

    fun buildAllowedExtRefPaths(
        dataDir: File,
        filesDir: File,
        cacheDir: File,
        tempDir: File,
        userProfileDir: File,
    ): String {
        val forbiddenRoots = listOf(dataDir, filesDir)
            .map(::normalizePath)
            .toSet()

        val candidates = listOf(
            File(filesDir, "working_sessions"),
            tempDir,
            File(cacheDir, "fontconfig"),
            File(dataDir, "program"),
            File(dataDir, "share"),
            File(dataDir, "etc"),
            File(dataDir, "user"),
            userProfileDir,
        )

        return candidates
            .map(::normalizePath)
            .filter { it.isNotEmpty() && it !in forbiddenRoots }
            .distinct()
            .joinToString(PATH_SEPARATOR)
    }

    /** Returns `true` iff [candidate] equals or lies strictly inside one of [allowedExtRefPaths]. */
    fun isPathAllowed(candidate: File, allowedExtRefPaths: String): Boolean {
        val target = normalizePath(candidate)
        if (target.isEmpty()) return false
        return splitAllowedPaths(allowedExtRefPaths)
            .asSequence()
            .filter { it.isNotEmpty() }
            .any { root -> target == root || target.startsWith("$root/") }
    }

    internal fun splitAllowedPaths(allowedExtRefPaths: String): List<String> {
        if (allowedExtRefPaths.isEmpty()) return emptyList()
        val result = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < allowedExtRefPaths.length) {
            if (allowedExtRefPaths[i] == ':') {
                val isWindowsDriveColon =
                    i == start + 1 &&
                        allowedExtRefPaths[start].isLetter() &&
                        i + 1 < allowedExtRefPaths.length &&
                        allowedExtRefPaths[i + 1] == '/'
                if (!isWindowsDriveColon) {
                    if (i > start) result += allowedExtRefPaths.substring(start, i)
                    start = i + 1
                }
            }
            i++
        }
        if (start < allowedExtRefPaths.length) {
            result += allowedExtRefPaths.substring(start)
        }
        return result
    }

    private fun normalizePath(file: File): String {
        val raw = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        val slashed = raw.replace('\\', '/')
        return if (slashed.length > 1) slashed.trimEnd('/') else slashed
    }
}
