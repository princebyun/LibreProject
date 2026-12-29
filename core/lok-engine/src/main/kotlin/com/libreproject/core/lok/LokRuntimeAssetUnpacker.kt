package com.libreproject.core.lok

import android.content.Context
import com.libreproject.core.common.LibreTrace
import com.libreproject.core.common.XmlText
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest

/**
 * Extracts LibreOffice's `assets/unpack/` payload (`sofficerc`, UNO `.rdb` registries,
 * bundled metric-compatible fonts, and `etc/fonts/fonts.conf`) into the app's data directory
 * before `libreofficekit_initialize` runs.
 *
 * Files under `assets/program/` and `assets/share/` stay inside the APK and are read directly
 * by `liblo-native-code.so` via `AAssetManager`.
 *
 * Safe to call from several threads at once (the application's start-up pre-warm, an
 * `ACTION_VIEW` open, `NativeLokBridge.initialize`): one caller unpacks while the others wait
 * and then reuse its result, and every file is written to a temporary sibling and renamed into
 * place, so the engine never reads a half-written registry or `fonts.conf`.
 */
internal object LokRuntimeAssetUnpacker {
    private const val TAG = "LokAssetUnpacker"
    const val UNPACK_ASSET_ROOT = "unpack"
    const val VERSION_ASSET_PATH = "program/versionrc"
    const val FONTS_CONF_REL_PATH = "etc/fonts/fonts.conf"
    const val STAMP_FILE_NAME = ".lok_assets_stamp"
    const val MANIFEST_FILE_NAME = ".lok_unpacked_files"

    private const val METRIC_ALIAS_MARKER = "<!-- LibreProject metric & CJK aliases -->"
    private const val TEMP_SUFFIX = ".unpack-tmp"

    /** Serializes every unpack in the process (single flight). */
    private val unpackLock = Any()

    /** Set once this process has a complete, current unpack: later calls skip the disk checks. */
    @Volatile
    private var unpackedInThisProcess = false

    private val REQUIRED_UNPACKED_FILES = listOf(
        "program/sofficerc",
        "program/udkapi.rdb",
        "program/offapi.rdb",
        FONTS_CONF_REL_PATH,
    )

    /** `false` in a preview build, which ships without the LibreOffice engine and its assets. */
    fun isEngineBundled(context: Context): Boolean =
        !runCatching { context.assets.list(UNPACK_ASSET_ROOT) }.getOrNull().isNullOrEmpty()

    fun ensureUnpacked(context: Context): Boolean {
        if (unpackedInThisProcess) return true
        return synchronized(unpackLock) {
            // A package update restarts the process, so a success here stays valid for its lifetime.
            unpackedInThisProcess ||
                LibreTrace.section(LibreTrace.ENGINE_UNPACK) { ensureUnpackedLocked(context) }
                    .also { unpackedInThisProcess = it }
        }
    }

    private fun ensureUnpackedLocked(context: Context): Boolean {
        val assetManager = context.assets
        if (!isEngineBundled(context)) return false

        val dataDir = File(context.applicationInfo.dataDir)
        val fontCacheDir = File(context.cacheDir, "fontconfig").apply { mkdirs() }
        val userFontsDir = LokUserProfile.fontsDir(context.filesDir).apply { mkdirs() }
        val versionStamp = readVersionStamp(context)

        return unpackDirectoryTree(
            listAssets = { path -> runCatching { assetManager.list(path) }.getOrNull() },
            openAsset = { path -> assetManager.open(path) },
            targetRoot = dataDir,
            fontCacheDir = fontCacheDir,
            userFontsDir = userFontsDir,
            stampContent = versionStamp,
        )
    }

    internal fun unpackDirectoryTree(
        listAssets: (String) -> Array<String>?,
        openAsset: (String) -> InputStream,
        targetRoot: File,
        fontCacheDir: File,
        userFontsDir: File,
        stampContent: String,
    ): Boolean = synchronized(unpackLock) {
        unpackDirectoryTreeLocked(listAssets, openAsset, targetRoot, fontCacheDir, userFontsDir, stampContent)
    }

    private fun unpackDirectoryTreeLocked(
        listAssets: (String) -> Array<String>?,
        openAsset: (String) -> InputStream,
        targetRoot: File,
        fontCacheDir: File,
        userFontsDir: File,
        stampContent: String,
    ): Boolean {
        val topEntries = listAssets(UNPACK_ASSET_ROOT)
        if (topEntries.isNullOrEmpty()) return false

        fontCacheDir.mkdirs()
        userFontsDir.mkdirs()

        val stampFile = File(targetRoot, STAMP_FILE_NAME)
        val manifestFile = File(targetRoot, MANIFEST_FILE_NAME)
        val alreadyCurrent = stampFile.isFile &&
            runCatching { stampFile.readText(Charsets.UTF_8) }.getOrNull() == stampContent &&
            REQUIRED_UNPACKED_FILES.all { File(targetRoot, it).isFile }
        if (alreadyCurrent) {
            return true
        }
        val previousFiles = if (manifestFile.isFile) {
            runCatching { manifestFile.readLines(Charsets.UTF_8).filter { it.isNotBlank() }.toSet() }.getOrDefault(emptySet())
        } else {
            emptySet()
        }
        // Re-unpacking: drop the old stamp first so a crash midway is redone on the next start.
        stampFile.delete()

        val bundledFontsDir = File(targetRoot, "user/fonts").apply { mkdirs() }
        val unpackedFiles = LinkedHashSet<String>()

        fun copyRecursive(assetPath: String, relPath: String): Boolean {
            val children = listAssets(assetPath)
            if (children != null && children.isNotEmpty()) {
                val dir = if (relPath.isEmpty()) targetRoot else File(targetRoot, relPath)
                if (!dir.exists() && !dir.mkdirs()) return false
                for (child in children) {
                    val childAssetPath = "$assetPath/$child"
                    val childRelPath = if (relPath.isEmpty()) child else "$relPath/$child"
                    if (!copyRecursive(childAssetPath, childRelPath)) return false
                }
                return true
            }

            if (relPath.isEmpty()) return true
            val outFile = File(targetRoot, relPath)
            outFile.parentFile?.mkdirs()

            return runCatching {
                if (relPath == FONTS_CONF_REL_PATH) {
                    val rawConf = openAsset(assetPath).use { it.readBytes().toString(Charsets.UTF_8) }
                    val rewritten = buildFontConfigXml(
                        rawFontsConf = rawConf,
                        fontCacheDir = fontCacheDir,
                        bundledFontsDir = bundledFontsDir,
                        userFontsDir = userFontsDir,
                    )
                    writeAtomically(outFile) { it.write(rewritten.toByteArray(Charsets.UTF_8)) }
                } else {
                    openAsset(assetPath).use { input ->
                        writeAtomically(outFile) { output -> input.copyTo(output) }
                    }
                }
                unpackedFiles += relPath
                true
            }.getOrElse { err ->
                runCatching { Log.e(TAG, "Failed to unpack asset $assetPath -> $outFile", err) }
                false
            }
        }

        val copied = copyRecursive(UNPACK_ASSET_ROOT, "")
        if (!copied) return false

        // Prune obsolete unpacked files left over from an older engine version (#48).
        val rootCanonical = runCatching { targetRoot.canonicalFile }.getOrNull()
        if (rootCanonical != null) {
            (previousFiles - unpackedFiles).forEach { obsoleteRel ->
                val target = File(targetRoot, obsoleteRel)
                val canonical = runCatching { target.canonicalFile }.getOrNull()
                if (canonical != null && canonical.path.startsWith(rootCanonical.path + File.separator)) {
                    runCatching { target.delete() }
                }
            }
        }

        runCatching {
            writeAtomically(manifestFile) { it.write(unpackedFiles.joinToString("\n").toByteArray(Charsets.UTF_8)) }
            writeAtomically(stampFile) { it.write(stampContent.toByteArray(Charsets.UTF_8)) }
        }
        return true
    }

    /**
     * Writes [target] through a temporary sibling that is synced and then renamed over it, so a
     * reader sees either the previous file or the complete new one, never a partial write.
     */
    internal fun writeAtomically(target: File, write: (OutputStream) -> Unit) {
        val temp = File(target.parentFile, target.name + TEMP_SUFFIX)
        try {
            FileOutputStream(temp).use { output ->
                write(output)
                output.flush()
                output.fd.sync()
            }
            // POSIX rename replaces atomically; the delete fallback is only for file systems that refuse.
            if (!temp.renameTo(target) && !(target.delete() && temp.renameTo(target))) {
                throw IOException("Could not move ${temp.name} over ${target.name}")
            }
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }

    /**
     * Rewrites upstream LibreOffice Android's `fonts.conf` so:
     * 1. `<cachedir>` points to this app's writable cache directory (instead of hardcoded
     *    `/data/data/org.documentfoundation.libreoffice/fontconfig`).
     * 2. Both bundled metric-compatible fonts (`<dataDir>/user/fonts`) and the user's Custom Font
     *    Vault (`<filesDir>/lo_user_profile/user/fonts`) are registered as fontconfig `<dir>` roots.
     * 3. Desktop Office & Korean font aliases resolve cleanly without layout drift (ARCHITECTURE.md 7.4).
     */
    internal fun buildFontConfigXml(
        rawFontsConf: String,
        fontCacheDir: File,
        bundledFontsDir: File,
        userFontsDir: File,
    ): String {
        val escapedCacheDir = XmlText.escapeText(fontCacheDir.absolutePath)
        val escapedBundledDir = XmlText.escapeText(bundledFontsDir.absolutePath)
        val escapedUserDir = XmlText.escapeText(userFontsDir.absolutePath)

        var xml = rawFontsConf.replace("@@APPLICATION_ID@@", "libreproject")

        val cacheTagRegex = Regex("<cachedir>[^<]*</cachedir>")
        xml = if (cacheTagRegex.containsMatchIn(xml)) {
            cacheTagRegex.replace(xml) { "<cachedir>$escapedCacheDir</cachedir>" }
        } else {
            xml.replace("</fontconfig>", "\t<cachedir>$escapedCacheDir</cachedir>\n</fontconfig>")
        }

        val extraDirs = buildString {
            if (!xml.contains(escapedBundledDir)) {
                append("\t<dir>$escapedBundledDir</dir>\n")
            }
            if (!xml.contains(escapedUserDir) && escapedUserDir != escapedBundledDir) {
                append("\t<dir>$escapedUserDir</dir>\n")
            }
        }
        if (extraDirs.isNotEmpty()) {
            val systemDirTag = "<dir>/system/fonts</dir>"
            xml = if (xml.contains(systemDirTag)) {
                xml.replace(systemDirTag, "$systemDirTag\n$extraDirs".trimEnd('\n'))
            } else {
                xml.replace("<fontconfig>", "<fontconfig>\n$extraDirs".trimEnd('\n'))
            }
        }

        if (!xml.contains(METRIC_ALIAS_MARKER)) {
            val aliasBlock = """
                |	$METRIC_ALIAS_MARKER
                |	<alias><family>Calibri</family><prefer><family>Carlito</family></prefer></alias>
                |	<alias><family>Cambria</family><prefer><family>Caladea</family></prefer></alias>
                |	<alias><family>Arial</family><prefer><family>Liberation Sans</family></prefer></alias>
                |	<alias><family>Times New Roman</family><prefer><family>Liberation Serif</family></prefer></alias>
                |	<alias><family>Courier New</family><prefer><family>Liberation Mono</family></prefer></alias>
                |	<alias><family>Malgun Gothic</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>맑은 고딕</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>NanumGothic</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>나눔고딕</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>Gulim</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>Dotum</family><prefer><family>Noto Sans CJK KR</family><family>Roboto</family></prefer></alias>
                |	<alias><family>Batang</family><prefer><family>Noto Serif CJK KR</family><family>Droid Serif</family></prefer></alias>
                |	<alias><family>바탕</family><prefer><family>Noto Serif CJK KR</family><family>Droid Serif</family></prefer></alias>
            """.trimMargin()
            xml = if (xml.contains("</fontconfig>")) {
                xml.replace("</fontconfig>", "$aliasBlock\n</fontconfig>")
            } else {
                "$xml\n$aliasBlock\n"
            }
        }

        return xml
    }

    /**
     * Converts a local filesystem path into an RFC-3986 percent-encoded `file://` URL so spaces,
     * Hangul/Unicode characters, `#`, `%`, and `?` are preserved safely across LibreOffice's
     * `getAbsoluteURL()` (`rtl::Uri::convertRelToAbs`) in `documentLoad` and `saveAs`.
     */
    internal fun toLokFileUrl(pathOrUrl: String): String {
        val trimmed = pathOrUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        if (trimmed.startsWith("file://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("vnd.", ignoreCase = true)
        ) {
            return trimmed
        }
        val normalized = trimmed.replace('\\', '/')
        val absolutePath = if (normalized.startsWith("/")) normalized else "/$normalized"
        return URI("file", "", absolutePath, null).toASCIIString()
    }

    private fun readVersionStamp(context: Context): String {
        val versionBytes = runCatching {
            context.assets.open(VERSION_ASSET_PATH).use { it.readBytes() }
        }.getOrDefault(ByteArray(0))
        val digest = MessageDigest.getInstance("SHA-256").digest(versionBytes)
            .joinToString("") { "%02x".format(it) }
        val lastUpdate = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)
        return "$digest|${context.packageName}|$lastUpdate|${context.applicationInfo.sourceDir}"
    }
}
