package com.libreproject.core.data.testing

import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.data.DocumentOriginConnector
import com.libreproject.core.data.OriginFileMetadata
import com.libreproject.core.model.DocumentUri
import java.io.File
import java.net.URI

/**
 * [DocumentOriginConnector] backed by real files: `file:` URIs are read and written directly, or every
 * URI maps to [fixedSource] when it is set (SAF-like origins).
 *
 * Tests that control modification times, simulate failures or record calls keep their own connector.
 */
class FileOriginConnector(
    private val rootDir: File,
    private val fixedSource: File? = null,
    private val mimeTypeOf: (File) -> String = { OfficeFormats.mimeTypeForExtension(it.extension) },
) : DocumentOriginConnector {

    /** URIs whose persisted permission was released, in call order. */
    val releasedUris = mutableListOf<DocumentUri>()

    override fun workingSessionsRootDir(): File = rootDir

    override fun resolveMetadata(uri: DocumentUri): Result<OriginFileMetadata> = runCatching {
        val file = fileFor(uri)
        OriginFileMetadata(
            displayName = file.name,
            mimeType = mimeTypeOf(file),
            sizeBytes = file.length(),
            lastModifiedMillis = file.lastModified(),
        )
    }

    override fun copyToWorkingFile(uri: DocumentUri, destinationFile: File): Result<Long> = runCatching {
        destinationFile.parentFile?.mkdirs()
        fileFor(uri).copyTo(destinationFile, overwrite = true).length()
    }

    override fun writeFromWorkingFile(sourceFile: File, targetUri: DocumentUri): Result<Unit> = runCatching {
        sourceFile.copyTo(fileFor(targetUri), overwrite = true)
        Unit
    }

    override fun releasePersistableUriPermission(uri: DocumentUri) {
        releasedUris += uri
    }

    private fun fileFor(uri: DocumentUri): File = fixedSource ?: File(URI(uri.raw))
}
