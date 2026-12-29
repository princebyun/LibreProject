package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.OfficeFormats
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.lok.LokUserProfile
import com.libreproject.core.model.CustomFontEntry
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentTemplateItem
import com.libreproject.core.model.DocumentUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Family names of the user's imported fonts, for font pickers. */
interface CustomFontCatalog {
    suspend fun familyNames(): List<String>

    companion object {
        val NONE: CustomFontCatalog = object : CustomFontCatalog {
            override suspend fun familyNames(): List<String> = emptyList()
        }
    }
}

/** Keeps documents as templates for new ones. */
interface TemplateStore {
    /**
     * Adds the file that [write] produces as a template called [name]. A template that has this name
     * already is kept: the new one gets a number.
     */
    suspend fun addTemplate(name: String, family: DocumentFamily, write: suspend (File) -> Unit): Result<DocumentTemplateItem>

    companion object {
        val NONE: TemplateStore = object : TemplateStore {
            override suspend fun addTemplate(name: String, family: DocumentFamily, write: suspend (File) -> Unit) =
                Result.failure<DocumentTemplateItem>(UnsupportedOperationException("No template store"))
        }
    }
}

/**
 * Manages user & built-in ODF Templates (`.ott`/`.ots`/`.otp`) and the Custom Font Vault
 * (`.ttf`/`.otf`/`.ttc`) mounted into the native LibreOffice fontconfig search directory.
 */
@Singleton
class TemplateAndFontVault @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val preferencesStore: UserPreferencesStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : CustomFontCatalog, TemplateStore {

    fun templatesDirectory(): File =
        File(originConnector.workingSessionsRootDir().parentFile, "templates_vault").apply { mkdirs() }

    fun customFontsDirectory(): File =
        File(originConnector.workingSessionsRootDir().parentFile, "custom_fonts").apply { mkdirs() }

    suspend fun listTemplates(): List<DocumentTemplateItem> = withContext(ioDispatcher) {
        ensureBuiltInTemplatesSeeded()
        val dir = templatesDirectory()
        dir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_TEMPLATE_EXTENSIONS }
            .sortedBy { it.name.lowercase() }
            .map(::templateItemOf)
    }

    private fun templateItemOf(file: File): DocumentTemplateItem {
        val ext = file.extension.lowercase()
        val isBuiltIn = file.name.startsWith(BUILTIN_PREFIX)
        // Strip internal "builtin_" storage prefix from user-visible display names (#56).
        val rawTitle = if (isBuiltIn) file.nameWithoutExtension.removePrefix(BUILTIN_PREFIX) else file.nameWithoutExtension
        return DocumentTemplateItem(
            id = file.name,
            displayName = rawTitle.replace('_', ' '),
            family = templateExtensionToFamily(ext),
            extension = ext,
            localFilePath = file.absolutePath,
            isBuiltIn = isBuiltIn,
        )
    }

    override suspend fun addTemplate(
        name: String,
        family: DocumentFamily,
        write: suspend (File) -> Unit,
    ): Result<DocumentTemplateItem> = withContext(ioDispatcher) {
        suspendRunCatching {
            val ext = requireNotNull(family.templateExtension) { "$family has no templates" }
            // Documents made from it are called after it, with a time stamp: leave room for that.
            val base = vaultSafeName(name.trim()).take(MAX_TEMPLATE_NAME_CHARS).trim()
                .ifBlank { "Template_${System.currentTimeMillis()}" }
            putIntoVault(File(templatesDirectory(), "$base.$ext"), write, ::requireTemplateArchive) { wanted ->
                generateSequence(2) { it + 1 }
                    .map { number -> File(wanted.parentFile, "${base}_$number.$ext") }
                    .let { numbered -> sequenceOf(wanted) + numbered }
                    .first { !it.exists() }
            }.let(::templateItemOf)
        }
    }

    /** Validate archive structure and entry caps before accepting a template. */
    private fun requireTemplateArchive(staged: File) {
        BoundedZipReader.listEntryNames(staged, ZipReadLimits.PACKAGE_LIMITS.maxEntries)
    }

    suspend fun importTemplate(originUri: DocumentUri): Result<DocumentTemplateItem> = withContext(ioDispatcher) {
        suspendRunCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val ext = meta.displayName.substringAfterLast('.', "").lowercase()
            require(ext in SUPPORTED_TEMPLATE_EXTENSIONS) {
                "Unsupported template format .$ext (expected .ott, .ots, or .otp)"
            }
            val safeBase = vaultSafeName(OfficeFormats.stripKnownOfficeExtension(meta.displayName))
                .ifBlank { "Template" }
            // Auto-number duplicate imported template names instead of silently overwriting (#35).
            val target = putIntoVault(
                wanted = File(templatesDirectory(), "$safeBase.$ext"),
                write = { staged -> originConnector.copyToWorkingFile(originUri, staged).getOrThrow() },
                validate = ::requireTemplateArchive,
                place = { wanted ->
                    generateSequence(2) { it + 1 }
                        .map { n -> File(wanted.parentFile, "${safeBase}_$n.$ext") }
                        .let { numbered -> sequenceOf(wanted) + numbered }
                        .first { !it.exists() }
                },
            )
            templateItemOf(target)
        }
    }

    suspend fun deleteTemplate(templateId: String): Boolean = withContext(ioDispatcher) {
        if (templateId.startsWith(BUILTIN_PREFIX)) return@withContext false
        val target = File(templatesDirectory(), templateId)
        target.exists() && target.delete()
    }

    /** Instantiates a fresh editable `.odt`/`.ods`/`.odp` document from [template] using bounded ZIP reading and ODF packaging rules. */
    suspend fun createDocumentFromTemplate(template: DocumentTemplateItem): Result<DocumentUri> =
        withContext(ioDispatcher) {
            suspendRunCatching {
                val src = File(template.localFilePath)
                require(src.exists()) { "Template file not found: ${template.displayName}" }
                val docsDir = originConnector.appDocumentsDir().apply { mkdirs() }
                val (targetExt, targetMime) = OdfFormats.extensionAndMimeFor(
                    when (template.family) {
                        DocumentFamily.CALC -> DocumentFamily.CALC
                        DocumentFamily.IMPRESS -> DocumentFamily.IMPRESS
                        else -> DocumentFamily.WRITER
                    },
                )
                val cleanTitle = OfficeFormats.sanitizeDocumentBaseName(
                    template.displayName.removePrefix("builtin "),
                    fallback = "Document",
                )
                val dest = generateSequence(2) { it + 1 }
                    .map { n -> File(docsDir, "$cleanTitle ($n).$targetExt") }
                    .let { numbered -> sequenceOf(File(docsDir, "$cleanTitle.$targetExt")) + numbered }
                    .first { !it.exists() }

                val sourceEntries = OdfPackage.readEntries(src, ZipReadLimits.PACKAGE_LIMITS)
                    .filterNot { it.name == OdfPackage.MIMETYPE_ENTRY }
                val hasManifest = sourceEntries.any { it.name == OdfPackage.MANIFEST_ENTRY }
                val normalizedEntries = if (hasManifest) {
                    sourceEntries.map { entry ->
                        if (entry.name == OdfPackage.MANIFEST_ENTRY) {
                            val updatedXml = OdfPackage.withRootMediaType(
                                entry.bytes.toString(Charsets.UTF_8),
                                targetMime,
                            )
                            OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, updatedXml.toByteArray(Charsets.UTF_8), entry.method)
                        } else {
                            entry
                        }
                    }
                } else {
                    val manifestXml = OdfPackage.buildManifest(targetMime, sourceEntries.map { it.name })
                    sourceEntries + OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifestXml.toByteArray(Charsets.UTF_8))
                }
                // First entry is always STORED `mimetype`, followed by entries, fsynced and atomically moved.
                OdfPackage.writeAtomically(dest, targetMime, normalizedEntries)
                DocumentUri(dest.toURI().toString())
            }
        }

    suspend fun listCustomFonts(): List<CustomFontEntry> = withContext(ioDispatcher) {
        vaultFonts().sortedBy { it.name.lowercase() }.map(::fontEntryOf)
    }

    private fun vaultFonts(): List<File> = customFontsDirectory().listFiles().orEmpty()
        .filter { it.isFile && it.extension.lowercase() in SUPPORTED_FONT_EXTENSIONS }

    private fun fontEntryOf(file: File) = CustomFontEntry(
        id = file.name,
        familyName = familyNamesOf(file).joinToString(", "),
        fileName = file.name,
        localFilePath = file.absolutePath,
        sizeBytes = file.length(),
    )

    /** Also re-mirrors the vault into the engine's font directory, so it never drifts. */
    override suspend fun familyNames(): List<String> = withContext(ioDispatcher) {
        runCatching { syncEngineFonts() }
        vaultFonts().flatMap(::familyNamesOf).distinct().sortedBy { it.lowercase() }
    }

    /** The engine's user font directory (LibreOffice loads it when it starts). */
    fun engineFontsDirectory(): File = LokUserProfile.fontsDir(
        originConnector.workingSessionsRootDir().absoluteFile.parentFile ?: originConnector.workingSessionsRootDir(),
    )

    /** Makes the engine font directory hold exactly the vault's fonts. */
    private fun syncEngineFonts() {
        val engineDir = engineFontsDirectory().apply { mkdirs() }
        val vaultFonts = vaultFonts()
        val names = vaultFonts.map { it.name }.toSet()
        engineDir.listFiles().orEmpty().filter { it.isFile && it.name !in names }.forEach { it.delete() }
        for (font in vaultFonts) {
            val mirrored = File(engineDir, font.name)
            if (!mirrored.exists() || mirrored.length() != font.length()) font.copyTo(mirrored, overwrite = true)
        }
    }

    /** Never empty; a collection (`.ttc`) holds several families. */
    private fun familyNamesOf(file: File): List<String> =
        FontFamilyNameReader.readFamilyNames(file).ifEmpty { listOf(file.nameWithoutExtension.replace('_', ' ')) }

    suspend fun importFont(originUri: DocumentUri): Result<CustomFontEntry> = withContext(ioDispatcher) {
        suspendRunCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val ext = meta.displayName.substringAfterLast('.', "").lowercase()
            require(ext in SUPPORTED_FONT_EXTENSIONS) {
                "Unsupported font format .$ext (expected .ttf, .otf, or .ttc)"
            }
            val safeName = vaultSafeName(meta.displayName)
                .ifBlank { "Font_${UUID.randomUUID()}.$ext" }
            val dest = importIntoVault(originUri, File(customFontsDirectory(), safeName)) { staged ->
                val header = staged.inputStream().use { stream ->
                    val buf = ByteArray(4)
                    val read = stream.read(buf)
                    if (read == 4) buf else ByteArray(0)
                }
                check(isValidFontHeader(header)) { "Invalid TrueType/OpenType font header in ${meta.displayName}" }
            }

            preferencesStore.addCustomFontPath(dest.absolutePath)
            syncEngineFonts()
            fontEntryOf(dest)
        }
    }

    suspend fun removeFont(fontId: String): Boolean = withContext(ioDispatcher) {
        val target = File(customFontsDirectory(), fontId)
        val deleted = target.exists() && target.delete()
        preferencesStore.removeCustomFontPath(target.absolutePath)
        runCatching { syncEngineFonts() }
        deleted
    }

    private suspend fun importIntoVault(originUri: DocumentUri, target: File, validate: (File) -> Unit): File =
        putIntoVault(target, { staged -> originConnector.copyToWorkingFile(originUri, staged).getOrThrow() }, validate)

    /**
     * Has [write] fill a hidden staging file next to [wanted], runs [validate] on it, and only then
     * moves it over what [place] makes of [wanted] in one rename. A failed write or a rejected file
     * leaves the vault exactly as it was (an existing file of the same name included).
     */
    private suspend fun putIntoVault(
        wanted: File,
        write: suspend (File) -> Unit,
        validate: (File) -> Unit,
        place: (File) -> File = { it },
    ): File {
        val staged = File(wanted.parentFile, ".import-${UUID.randomUUID()}.tmp")
        try {
            write(staged)
            validate(staged)
            val target = place(wanted)
            AtomicFiles.replaceAtomically(staged, target)
            return target
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    /** A vault file name from a provider's display name; the built-in prefix stays reserved. */
    private fun vaultSafeName(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9가-힣._ -]"), "_").trimStart('.')
        return if (cleaned.startsWith(BUILTIN_PREFIX)) "imported_${cleaned.removePrefix(BUILTIN_PREFIX)}" else cleaned
    }

    private fun ensureBuiltInTemplatesSeeded() {
        val dir = templatesDirectory()
        val builtIns = listOf(
            Triple(
                "${BUILTIN_PREFIX}Business_Report.ott",
                "application/vnd.oasis.opendocument.text-template",
                """<?xml version="1.0" encoding="UTF-8"?><office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text><text:h>업무 보고서 템플릿</text:h><text:p>1. 개요 및 목적</text:p><text:p>2. 주요 추진 결과</text:p></office:text></office:body></office:document-content>""",
            ),
            Triple(
                "${BUILTIN_PREFIX}Budget_Planner.ots",
                "application/vnd.oasis.opendocument.spreadsheet-template",
                """<?xml version="1.0" encoding="UTF-8"?><office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:spreadsheet><table:table table:name="Budget"><table:table-row><table:table-cell><text:p>항목</text:p></table:table-cell><table:table-cell><text:p>예산</text:p></table:table-cell><table:table-cell><text:p>집행</text:p></table:table-cell></table:table-row></table:table></office:spreadsheet></office:body></office:document-content>""",
            ),
            Triple(
                "${BUILTIN_PREFIX}Project_Deck.otp",
                "application/vnd.oasis.opendocument.presentation-template",
                """<?xml version="1.0" encoding="UTF-8"?><office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:presentation><draw:page draw:name="Cover"><draw:frame><draw:text-box><text:h>프로젝트 발표 템플릿</text:h><text:p>부제목 · 발표자 이름</text:p></draw:text-box></draw:frame></draw:page></office:presentation></office:body></office:document-content>""",
            ),
        )
        for ((fileName, mime, xml) in builtIns) {
            val f = File(dir, fileName)
            if (f.exists()) continue
            val contentEntry = OdfPackage.Entry("content.xml", xml.toByteArray(Charsets.UTF_8))
            val manifestEntry = OdfPackage.Entry(
                OdfPackage.MANIFEST_ENTRY,
                OdfPackage.buildManifest(mime, listOf("content.xml")).toByteArray(Charsets.UTF_8),
            )
            OdfPackage.writeAtomically(f, mime, listOf(contentEntry, manifestEntry))
        }
    }

    companion object {
        private const val BUILTIN_PREFIX = "builtin_"
        private const val MAX_TEMPLATE_NAME_CHARS = 60
        val SUPPORTED_TEMPLATE_EXTENSIONS = setOf("ott", "ots", "otp")
        val SUPPORTED_FONT_EXTENSIONS = setOf("ttf", "otf", "ttc")

        fun templateExtensionToFamily(ext: String): DocumentFamily = when (ext.lowercase()) {
            "ots" -> DocumentFamily.CALC
            "otp" -> DocumentFamily.IMPRESS
            else -> DocumentFamily.WRITER
        }

        /** Checks TrueType (`00 01 00 00` / `true`), OpenType (`OTTO`), or Collection (`ttcf`) magic bytes. */
        fun isValidFontHeader(bytes: ByteArray): Boolean {
            if (bytes.size < 4) return false
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            val tag = String(bytes, 0, 4, Charsets.US_ASCII)
            val isTrueType = (b0 == 0x00 && b1 == 0x01 && b2 == 0x00 && b3 == 0x00)
            return isTrueType || tag == "OTTO" || tag == "ttcf" || tag == "true"
        }
    }
}
