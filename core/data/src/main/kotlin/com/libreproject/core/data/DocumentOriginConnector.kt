package com.libreproject.core.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.libreproject.core.model.DocumentUri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import javax.inject.Inject
import javax.inject.Singleton

data class OriginFileMetadata(
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModifiedMillis: Long,
)

/**
 * External file/SAF I/O boundary (ARCHITECTURE.md ADR-03).
 * Abstracts ContentResolver SAF streams and local file URIs for clean JVM unit testing.
 */
interface DocumentOriginConnector {
    fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata>
    fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long>
    fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit>
    fun workingSessionsRootDir(): File
}

@Singleton
class AndroidDocumentOriginConnector @Inject constructor(
    @ApplicationContext private val context: Context,
) : DocumentOriginConnector {

    override fun workingSessionsRootDir(): File {
        return File(context.filesDir, "working_sessions").apply { mkdirs() }
    }

    override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
        val parsed = Uri.parse(uri.raw)
        if (parsed.scheme.isNullOrEmpty() || parsed.scheme == "file") {
            val file = File(parsed.path ?: uri.raw)
            if (!file.exists()) throw FileNotFoundException("Local file not found: ${file.absolutePath}")
            val ext = file.extension.lowercase()
            return@runCatching OriginFileMetadata(
                displayName = file.name,
                mimeType = mimeTypeForExtension(ext),
                sizeBytes = file.length(),
                lastModifiedMillis = file.lastModified(),
            )
        }

        var name: String? = null
        var size = 0L
        context.contentResolver.query(parsed, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }

        val resolvedName = name?.takeIf { it.isNotBlank() }
            ?: parsed.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "document.odt"
        val resolvedMime = context.contentResolver.getType(parsed)
            ?: mimeTypeForExtension(resolvedName.substringAfterLast('.', "").lowercase())

        OriginFileMetadata(
            displayName = resolvedName,
            mimeType = resolvedMime,
            sizeBytes = size,
            lastModifiedMillis = System.currentTimeMillis(),
        )
    }

    override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
        destinationFile.parentFile?.mkdirs()
        val parsed = Uri.parse(uri.raw)
        if (parsed.scheme.isNullOrEmpty() || parsed.scheme == "file") {
            val source = File(parsed.path ?: uri.raw)
            if (!source.exists()) throw FileNotFoundException("Source file not found: ${source.absolutePath}")
            source.inputStream().buffered().use { input ->
                destinationFile.outputStream().buffered().use { output ->
                    return@runCatching input.copyTo(output)
                }
            }
        }

        val inputStream = context.contentResolver.openInputStream(parsed)
            ?: throw FileNotFoundException("Unable to open SAF input stream: ${uri.raw}")
        inputStream.buffered().use { input ->
            destinationFile.outputStream().buffered().use { output ->
                input.copyTo(output)
            }
        }
    }

    override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
        val parsed = Uri.parse(targetUri.raw)
        if (parsed.scheme.isNullOrEmpty() || parsed.scheme == "file") {
            val target = File(parsed.path ?: targetUri.raw)
            target.parentFile?.mkdirs()
            sourceFile.inputStream().buffered().use { input ->
                target.outputStream().buffered().use { output ->
                    input.copyTo(output)
                }
            }
            return@runCatching
        }

        val outputStream = context.contentResolver.openOutputStream(parsed, "wt")
            ?: throw FileNotFoundException("Unable to open SAF output stream: ${targetUri.raw}")
        sourceFile.inputStream().buffered().use { input ->
            outputStream.buffered().use { output ->
                input.copyTo(output)
            }
        }
    }

    companion object {
        fun mimeTypeForExtension(ext: String): String = when (ext) {
            "odt" -> "application/vnd.oasis.opendocument.text"
            "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
            "odp" -> "application/vnd.oasis.opendocument.presentation"
            "odg" -> "application/vnd.oasis.opendocument.graphics"
            "odf" -> "application/vnd.oasis.opendocument.formula"
            "odb" -> "application/vnd.oasis.opendocument.database"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "pdf" -> "application/pdf"
            "csv" -> "text/csv"
            else -> "text/plain"
        }
    }
}
