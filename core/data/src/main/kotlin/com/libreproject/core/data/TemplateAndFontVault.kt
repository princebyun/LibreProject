package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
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
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages user & built-in ODF Templates (`.ott`/`.ots`/`.otp`) and the Custom Font Vault
 * (`.ttf`/`.otf`/`.ttc`) mounted into the native LibreOffice fontconfig search directory.
 */
/** Family names of the user's imported fonts, for font pickers. */
interface CustomFontCatalog {
    suspend fun familyNames(): List<String>

    companion object {
        val NONE: CustomFontCatalog = object : CustomFontCatalog {
            override suspend fun familyNames(): List<String> = emptyList()
        }
    }
}

@Singleton
class TemplateAndFontVault @Inject constructor(
    private val originConnector: DocumentOriginConnector,
    private val preferencesStore: UserPreferencesStore,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : CustomFontCatalog {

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
            .map { file ->
                val ext = file.extension.lowercase()
                DocumentTemplateItem(
                    id = file.name,
                    displayName = file.nameWithoutExtension.replace('_', ' '),
                    family = templateExtensionToFamily(ext),
                    extension = ext,
                    localFilePath = file.absolutePath,
                    isBuiltIn = file.name.startsWith(BUILTIN_PREFIX),
                )
            }
    }

    suspend fun importTemplate(originUri: DocumentUri): Result<DocumentTemplateItem> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val ext = meta.displayName.substringAfterLast('.', "").lowercase()
            require(ext in SUPPORTED_TEMPLATE_EXTENSIONS) {
                "Unsupported template format .$ext (expected .ott, .ots, or .otp)"
            }
            val safeBase = meta.displayName.substringBeforeLast('.')
                .replace(Regex("[^A-Za-z0-9가-힣._ -]"), "_")
                .ifBlank { "Template_${System.currentTimeMillis()}" }
            val dest = File(templatesDirectory(), "${safeBase}.$ext")
            originConnector.copyToWorkingFile(originUri, dest).getOrThrow()
            DocumentTemplateItem(
                id = dest.name,
                displayName = safeBase.replace('_', ' '),
                family = templateExtensionToFamily(ext),
                extension = ext,
                localFilePath = dest.absolutePath,
                isBuiltIn = false,
            )
        }
    }

    suspend fun deleteTemplate(templateId: String): Boolean = withContext(ioDispatcher) {
        if (templateId.startsWith(BUILTIN_PREFIX)) return@withContext false
        val target = File(templatesDirectory(), templateId)
        target.exists() && target.delete()
    }

    /** Instantiates a fresh editable `.odt`/`.ods`/`.odp` document from [template]. */
    suspend fun createDocumentFromTemplate(template: DocumentTemplateItem): Result<DocumentUri> =
        withContext(ioDispatcher) {
            runCatching {
                val src = File(template.localFilePath)
                require(src.exists()) { "Template file not found: ${template.displayName}" }
                val docsDir = File(originConnector.workingSessionsRootDir().parentFile, "local_documents").apply {
                    mkdirs()
                }
                val (targetExt, targetMime) = when (template.family) {
                    DocumentFamily.CALC -> "ods" to "application/vnd.oasis.opendocument.spreadsheet"
                    DocumentFamily.IMPRESS -> "odp" to "application/vnd.oasis.opendocument.presentation"
                    else -> "odt" to "application/vnd.oasis.opendocument.text"
                }
                val cleanTitle = template.displayName.removePrefix("builtin ").replace(' ', '_')
                val dest = File(docsDir, "${cleanTitle}_${System.currentTimeMillis()}.$targetExt")

                val entries = linkedMapOf<String, ByteArray>()
                ZipInputStream(src.inputStream().buffered()).use { zip ->
                    var entry = zip.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) entries[entry.name] = zip.readBytes()
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                entries["mimetype"] = targetMime.toByteArray(Charsets.US_ASCII)
                ZipOutputStream(dest.outputStream().buffered()).use { zip ->
                    for ((name, bytes) in entries) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                }
                DocumentUri(dest.toURI().toString())
            }
        }

    suspend fun listCustomFonts(): List<CustomFontEntry> = withContext(ioDispatcher) {
        customFontsDirectory().listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_FONT_EXTENSIONS }
            .sortedBy { it.name.lowercase() }
            .map { file ->
                CustomFontEntry(
                    id = file.name,
                    familyName = familyNameOf(file),
                    fileName = file.name,
                    localFilePath = file.absolutePath,
                    sizeBytes = file.length(),
                )
            }
    }

    /** Also re-mirrors the vault into the engine's font directory, so it never drifts. */
    override suspend fun familyNames(): List<String> = withContext(ioDispatcher) {
        runCatching { syncEngineFonts() }
        listCustomFonts().map { it.familyName }.distinct().sortedBy { it.lowercase() }
    }

    /** The engine's user font directory (LibreOffice loads it when it starts). */
    fun engineFontsDirectory(): File = LokUserProfile.fontsDir(originConnector.workingSessionsRootDir().parentFile)

    /** Makes the engine font directory hold exactly the vault's fonts. */
    private fun syncEngineFonts() {
        val engineDir = engineFontsDirectory().apply { mkdirs() }
        val vaultFonts = customFontsDirectory().listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in SUPPORTED_FONT_EXTENSIONS }
        val names = vaultFonts.map { it.name }.toSet()
        engineDir.listFiles().orEmpty().filter { it.isFile && it.name !in names }.forEach { it.delete() }
        for (font in vaultFonts) {
            val mirrored = File(engineDir, font.name)
            if (!mirrored.exists() || mirrored.length() != font.length()) font.copyTo(mirrored, overwrite = true)
        }
    }

    private fun familyNameOf(file: File): String =
        runCatching { FontFamilyNameReader.readFamilyName(file.readBytes()) }.getOrNull()
            ?: file.nameWithoutExtension.replace('_', ' ')

    suspend fun importFont(originUri: DocumentUri): Result<CustomFontEntry> = withContext(ioDispatcher) {
        runCatching {
            val meta = originConnector.resolveMetadata(originUri).getOrThrow()
            val ext = meta.displayName.substringAfterLast('.', "").lowercase()
            require(ext in SUPPORTED_FONT_EXTENSIONS) {
                "Unsupported font format .$ext (expected .ttf, .otf, or .ttc)"
            }
            val safeName = meta.displayName.replace(Regex("[^A-Za-z0-9가-힣._ -]"), "_")
                .ifBlank { "Font_${UUID.randomUUID()}.$ext" }
            val dest = File(customFontsDirectory(), safeName)
            originConnector.copyToWorkingFile(originUri, dest).getOrThrow()

            val header = dest.inputStream().use { stream ->
                val buf = ByteArray(4)
                val read = stream.read(buf)
                if (read == 4) buf else ByteArray(0)
            }
            if (!isValidFontHeader(header)) {
                dest.delete()
                error("Invalid TrueType/OpenType font header in ${meta.displayName}")
            }

            preferencesStore.addCustomFontPath(dest.absolutePath)
            syncEngineFonts()
            CustomFontEntry(
                id = dest.name,
                familyName = familyNameOf(dest),
                fileName = dest.name,
                localFilePath = dest.absolutePath,
                sizeBytes = dest.length(),
            )
        }
    }

    suspend fun removeFont(fontId: String): Boolean = withContext(ioDispatcher) {
        val target = File(customFontsDirectory(), fontId)
        val deleted = target.exists() && target.delete()
        preferencesStore.removeCustomFontPath(target.absolutePath)
        runCatching { syncEngineFonts() }
        deleted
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
            ZipOutputStream(f.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("mimetype"))
                zip.write(mime.toByteArray(Charsets.US_ASCII))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("content.xml"))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
    }

    companion object {
        private const val BUILTIN_PREFIX = "builtin_"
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
