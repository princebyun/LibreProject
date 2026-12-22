package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.common.ZipReadLimits
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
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
     * Streaming full-package seal using pre-derived [keyMaterial] and unique per-entry random 12-byte
     * GCM IVs. Reads and writes one entry at a time via [ZipFile] -> [AtomicFiles.replaceAtomically],
     * avoiding full-archive RAM duplication and repeated PBKDF2 derivation on autosaves.
     */
    fun seal(sourceFile: File, targetFile: File, keyMaterial: SealingKeyMaterial) {
        require(sourceFile.exists()) { "Source document not found" }
        val limits = ZipReadLimits.PACKAGE_LIMITS

        val parent = targetFile.absoluteFile.parentFile
            ?: throw IOException("No parent directory for ${targetFile.absolutePath}")
        parent.mkdirs()
        val temp = File(parent, ".${targetFile.name}.${System.nanoTime()}.tmp")
        var wroteTemp = false
        try {
            var alreadySealedNeedsCopy = false
            ZipFile(sourceFile).use { sourceZip ->
                val rawEntries = ArrayList<ZipEntry>()
                val enumEntries = sourceZip.entries()
                var entryCount = 0
                while (enumEntries.hasMoreElements()) {
                    val entry = enumEntries.nextElement()
                    entryCount += 1
                    if (entryCount > limits.maxEntries) {
                        throw ZipLimitExceededException("ZIP archive exceeded maximum entry count (${limits.maxEntries})")
                    }
                    if (!entry.isDirectory) {
                        rawEntries += entry
                    }
                }

                val hasPlainContent = rawEntries.any { it.name == OdfPackage.CONTENT_ENTRY }
                if (!hasPlainContent) {
                    require(rawEntries.any { it.name == ENCRYPTED_CONTENT_ENTRY }) {
                        "Only OpenDocument files can be password-protected"
                    }
                    alreadySealedNeedsCopy = sourceFile.canonicalPath != targetFile.canonicalPath
                    return@use
                }

                val random = SecureRandom()
                val manifestAdditions = StringBuilder()
                val originalEntryNames = ArrayList<String>(rawEntries.size)
                var totalReadBytes = 0L
                var mimeTypeStr = ""
                var manifestBytesRaw: ByteArray? = null
                var manifestMethod = ZipEntry.DEFLATED

                fun readEntryBounded(entry: ZipEntry): ByteArray {
                    val remaining = (limits.maxTotalBytes - totalReadBytes).coerceAtLeast(0L)
                    val cap = minOf(limits.maxEntryBytes, remaining)
                    val bytes = sourceZip.getInputStream(entry).use { stream ->
                        BoundedZipReader.readBoundedStream(stream, cap, entry.name)
                    }
                    totalReadBytes += bytes.size.toLong()
                    return bytes
                }

                FileOutputStream(temp).use { fos ->
                    val buffered = BufferedOutputStream(fos)
                    val zip = ZipOutputStream(buffered)
                    try {
                        // 1. Write `mimetype` first and STORED per ODF packaging rules.
                        val mimeEntry = rawEntries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }
                        if (mimeEntry != null) {
                            val mimeBytes = readEntryBounded(mimeEntry)
                            mimeTypeStr = mimeBytes.toString(Charsets.US_ASCII).trim()
                            OdfPackage.putEntry(zip, OdfPackage.Entry(OdfPackage.MIMETYPE_ENTRY, mimeBytes, ZipEntry.STORED))
                        }

                        // 2. Stream remaining entries one-by-one; defer META-INF/manifest.xml until the end.
                        for (entry in rawEntries) {
                            originalEntryNames += entry.name
                            if (entry.name == OdfPackage.MIMETYPE_ENTRY) continue
                            if (entry.name == OdfPackage.MANIFEST_ENTRY) {
                                manifestBytesRaw = readEntryBounded(entry)
                                manifestMethod = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                                continue
                            }

                            val plainBytes = readEntryBounded(entry)
                            val entryMethod = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                            if (!isSealablePayloadEntry(entry.name)) {
                                OdfPackage.putEntry(zip, OdfPackage.Entry(entry.name, plainBytes, entryMethod))
                                continue
                            }

                            val iv = ByteArray(12).also(random::nextBytes)
                            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                            cipher.init(Cipher.ENCRYPT_MODE, keyMaterial.key, GCMParameterSpec(128, iv))
                            cipher.updateAAD(entry.name.toByteArray(Charsets.UTF_8))
                            val ciphertext = cipher.doFinal(plainBytes)

                            val encName = "${entry.name}$ENCRYPTED_ENTRY_SUFFIX"
                            val ivB64 = Base64.getEncoder().encodeToString(iv)
                            val origMethod = if (entryMethod == ZipEntry.STORED) "STORED" else "DEFLATED"
                            manifestAdditions.append(
                                """ <manifest:file-entry xmlns:libre="urn:libreproject:encryption:1.0" manifest:full-path="${XmlText.escapeAttr(encName)}" manifest:media-type="${XmlText.escapeAttr(OdfPackage.mediaTypeFor(entry.name))}" libre:sealed="true" libre:orig-method="$origMethod">""",
                            ).append('\n')
                            manifestAdditions.append(
                                """  <manifest:encryption-data manifest:checksum-type="SHA-256" libre:aad="full-path">""",
                            ).append('\n')
                            manifestAdditions.append(
                                """   <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>""",
                            ).append('\n')
                            manifestAdditions.append(
                                """   <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="${keyMaterial.iterations}" manifest:salt="${keyMaterial.saltB64}"/>""",
                            ).append('\n')
                            manifestAdditions.append("""  </manifest:encryption-data>""").append('\n')
                            manifestAdditions.append(""" </manifest:file-entry>""").append('\n')

                            OdfPackage.putEntry(zip, OdfPackage.Entry(encName, ciphertext, ZipEntry.STORED))
                        }

                        // 3. Emit updated META-INF/manifest.xml preserving original non-sealed entries.
                        val baseManifest = manifestBytesRaw?.toString(Charsets.UTF_8)
                            ?.replace(SEALED_MANIFEST_ENTRY_REGEX, "")
                            ?.replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")
                            ?: OdfPackage.buildManifest(mimeTypeStr, originalEntryNames)
                        val closing = baseManifest.lastIndexOf("</manifest:manifest>")
                        require(closing >= 0) { "META-INF/manifest.xml has no closing manifest element" }
                        val manifestXml = baseManifest.substring(0, closing) + manifestAdditions + baseManifest.substring(closing)
                        OdfPackage.putEntry(
                            zip,
                            OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifestXml.toByteArray(Charsets.UTF_8), manifestMethod),
                        )

                        zip.finish()
                        buffered.flush()
                        fos.flush()
                        fos.fd.sync()
                        wroteTemp = true
                    } finally {
                        runCatching { zip.flush() }
                    }
                }
            }
            // Replace AFTER sourceZip is closed so Windows/NTFS permits in-place atomic rename.
            if (alreadySealedNeedsCopy) {
                AtomicFiles.copyFileAtomically(sourceFile, targetFile)
            } else if (wroteTemp) {
                AtomicFiles.replaceAtomically(temp, targetFile)
            }
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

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
        val limits = ZipReadLimits.PACKAGE_LIMITS

        val parent = file.absoluteFile.parentFile
            ?: throw IOException("No parent directory for ${file.absolutePath}")
        parent.mkdirs()
        val temp = File(parent, ".${file.name}.${System.nanoTime()}.tmp")
        return try {
            val material = ZipFile(file).use { sourceZip ->
                val rawEntries = ArrayList<ZipEntry>()
                val enumEntries = sourceZip.entries()
                var entryCount = 0
                while (enumEntries.hasMoreElements()) {
                    val entry = enumEntries.nextElement()
                    entryCount += 1
                    if (entryCount > limits.maxEntries) {
                        throw ZipLimitExceededException("ZIP archive exceeded maximum entry count (${limits.maxEntries})")
                    }
                    if (!entry.isDirectory) {
                        rawEntries += entry
                    }
                }

                val manifestEntry = rawEntries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
                    ?: error("Missing manifest encryption metadata")
                val encContentEntry = rawEntries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }
                    ?: error("Missing encrypted content stream")

                val manifestBytes = sourceZip.getInputStream(manifestEntry).use {
                    BoundedZipReader.readBoundedStream(it, limits.maxEntryBytes, manifestEntry.name)
                }
                val manifestXml = manifestBytes.toString(Charsets.UTF_8)
                val descriptors = parseEncryptionDescriptors(manifestXml)
                val contentDescriptor = descriptors[ENCRYPTED_CONTENT_ENTRY]
                    ?: error("Missing manifest encryption metadata for $ENCRYPTED_CONTENT_ENTRY")

                val keyCache = HashMap<Pair<String, Int>, SecretKeySpec>()
                var derivedIterations = 0L
                fun resolveKey(desc: EncryptedEntryDescriptor): SecretKeySpec =
                    keyCache.getOrPut(desc.saltB64 to desc.iterationCount) {
                        // A crafted manifest giving every entry its own salt would multiply the
                        // per-key cost by the entry count; the whole archive gets one budget.
                        derivedIterations += desc.iterationCount
                        if (derivedIterations > MAX_TOTAL_PBKDF2_ITERATIONS) {
                            throw ZipLimitExceededException("Archive key derivation exceeded $MAX_TOTAL_PBKDF2_ITERATIONS PBKDF2 iterations")
                        }
                        deriveAes256Key(password, Base64.getDecoder().decode(desc.saltB64), desc.iterationCount)
                    }

                // Always verify password against content.xml.enc BEFORE creating or mutating any files.
                val encContentBytes = sourceZip.getInputStream(encContentEntry).use {
                    BoundedZipReader.readBoundedStream(it, limits.maxEntryBytes, encContentEntry.name)
                }
                val plainContentBytes = decryptEntryBytes(
                    encContentBytes,
                    contentDescriptor,
                    resolveKey(contentDescriptor),
                )

                var totalReadBytes = manifestBytes.size.toLong() + encContentBytes.size.toLong()
                fun readEntryBounded(entry: ZipEntry): ByteArray {
                    val remaining = (limits.maxTotalBytes - totalReadBytes).coerceAtLeast(0L)
                    val cap = minOf(limits.maxEntryBytes, remaining)
                    val bytes = sourceZip.getInputStream(entry).use { stream ->
                        BoundedZipReader.readBoundedStream(stream, cap, entry.name)
                    }
                    totalReadBytes += bytes.size.toLong()
                    return bytes
                }

                FileOutputStream(temp).use { fos ->
                    val buffered = BufferedOutputStream(fos)
                    val zip = ZipOutputStream(buffered)
                    try {
                        val mimeEntry = rawEntries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }
                        if (mimeEntry != null) {
                            val mimeBytes = readEntryBounded(mimeEntry)
                            OdfPackage.putEntry(zip, OdfPackage.Entry(OdfPackage.MIMETYPE_ENTRY, mimeBytes, ZipEntry.STORED))
                        }

                        for (entry in rawEntries) {
                            if (entry.name == OdfPackage.MIMETYPE_ENTRY) continue
                            val descriptor = descriptors[entry.name]
                            when {
                                entry.name == ENCRYPTED_CONTENT_ENTRY -> {
                                    OdfPackage.putEntry(
                                        zip,
                                        OdfPackage.Entry(OdfPackage.CONTENT_ENTRY, plainContentBytes, contentDescriptor.originalMethod),
                                    )
                                }
                                descriptor != null -> {
                                    val cipherBytes = readEntryBounded(entry)
                                    val plainBytes = decryptEntryBytes(cipherBytes, descriptor, resolveKey(descriptor))
                                    val restoredName = entry.name.removeSuffix(ENCRYPTED_ENTRY_SUFFIX)
                                    OdfPackage.putEntry(
                                        zip,
                                        OdfPackage.Entry(restoredName, plainBytes, descriptor.originalMethod),
                                    )
                                }
                                entry.name == OdfPackage.MANIFEST_ENTRY -> {
                                    val cleanedManifest = manifestXml
                                        .replace(SEALED_MANIFEST_ENTRY_REGEX, "")
                                        .replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")
                                    val method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                                    OdfPackage.putEntry(
                                        zip,
                                        OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, cleanedManifest.toByteArray(Charsets.UTF_8), method),
                                    )
                                }
                                else -> {
                                    val bytes = readEntryBounded(entry)
                                    val method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                                    OdfPackage.putEntry(zip, OdfPackage.Entry(entry.name, bytes, method))
                                }
                            }
                        }

                        zip.finish()
                        buffered.flush()
                        fos.flush()
                        fos.fd.sync()
                    } finally {
                        runCatching { zip.flush() }
                    }
                }

                if (contentDescriptor.iterationCount >= PBKDF2_ITERATIONS) {
                    SealingKeyMaterial(
                        saltB64 = contentDescriptor.saltB64,
                        iterations = contentDescriptor.iterationCount,
                        key = resolveKey(contentDescriptor),
                    )
                } else {
                    // Upgrade legacy archives (< 600k iterations) seamlessly on the next save.
                    val freshSalt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                    SealingKeyMaterial(
                        saltB64 = Base64.getEncoder().encodeToString(freshSalt),
                        iterations = PBKDF2_ITERATIONS,
                        key = deriveAes256Key(password, freshSalt, PBKDF2_ITERATIONS),
                    )
                }
            }
            // Replace AFTER sourceZip is closed so Windows/NTFS permits in-place atomic rename.
            AtomicFiles.replaceAtomically(temp, file)
            material
        } finally {
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    /** Verifies [password] and decrypts only `content.xml`. */
    fun decryptContent(encryptedFile: File, password: String): ByteArray {
        val entries = BoundedZipReader.readFilteredEntries(
            encryptedFile,
            ZipReadLimits.PACKAGE_LIMITS,
        ) { name -> name == OdfPackage.MANIFEST_ENTRY || name == ENCRYPTED_CONTENT_ENTRY }
        val manifestXml = entries[OdfPackage.MANIFEST_ENTRY]?.toString(Charsets.UTF_8)
            ?: error("Missing manifest encryption metadata")
        val ciphertext = entries[ENCRYPTED_CONTENT_ENTRY]
            ?: error("Missing encrypted content stream")
        val descriptor = parseEncryptionDescriptors(manifestXml)[ENCRYPTED_CONTENT_ENTRY]
            ?: error("Missing manifest encryption metadata for $ENCRYPTED_CONTENT_ENTRY")
        val key = deriveAes256Key(password, Base64.getDecoder().decode(descriptor.saltB64), descriptor.iterationCount)
        return decryptEntryBytes(ciphertext, descriptor, key)
    }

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
