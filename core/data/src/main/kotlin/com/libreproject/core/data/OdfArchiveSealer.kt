package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.common.ZipReadLimits
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cached PBKDF2-derived AES-256 key material for a password-sealed editing session.
 * Every sealed save still uses fresh random 12-byte GCM IVs per entry, while avoiding
 * repeating 600,000 PBKDF2 iterations on every autosave checkpoint or origin save.
 */
internal data class SealingKeyMaterial(
    val saltB64: String,
    val iterations: Int,
    val key: SecretKeySpec,
)

/** The password given for a sealed document does not decrypt it. */
class IncorrectArchivePasswordException(cause: Throwable? = null) : Exception("Incorrect document password", cause)

/**
 * The app's password-protected ODF package: every payload entry encrypted on its own with
 * AES-256-GCM, the key derivation and IVs recorded in `META-INF/manifest.xml`.
 *
 * Plain blocking file work that throws on failure; [DocumentSecurityInspector] moves it off the
 * main thread and turns failures into `Result`.
 */
internal object OdfArchiveSealer {

    /** Derives a fresh salted AES-256 [SealingKeyMaterial] at [PBKDF2_ITERATIONS]. */
    fun deriveKeyMaterial(password: String): SealingKeyMaterial {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val key = deriveAes256Key(password, salt, PBKDF2_ITERATIONS)
        return SealingKeyMaterial(saltB64 = saltB64, iterations = PBKDF2_ITERATIONS, key = key)
    }

    /**
     * Seals [sourceFile] into [targetFile] (which may be the same file) using pre-derived
     * [keyMaterial] and a fresh random 12-byte GCM IV per entry. Holds one entry in memory at a
     * time and replaces the target atomically. An already sealed source is copied as it is.
     */
    fun seal(sourceFile: File, targetFile: File, keyMaterial: SealingKeyMaterial) {
        require(sourceFile.exists()) { "Source document not found" }
        val names = BoundedZipReader.listEntryNames(sourceFile, ZipReadLimits.PACKAGE_LIMITS.maxEntries)
        if (OdfPackage.CONTENT_ENTRY !in names) {
            require(ENCRYPTED_CONTENT_ENTRY in names) { "Only OpenDocument files can be password-protected" }
            if (sourceFile.canonicalPath != targetFile.canonicalPath) AtomicFiles.copyFileAtomically(sourceFile, targetFile)
            return
        }
        // The source ZIP is closed before the rename, which NTFS needs for an in-place seal.
        AtomicFiles.writeAtomically(targetFile) { fos ->
            ZipFile(sourceFile).use { sourceZip -> writeSealed(fos, sourceZip, keyMaterial) }
        }
    }

    private fun writeSealed(fos: FileOutputStream, sourceZip: ZipFile, keyMaterial: SealingKeyMaterial) {
        val entries = BoundedZipReader.listEntries(sourceZip)
        val reader = BoundedZipReader.EntryReader(sourceZip)
        val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }?.let(reader::read)
        val random = SecureRandom()
        val manifestAdditions = StringBuilder()

        OdfPackage.writeOdf(fos, mimeType) { out ->
            for (entry in entries) {
                // The manifest goes last: it lists what was encrypted and how.
                if (entry.name == OdfPackage.MIMETYPE_ENTRY || entry.name == OdfPackage.MANIFEST_ENTRY) continue
                val plainBytes = reader.read(entry)
                val entryMethod = BoundedZipReader.writableMethod(entry)
                if (!isSealablePayloadEntry(entry.name)) {
                    out.put(OdfPackage.Entry(entry.name, plainBytes, entryMethod))
                    continue
                }

                val iv = ByteArray(12).also(random::nextBytes)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, keyMaterial.key, GCMParameterSpec(128, iv))
                cipher.updateAAD(entry.name.toByteArray(Charsets.UTF_8))
                val encName = "${entry.name}$ENCRYPTED_ENTRY_SUFFIX"
                manifestAdditions.append(sealedManifestEntry(entry.name, encName, iv, entryMethod, keyMaterial))
                out.put(OdfPackage.Entry(encName, cipher.doFinal(plainBytes), ZipEntry.STORED))
            }

            // Keeps the original's entries for everything that was not sealed.
            val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
            val baseManifest = manifestEntry?.let(reader::read)?.toString(Charsets.UTF_8)?.let(::withoutSealedEntries)
                ?: OdfPackage.buildManifest(
                    mimeType?.toString(Charsets.US_ASCII)?.trim().orEmpty(),
                    entries.map { it.name },
                )
            val closing = baseManifest.lastIndexOf("</manifest:manifest>")
            require(closing >= 0) { "META-INF/manifest.xml has no closing manifest element" }
            val manifestXml = baseManifest.substring(0, closing) + manifestAdditions + baseManifest.substring(closing)
            out.put(
                OdfPackage.Entry(
                    OdfPackage.MANIFEST_ENTRY,
                    manifestXml.toByteArray(Charsets.UTF_8),
                    manifestEntry?.let(BoundedZipReader::writableMethod) ?: ZipEntry.DEFLATED,
                ),
            )
        }
    }

    private fun sealedManifestEntry(
        plainPath: String,
        encryptedPath: String,
        iv: ByteArray,
        originalMethod: Int,
        keyMaterial: SealingKeyMaterial,
    ): String = buildString {
        val method = if (originalMethod == ZipEntry.STORED) "STORED" else "DEFLATED"
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        append(""" <manifest:file-entry xmlns:libre="urn:libreproject:encryption:1.0" manifest:full-path="${XmlText.escapeAttr(encryptedPath)}" manifest:media-type="${XmlText.escapeAttr(OdfPackage.mediaTypeFor(plainPath))}" libre:sealed="true" libre:orig-method="$method">""").append('\n')
        append("""  <manifest:encryption-data manifest:checksum-type="SHA-256" libre:aad="full-path">""").append('\n')
        append("""   <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>""").append('\n')
        append("""   <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="${keyMaterial.iterations}" manifest:salt="${keyMaterial.saltB64}"/>""").append('\n')
        append("""  </manifest:encryption-data>""").append('\n')
        append(""" </manifest:file-entry>""").append('\n')
    }

    private fun withoutSealedEntries(manifestXml: String): String =
        manifestXml.replace(SEALED_MANIFEST_ENTRY_REGEX, "").replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")

    /** Whether [file] holds an encrypted content stream and no plain one, judged by entry names only. */
    fun isSealed(file: File): Boolean = runCatching {
        val names = BoundedZipReader.listEntryNames(file, ZipReadLimits.PACKAGE_LIMITS.maxEntries).toSet()
        ENCRYPTED_CONTENT_ENTRY in names && OdfPackage.CONTENT_ENTRY !in names
    }.getOrDefault(false)

    /**
     * Streaming in-place decryption returning reusable [SealingKeyMaterial] so subsequent saves
     * during the session skip redundant 600,000-iteration PBKDF2 key derivations. Legacy archives
     * (`< PBKDF2_ITERATIONS`) are automatically upgraded to [PBKDF2_ITERATIONS] for future saves.
     * [file] is left untouched on any failure.
     */
    fun unseal(file: File, password: String): SealingKeyMaterial {
        val keys = ArchiveKeys(password)
        // Verify the password against content.xml.enc BEFORE creating or mutating any files.
        val opened = ZipFile(file).use { openSealedContent(it, keys) }

        // The source ZIP is closed before the rename, which NTFS needs for an in-place restore.
        AtomicFiles.writeAtomically(file) { fos ->
            ZipFile(file).use { sourceZip -> writeUnsealed(fos, sourceZip, opened, keys) }
        }

        val descriptor = opened.contentDescriptor
        if (descriptor.iterationCount < PBKDF2_ITERATIONS) return deriveKeyMaterial(password)
        return SealingKeyMaterial(
            saltB64 = descriptor.saltB64,
            iterations = descriptor.iterationCount,
            key = keys.resolve(descriptor),
        )
    }

    /** What [openSealedContent] read: the encryption metadata and the decrypted `content.xml`. */
    private class OpenedContent(
        val manifestXml: String,
        val descriptors: Map<String, EncryptedEntryDescriptor>,
        val contentDescriptor: EncryptedEntryDescriptor,
        val plainContent: ByteArray,
        val readBytes: Long,
    )

    private fun openSealedContent(zip: ZipFile, keys: ArchiveKeys): OpenedContent {
        val entries = BoundedZipReader.listEntries(zip)
        val reader = BoundedZipReader.EntryReader(zip)
        val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
            ?: error("Missing manifest encryption metadata")
        val encContentEntry = entries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }
            ?: error("Missing encrypted content stream")
        val manifestXml = reader.read(manifestEntry).toString(Charsets.UTF_8)
        val descriptors = parseEncryptionDescriptors(manifestXml)
        val contentDescriptor = descriptors[ENCRYPTED_CONTENT_ENTRY]
            ?: error("Missing manifest encryption metadata for $ENCRYPTED_CONTENT_ENTRY")
        val plainContent = decryptEntryBytes(reader.read(encContentEntry), contentDescriptor, keys.resolve(contentDescriptor))
        return OpenedContent(manifestXml, descriptors, contentDescriptor, plainContent, reader.totalBytes)
    }

    private fun writeUnsealed(fos: FileOutputStream, sourceZip: ZipFile, opened: OpenedContent, keys: ArchiveKeys) {
        val entries = BoundedZipReader.listEntries(sourceZip)
        val reader = BoundedZipReader.EntryReader(sourceZip, alreadyReadBytes = opened.readBytes)
        val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }?.let(reader::read)
        OdfPackage.writeOdf(fos, mimeType) { out ->
            for (entry in entries) {
                if (entry.name == OdfPackage.MIMETYPE_ENTRY) continue
                val descriptor = opened.descriptors[entry.name]
                val restored = when {
                    entry.name == ENCRYPTED_CONTENT_ENTRY ->
                        OdfPackage.Entry(OdfPackage.CONTENT_ENTRY, opened.plainContent, opened.contentDescriptor.originalMethod)
                    descriptor != null -> OdfPackage.Entry(
                        name = descriptor.plainPath,
                        bytes = decryptEntryBytes(reader.read(entry), descriptor, keys.resolve(descriptor)),
                        method = descriptor.originalMethod,
                    )
                    entry.name == OdfPackage.MANIFEST_ENTRY -> OdfPackage.Entry(
                        name = OdfPackage.MANIFEST_ENTRY,
                        bytes = withoutSealedEntries(opened.manifestXml).toByteArray(Charsets.UTF_8),
                        method = BoundedZipReader.writableMethod(entry),
                    )
                    else -> OdfPackage.Entry(entry.name, reader.read(entry), BoundedZipReader.writableMethod(entry))
                }
                out.put(restored)
            }
        }
    }

    /**
     * The keys one archive's entries were encrypted with, each derived once. A crafted manifest
     * giving every entry its own salt would multiply the per-key cost by the entry count, so the
     * whole archive gets one budget.
     */
    private class ArchiveKeys(private val password: String) {
        private val cache = HashMap<Pair<String, Int>, SecretKeySpec>()
        private var derivedIterations = 0L

        fun resolve(descriptor: EncryptedEntryDescriptor): SecretKeySpec =
            cache.getOrPut(descriptor.saltB64 to descriptor.iterationCount) {
                derivedIterations += descriptor.iterationCount
                if (derivedIterations > MAX_TOTAL_PBKDF2_ITERATIONS) {
                    throw ZipLimitExceededException("Archive key derivation exceeded $MAX_TOTAL_PBKDF2_ITERATIONS PBKDF2 iterations")
                }
                deriveAes256Key(password, Base64.getDecoder().decode(descriptor.saltB64), descriptor.iterationCount)
            }
    }

    /** Verifies [password] and decrypts only `content.xml`. */
    fun decryptContent(encryptedFile: File, password: String): ByteArray =
        ZipFile(encryptedFile).use { openSealedContent(it, ArchiveKeys(password)) }.plainContent

    private fun decryptEntryBytes(
        ciphertext: ByteArray,
        descriptor: EncryptedEntryDescriptor,
        key: SecretKeySpec,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(descriptor.ivB64)))
        if (descriptor.useFullPathAad) {
            cipher.updateAAD(descriptor.plainPath.toByteArray(Charsets.UTF_8))
        }
        return try {
            cipher.doFinal(ciphertext)
        } catch (wrong: AEADBadTagException) {
            throw IncorrectArchivePasswordException(wrong)
        }
    }

    private data class EncryptedEntryDescriptor(
        val encryptedPath: String,
        val plainPath: String,
        val ivB64: String,
        val saltB64: String,
        val iterationCount: Int,
        val useFullPathAad: Boolean,
        val originalMethod: Int,
    )

    private fun parseEncryptionDescriptors(manifestXml: String): Map<String, EncryptedEntryDescriptor> {
        val result = linkedMapOf<String, EncryptedEntryDescriptor>()
        val blockRegex = Regex("""<manifest:file-entry\b((?:[^>"']|"[^"]*"|'[^']*')*)(?<!/)>([\s\S]*?)</manifest:file-entry>""")
        for (match in blockRegex.findAll(manifestXml)) {
            val headerAttrs = match.groupValues[1]
            val body = match.groupValues[2]
            if (!body.contains("encryption-data", ignoreCase = true)) continue
            val encPath = xmlAttr(headerAttrs, "manifest:full-path")?.let(XmlText::unescape) ?: continue
            if (!encPath.endsWith(ENCRYPTED_ENTRY_SUFFIX)) continue
            val ivB64 = Regex("""initialisation-vector="([^"]+)"""").find(body)?.groupValues?.get(1) ?: continue
            val saltB64 = Regex("""salt="([^"]+)"""").find(body)?.groupValues?.get(1) ?: continue
            val rawIterations = Regex("""iteration-count="(\d+)"""").find(body)?.groupValues?.get(1)?.toIntOrNull()
                ?: LEGACY_PBKDF2_ITERATIONS
            require(rawIterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
                "Unsupported PBKDF2 iteration count: $rawIterations"
            }
            val useAad = body.contains("""libre:aad="full-path"""")
            val origMethod = if (xmlAttr(headerAttrs, "libre:orig-method") == "STORED") {
                ZipEntry.STORED
            } else {
                ZipEntry.DEFLATED
            }
            result[encPath] = EncryptedEntryDescriptor(
                encryptedPath = encPath,
                plainPath = encPath.removeSuffix(ENCRYPTED_ENTRY_SUFFIX),
                ivB64 = ivB64,
                saltB64 = saltB64,
                iterationCount = rawIterations,
                useFullPathAad = useAad,
                originalMethod = origMethod,
            )
        }
        return result
    }

    private fun deriveAes256Key(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        return try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun isSealablePayloadEntry(name: String): Boolean =
        name != OdfPackage.MIMETYPE_ENTRY && !name.startsWith("META-INF/")

    private fun xmlAttr(attrs: String, name: String): String? =
        Regex("""(?:^|\s)${Regex.escape(name)}="([^"]*)"""").find(attrs)?.groupValues?.get(1)

    const val ENCRYPTED_ENTRY_SUFFIX = ".enc"
    const val ENCRYPTED_CONTENT_ENTRY = "content.xml.enc"

    /** OWASP 2023 recommended PBKDF2-HMAC-SHA256 iteration baseline. */
    const val PBKDF2_ITERATIONS = 600_000
    private const val LEGACY_PBKDF2_ITERATIONS = 10_000
    private const val MIN_PBKDF2_ITERATIONS = 10_000
    private const val MAX_PBKDF2_ITERATIONS = 2_000_000

    /** Iterations one archive may spend across all of its distinct (salt, count) keys. */
    const val MAX_TOTAL_PBKDF2_ITERATIONS = MAX_PBKDF2_ITERATIONS.toLong()

    private val SEALED_MANIFEST_ENTRY_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*libre:sealed="true"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")
    private val LEGACY_ENCRYPTION_ENTRY_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*manifest:full-path="content\.xml\.enc"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")
}
