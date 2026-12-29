package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/** Which version of a local file this is; [contentHash] decides, the rest only saves reading it again. */
internal data class LocalFileState(val contentHash: String, val sizeBytes: Long, val lastModifiedMillis: Long) {
    companion object {
        fun of(file: File): LocalFileState {
            // Before the content: a save in between then only looks like a change once more.
            val size = file.length()
            val modified = file.lastModified()
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return LocalFileState(digest.digest().joinToString("") { "%02x".format(it) }, size, modified)
        }
    }
}

/** A document in the app and the server file it belongs to, as they were when both were last the same. */
@Serializable
internal data class WebDavLink(
    val accountId: String,
    val remoteUrl: String,
    val localPath: String,
    val etag: String?,
    val contentHash: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
    /**
     * SHA-256 of what was sent since, each recorded right before its PUT. Any of them may be on the
     * server although no answer came, and is then no change by someone else (#24).
     */
    val pendingUploadHashes: List<String> = emptyList(),
)

/**
 * Remembers the [WebDavLink]s, one small file each, inside the app. The ETag in a link is the
 * version of the server file this document is based on: another one there means someone else changed it.
 */
internal class WebDavLinkFiles(private val originConnector: DocumentOriginConnector) {
    private val dir: File get() = File(originConnector.workingSessionsRootDir(), DIR)

    fun find(accountId: String, remoteUrl: String): WebDavLink? =
        read(fileFor(accountId, remoteUrl))?.takeIf { it.accountId == accountId && it.remoteUrl == remoteUrl }

    /** Every link whose document still exists. */
    fun list(): List<WebDavLink> = dir.listFiles().orEmpty().mapNotNull(::read).filter { File(it.localPath).isFile }

    fun save(link: WebDavLink) {
        val bytes = JSON.encodeToString(WebDavLink.serializer(), link).toByteArray(Charsets.UTF_8)
        AtomicFiles.writeAtomically(fileFor(link.accountId, link.remoteUrl)) { it.write(bytes) }
    }

    fun remove(accountId: String, remoteUrl: String) {
        fileFor(accountId, remoteUrl).delete()
    }

    fun removeAccount(accountId: String) = removeWhere { it.accountId == accountId }

    /** Every link whose document matches [document], whether or not [document] still exists on disk. */
    fun linksForDocument(document: File): List<WebDavLink> {
        val canonical = runCatching { document.canonicalPath }.getOrNull()
        return dir.listFiles().orEmpty().mapNotNull(::read).filter { link ->
            link.localPath == document.absolutePath ||
                link.localPath == document.path ||
                (canonical != null && runCatching { File(link.localPath).canonicalPath }.getOrNull() == canonical)
        }
    }

    /** Updates stored local path references when an in-app document is renamed (G10). */
    fun updateLocalPath(oldDocument: File, newDocument: File) {
        val oldCanonical = runCatching { oldDocument.canonicalPath }.getOrNull()
        dir.listFiles().orEmpty().forEach { file ->
            val link = read(file) ?: return@forEach
            val matches = link.localPath == oldDocument.absolutePath ||
                link.localPath == oldDocument.path ||
                (oldCanonical != null && runCatching { File(link.localPath).canonicalPath }.getOrNull() == oldCanonical)
            if (matches) {
                save(link.copy(localPath = newDocument.absolutePath))
            }
        }
    }

    /** The document is gone: a later one with the same name must not replace the server file. */
    fun removeDocument(document: File) {
        val canonical = runCatching { document.canonicalPath }.getOrNull()
        removeWhere { link ->
            link.localPath == document.absolutePath ||
                link.localPath == document.path ||
                (canonical != null && runCatching { File(link.localPath).canonicalPath }.getOrNull() == canonical)
        }
    }

    private fun removeWhere(matches: (WebDavLink) -> Boolean) {
        dir.listFiles().orEmpty().filter { file -> read(file)?.let(matches) == true }.forEach { it.delete() }
    }

    /** `null` for a half-written or damaged file: the next sync then compares the contents instead. */
    private fun read(file: File): WebDavLink? =
        if (!file.isFile || file.name.startsWith(".")) null
        else runCatching { JSON.decodeFromString(WebDavLink.serializer(), file.readText()) }.getOrNull()

    private fun fileFor(accountId: String, remoteUrl: String) = File(dir, webDavWorkName(accountId, remoteUrl))

    companion object {
        const val DIR = "webdav_links"
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
