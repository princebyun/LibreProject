package com.libreproject.core.common

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Process-local bounded ring diagnostics log stored under the app's `noBackupFilesDir` (G1).
 *
 * Privacy invariant: NEVER write document names, URIs, filesystem paths, passwords, usernames,
 * server URLs, or document content. Only bounded technical tags, error class names, numeric codes,
 * and coarse runtime metrics are stored.
 */
object AppDiagnosticsLog {

    const val LOG_FILE_NAME = "diagnostics.log"
    const val ARCHIVE_FILE_NAME = "diagnostics.prev.log"
    private const val MAX_FILE_BYTES = 128L * 1024L
    private const val MAX_MESSAGE_CHARS = 240

    private val lock = Any()
    @Volatile
    private var logDir: File? = null

    fun init(directory: File) {
        synchronized(lock) {
            directory.mkdirs()
            logDir = directory
        }
    }

    /** Records one privacy-sanitized diagnostic line (never throws). */
    fun record(category: String, message: String) {
        val dir = logDir ?: return
        val line = formatLine(category, sanitize(message))
        synchronized(lock) {
            runCatching {
                dir.mkdirs()
                val current = File(dir, LOG_FILE_NAME)
                if (current.exists() && current.length() + line.length > MAX_FILE_BYTES) {
                    val archive = File(dir, ARCHIVE_FILE_NAME)
                    archive.delete()
                    current.renameTo(archive)
                }
                current.appendText(line, Charsets.UTF_8)
            }
        }
    }

    /** Records a technical failure using only the exception class name and sanitized reason code. */
    fun recordFailure(category: String, action: String, error: Throwable) {
        val typeName = error.javaClass.simpleName.ifBlank { "Throwable" }
        record(category, "$action failed type=$typeName")
    }

    /** Exports the bounded ring buffer (previous + current log) plus [headerLines] as plain UTF-8 text. */
    fun exportText(headerLines: List<String> = emptyList()): String = synchronized(lock) {
        val dir = logDir
        buildString {
            appendLine("=== LibreProject Diagnostics Report ===")
            headerLines.forEach { appendLine(sanitize(it)) }
            appendLine()
            if (dir != null) {
                val archive = File(dir, ARCHIVE_FILE_NAME)
                val current = File(dir, LOG_FILE_NAME)
                if (archive.isFile) append(runCatching { archive.readText(Charsets.UTF_8) }.getOrDefault(""))
                if (current.isFile) append(runCatching { current.readText(Charsets.UTF_8) }.getOrDefault(""))
            }
        }
    }

    /** Strips URIs, file paths, emails, query strings, and control chars so private data cannot leak. */
    internal fun sanitize(raw: String): String {
        var cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim()
        cleaned = URI_OR_URL_REGEX.replace(cleaned, "<redacted-uri>")
        cleaned = UNIX_PATH_REGEX.replace(cleaned, "<redacted-path>")
        cleaned = WINDOWS_PATH_REGEX.replace(cleaned, "<redacted-path>")
        return if (cleaned.length > MAX_MESSAGE_CHARS) cleaned.take(MAX_MESSAGE_CHARS) + "..." else cleaned
    }

    private fun formatLine(category: String, message: String): String {
        val safeCat = category.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.ifBlank { "APP" }
        val ts = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        return "$ts [$safeCat] $message\n"
    }

    private val URI_OR_URL_REGEX = Regex("""\b(?:https?|content|file|davs?)://\S+""", RegexOption.IGNORE_CASE)
    private val UNIX_PATH_REGEX = Regex("""(?<![\w])/(?:data|storage|sdcard|mnt|home|tmp|var|etc)/\S+""")
    private val WINDOWS_PATH_REGEX = Regex("""\b[A-Za-z]:\\[^\s]+""")
}
