package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.TwipConverter
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.KeptCopy
import com.libreproject.core.model.KeptCopyKind
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * Names of the copies kept next to the documents they came from. The original name, why the copy
 * was made and when are all in the file name, so a copy stays recognizable without a database row.
 */
internal object KeptCopyFiles {

    private const val MAX_BASE_BYTES = 160
    private const val UNKNOWN_NAME = "document"
    private const val DAMAGED_DRAFT_PREFIX = "corrupt_base_"

    private val KIND_TOKENS = mapOf(
        KeptCopyKind.CONFLICT to "conflict",
        KeptCopyKind.RECOVERY to "recovered",
        KeptCopyKind.PREVIOUS_ORIGINAL to "previous",
        KeptCopyKind.OLDER_VERSION to "version",
    )
    private val NAME_REGEX = Regex("""^(.+)_(${KIND_TOKENS.values.joinToString("|")})_(\d+)(\.[^.]+)?$""")

    fun directory(originConnector: DocumentOriginConnector): File =
        File(originConnector.workingSessionsRootDir(), WorkingCopyCoordinator.CONFLICTS_DIR)

    /** `Report.odt` → `Report_conflict_1700000000000.odt`; never a path, and short enough for any file system. */
    fun nameFor(displayName: String, kind: KeptCopyKind, timestampMillis: Long): String {
        val safeName = OfficeFormats.safeLeafName(displayName) ?: UNKNOWN_NAME
        val extension = safeName.substringAfterLast('.', "").takeIf { it.isNotEmpty() && it.length < safeName.length - 1 }
        val base = if (extension != null) safeName.removeSuffix(".$extension") else safeName
        // A leading dot would hide the copy like a half-written file.
        val visibleBase = base.trimStart('.').ifBlank { UNKNOWN_NAME }
        val name = "${visibleBase.takeUtf8Bytes(MAX_BASE_BYTES)}_${KIND_TOKENS.getValue(kind)}_$timestampMillis"
        return if (extension != null) "$name.$extension" else name
    }

    /** Creates an empty file for a copy in [dir] that no other copy uses. */
    fun createFile(dir: File, displayName: String, kind: KeptCopyKind, timestampMillis: Long): File {
        dir.mkdirs()
        return generateSequence(timestampMillis) { it + 1 }
            .map { File(dir, nameFor(displayName, kind, it)) }
            .first { it.createNewFile() }
    }

    /** Moves the origin backup [backup] to the kept copies in [dir] and returns where it is now. */
    fun keepBackup(backup: File, dir: File): File {
        val known = backup.takeIf { NAME_REGEX.matches(it.name) }?.let(::describe)
        val target = createFile(
            dir = dir,
            displayName = known?.originalName ?: guessDisplayName(backup),
            kind = KeptCopyKind.PREVIOUS_ORIGINAL,
            timestampMillis = known?.savedAtEpochMillis ?: backup.lastModified(),
        )
        try {
            AtomicFiles.replaceAtomically(backup, target)
        } catch (failure: IOException) {
            target.delete()
            throw failure
        }
        return target
    }

    /** What [file] is, read from its name; `null` for a half-written file. */
    fun describe(file: File): KeptCopy? {
        if (!file.isFile || file.name.startsWith(".")) return null
        val match = NAME_REGEX.matchEntire(file.name)
        val originalName = match?.let { it.groupValues[1] + it.groupValues[4] } ?: file.name
        val isDamagedDraft = match == null && file.name.startsWith(DAMAGED_DRAFT_PREFIX)
        return KeptCopy(
            uri = DocumentUri(file.toURI().toString()),
            kind = when {
                isDamagedDraft -> KeptCopyKind.DAMAGED_DRAFT
                else -> KIND_TOKENS.entries.find { it.value == match?.groupValues?.get(2) }?.key ?: KeptCopyKind.CONFLICT
            },
            originalName = originalName,
            family = TwipConverter.inferDocumentFamily(originalName, null).takeUnless { isDamagedDraft },
            savedAtEpochMillis = match?.groupValues?.get(3)?.toLongOrNull() ?: file.lastModified(),
            sizeBytes = file.length(),
        )
    }

    /** A name for a backup that earlier versions of the app kept without one, by what the file holds. */
    private fun guessDisplayName(file: File): String {
        val extension = runCatching {
            ZipFile(file).use { zip ->
                val odfMime = zip.getEntry(OdfPackage.MIMETYPE_ENTRY)
                    ?.let { entry -> zip.getInputStream(entry).use { it.readNBytesCompat(MAX_MIME_BYTES) } }
                    ?.toString(Charsets.US_ASCII)
                    ?.trim()
                OfficeFormats.extensionForMimeType(odfMime)
                    ?: OOXML_MAIN_PARTS.entries.find { zip.getEntry(it.key) != null }?.value
            }
        }.getOrNull() ?: runCatching {
            "pdf".takeIf { file.inputStream().use { it.readNBytesCompat(4) }.toString(Charsets.US_ASCII) == "%PDF" }
        }.getOrNull()
        return if (extension != null) "$UNKNOWN_NAME.$extension" else UNKNOWN_NAME
    }

    private const val MAX_MIME_BYTES = 128
    private val OOXML_MAIN_PARTS = mapOf(
        "word/document.xml" to "docx",
        "xl/workbook.xml" to "xlsx",
        "ppt/presentation.xml" to "pptx",
    )

    private fun InputStream.readNBytesCompat(limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var count = 0
        while (count < limit) {
            val read = read(buffer, count, limit - count)
            if (read < 0) break
            count += read
        }
        return buffer.copyOf(count)
    }

    /** The longest start of the text that fits in [limit] UTF-8 bytes, never half a character. */
    private fun String.takeUtf8Bytes(limit: Int): String {
        var bytes = 0
        var end = 0
        while (end < length) {
            val codePoint = codePointAt(end)
            bytes += when {
                codePoint < 0x80 -> 1
                codePoint < 0x800 -> 2
                codePoint < 0x10000 -> 3
                else -> 4
            }
            if (bytes > limit) break
            end += Character.charCount(codePoint)
        }
        return substring(0, end)
    }
}
