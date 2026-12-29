package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedInputStream
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.common.ZipReadLimits
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cached PBKDF2-derived AES-256 key material for a password-protected ODF session (OASIS ODF 1.2
 * standard encryption: SHA-256 start key + PBKDF2-HMAC-SHA1 + AES-256-CBC).
 * Every save still uses fresh random 16-byte IVs per entry, while avoiding repeating 100,000 PBKDF2
 * iterations on every autosave checkpoint or origin save.
 */
internal data class SealingKeyMaterial(
    val saltB64: String,
    val iterations: Int,
    val key: SecretKeySpec,
)

/** The password given for a sealed document does not decrypt it. */
class IncorrectArchivePasswordException(cause: Throwable? = null) : Exception("Incorrect document password", cause)

/**
 * Password-protected OpenDocument package sealer/unsealer supporting:
 * 1. **OASIS ODF 1.2 Standard Encryption** (write & read): raw-DEFLATE + AES-256-CBC (W3C XML Enc /
 *    PKCS#7 padding) + `sha256-1k` checksum + SHA-256 start-key + PBKDF2-HMAC-SHA1 (100,000 rounds),
 *    interoperable with desktop LibreOffice and standard ODF tools.
 * 2. **Legacy LibreProject `.enc` Encryption** (read-only backward compatibility): AES-256-GCM with
 *    PBKDF2-HMAC-SHA256 (v1 `content.xml.enc` and v2 full-package `.enc` + AAD); automatically
 *    upgraded to OASIS ODF 1.2 standard format on next save.
 *
 * All payload entries are streamed through bounded temporary buffers so large media entries never
 * load into heap memory, and open byte limits strictly exceed save byte limits so every saved
 * encrypted document is guaranteed to reopen.
 */
internal object OdfArchiveSealer {

    /** Standard OASIS ODF 1.2 encryption URIs. */
    const val ODF_ALG_AES256_CBC = "http://www.w3.org/2001/04/xmlenc#aes256-cbc"
    const val ODF_CHECKSUM_SHA256_1K = "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0#sha256-1k"
    const val ODF_CHECKSUM_SHA1_1K = "urn:oasis:names:tc:opendocument:xmlns:manifest:1.0#sha1-1k"
    const val ODF_START_KEY_SHA256 = "http://www.w3.org/2000/09/xmldsig#sha256"
    const val ODF_START_KEY_SHA1 = "http://www.w3.org/2000/09/xmldsig#sha1"

    const val ENCRYPTED_ENTRY_SUFFIX = ".enc"
    const val ENCRYPTED_CONTENT_ENTRY = "content.xml.enc"

    /** Standard ODF 1.2 PBKDF2-HMAC-SHA1 iteration baseline (matching LibreOffice). */
    const val STANDARD_PBKDF2_ITERATIONS = 100_000

    /** Legacy AES-256-GCM PBKDF2-HMAC-SHA256 baseline kept for compatibility references. */
    const val PBKDF2_ITERATIONS = 600_000
    private const val LEGACY_PBKDF2_ITERATIONS = 10_000
    private const val MIN_PBKDF2_ITERATIONS = 1_024
    private const val MAX_PBKDF2_ITERATIONS = 2_000_000

    /** Iterations one archive may spend across all of its distinct key derivations. */
    const val MAX_TOTAL_PBKDF2_ITERATIONS = MAX_PBKDF2_ITERATIONS.toLong()

    /** Streaming byte budgets: open limit strictly exceeds save limit so saved docs always reopen. */
    const val MAX_SEAL_ENTRY_BYTES = 256L * 1024L * 1024L
    const val MAX_SEAL_TOTAL_BYTES = 512L * 1024L * 1024L
    const val MAX_OPEN_ENTRY_BYTES = 384L * 1024L * 1024L
    const val MAX_OPEN_TOTAL_BYTES = 768L * 1024L * 1024L
    private const val MAX_MANIFEST_BYTES = 16L * 1024L * 1024L
    private const val BUFFER_BYTES = 64 * 1024
    private const val CHECKSUM_PREFIX_BYTES = 1024

    /** Derives a fresh salted OASIS ODF 1.2 AES-256 [SealingKeyMaterial]. */
    fun deriveKeyMaterial(password: String): SealingKeyMaterial {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val startKey = MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8))
        val keyBytes = pbkdf2Hmac("HmacSHA1", startKey, salt, STANDARD_PBKDF2_ITERATIONS, 32)
        return SealingKeyMaterial(
            saltB64 = saltB64,
            iterations = STANDARD_PBKDF2_ITERATIONS,
            key = SecretKeySpec(keyBytes, "AES"),
        )
    }

    /**
     * Seals [sourceFile] into [targetFile] (which may be the same file) using OASIS ODF 1.2
     * standard encryption with [keyMaterial] and a fresh random 16-byte IV per payload entry.
     * Streams one entry at a time through a bounded temp file so large media never occupies heap.
     */
    fun seal(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
        maxEntryBytes: Long = MAX_SEAL_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_SEAL_TOTAL_BYTES,
    ) {
        require(sourceFile.exists()) { "Source document not found" }
        if (isSealed(sourceFile)) {
            if (sourceFile.canonicalPath != targetFile.canonicalPath) {
                AtomicFiles.copyFileAtomically(sourceFile, targetFile)
            }
            return
        }
        val names = BoundedZipReader.listEntryNames(sourceFile, ZipReadLimits.PACKAGE_LIMITS.maxEntries)
        require(OdfPackage.CONTENT_ENTRY in names) { "Only OpenDocument files can be password-protected" }

        val tempDir = (targetFile.absoluteFile.parentFile ?: sourceFile.absoluteFile.parentFile)
            ?: File(System.getProperty("java.io.tmpdir", "."))
        AtomicFiles.writeAtomically(targetFile) { fos ->
            ZipFile(sourceFile).use { sourceZip ->
                writeStandardSealed(fos, sourceZip, keyMaterial, tempDir, maxEntryBytes, maxTotalBytes)
            }
        }
    }

    private fun writeStandardSealed(
        fos: FileOutputStream,
        sourceZip: ZipFile,
        keyMaterial: SealingKeyMaterial,
        tempDir: File,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
    ) {
        val entries = BoundedZipReader.listEntries(sourceZip)
        val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }?.let { entry ->
            BoundedInputStream(sourceZip.getInputStream(entry), 4096L, entry.name).use { it.readBytes() }
        }
        val random = SecureRandom()
        val encryptedEntries = linkedMapOf<String, StandardSealedMeta>()
        var remainingTotal = maxTotalBytes

        OdfPackage.writeOdf(fos, mimeType) { out ->
            for (entry in entries) {
                if (entry.name == OdfPackage.MIMETYPE_ENTRY || entry.name == OdfPackage.MANIFEST_ENTRY) continue
                val entryCap = minOf(maxEntryBytes, remainingTotal.coerceAtLeast(0L))
                if (!isSealablePayloadEntry(entry.name)) {
                    // Keep META-INF/* (such as documentsignatures.xml) unencrypted per OASIS ODF 1.2.
                    out.putCopy(entry) { sink ->
                        BoundedInputStream(sourceZip.getInputStream(entry), entryCap, entry.name).use { input ->
                            try {
                                input.copyTo(sink, BUFFER_BYTES)
                            } finally {
                                remainingTotal -= input.readBytes
                            }
                        }
                    }
                    continue
                }

                val iv = ByteArray(16).also(random::nextBytes)
                val staging = File(tempDir, ".seal_entry_${System.nanoTime()}.tmp")
                try {
                    val result = encryptEntryStandardToTemp(
                        source = sourceZip.getInputStream(entry),
                        entryName = entry.name,
                        entryLimit = entryCap,
                        key = keyMaterial.key,
                        iv = iv,
                        tempFile = staging,
                    )
                    remainingTotal -= result.plainSize
                    encryptedEntries[entry.name] = StandardSealedMeta(
                        path = entry.name,
                        plainSize = result.plainSize,
                        checksumB64 = result.checksumB64,
                        ivB64 = Base64.getEncoder().encodeToString(iv),
                    )
                    out.putStream(
                        name = entry.name,
                        method = ZipEntry.STORED,
                        size = result.cipherSize,
                        crc = result.cipherCrc,
                    ) { sink ->
                        FileInputStream(staging).use { it.copyTo(sink, BUFFER_BYTES) }
                    }
                } finally {
                    staging.delete()
                }
            }

            val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
            val existingManifest = manifestEntry?.let { entry ->
                BoundedInputStream(sourceZip.getInputStream(entry), MAX_MANIFEST_BYTES, entry.name)
                    .use { it.readBytes().toString(Charsets.UTF_8) }
            }
            val manifestXml = buildEncryptedManifest(
                existingManifest = existingManifest,
                mimeType = mimeType?.toString(Charsets.US_ASCII)?.trim().orEmpty(),
                allEntryNames = entries.map { it.name },
                encryptedEntries = encryptedEntries,
                keyMaterial = keyMaterial,
            )
            out.put(
                OdfPackage.Entry(
                    OdfPackage.MANIFEST_ENTRY,
                    manifestXml.toByteArray(Charsets.UTF_8),
                    manifestEntry?.let(BoundedZipReader::writableMethod) ?: ZipEntry.DEFLATED,
                ),
            )
        }
    }

    private class StandardSealedResult(
        val plainSize: Long,
        val cipherSize: Long,
        val cipherCrc: Long,
        val checksumB64: String,
    )

    private class StandardSealedMeta(
        val path: String,
        val plainSize: Long,
        val checksumB64: String,
        val ivB64: String,
    )

    /**
     * Streams plaintext -> raw DEFLATE (tapping first 1024 compressed bytes for `sha256-1k`) ->
     * AES-256-CBC/PKCS5Padding -> [tempFile], computing exact ciphertext length and CRC32.
     */
    private fun encryptEntryStandardToTemp(
        source: InputStream,
        entryName: String,
        entryLimit: Long,
        key: SecretKeySpec,
        iv: ByteArray,
        tempFile: File,
    ): StandardSealedResult {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))
        val checksumDigest = MessageDigest.getInstance("SHA-256")
        val crc = CRC32()
        var cipherSize = 0L
        var hashedCompressed = 0
        var plainSize = 0L

        FileOutputStream(tempFile).use { rawOut ->
            val cipherSink = object : OutputStream() {
                private val oneByte = ByteArray(1)
                override fun write(b: Int) {
                    oneByte[0] = b.toByte()
                    write(oneByte, 0, 1)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (len <= 0) return
                    val remainingPrefix = CHECKSUM_PREFIX_BYTES - hashedCompressed
                    if (remainingPrefix > 0) {
                        val toHash = minOf(len, remainingPrefix)
                        checksumDigest.update(b, off, toHash)
                        hashedCompressed += toHash
                    }
                    val encrypted = cipher.update(b, off, len)
                    if (encrypted != null && encrypted.isNotEmpty()) {
                        rawOut.write(encrypted)
                        crc.update(encrypted)
                        cipherSize += encrypted.size
                    }
                }
            }

            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            try {
                DeflaterOutputStream(cipherSink, deflater, BUFFER_BYTES).use { deflateOut ->
                    BoundedInputStream(source, entryLimit, entryName).use { bounded ->
                        val buf = ByteArray(BUFFER_BYTES)
                        while (true) {
                            val read = bounded.read(buf)
                            if (read < 0) break
                            deflateOut.write(buf, 0, read)
                        }
                        plainSize = bounded.readBytes
                    }
                }
            } finally {
                deflater.end()
            }

            val finalBlock = cipher.doFinal()
            if (finalBlock.isNotEmpty()) {
                rawOut.write(finalBlock)
                crc.update(finalBlock)
                cipherSize += finalBlock.size
            }
            rawOut.flush()
        }

        return StandardSealedResult(
            plainSize = plainSize,
            cipherSize = cipherSize,
            cipherCrc = crc.value,
            checksumB64 = Base64.getEncoder().encodeToString(checksumDigest.digest()),
        )
    }

    private fun buildEncryptedManifest(
        existingManifest: String?,
        mimeType: String,
        allEntryNames: List<String>,
        encryptedEntries: Map<String, StandardSealedMeta>,
        keyMaterial: SealingKeyMaterial,
    ): String {
        val base = existingManifest?.let(::stripAllEncryptionEntries)
            ?: OdfPackage.buildManifest(mimeType, allEntryNames)
        // Strip plain file-entry elements for every encrypted path so each path appears exactly once.
        val cleaned = removeFileEntriesForPaths(base, encryptedEntries.keys)
        val closing = cleaned.lastIndexOf("</manifest:manifest>")
        require(closing >= 0) { "META-INF/manifest.xml has no closing manifest element" }
        val additions = buildString {
            for (meta in encryptedEntries.values) {
                append(standardManifestEntry(meta, keyMaterial))
            }
        }
        return cleaned.substring(0, closing) + additions + cleaned.substring(closing)
    }

    private fun standardManifestEntry(meta: StandardSealedMeta, keyMaterial: SealingKeyMaterial): String = buildString {
        append(""" <manifest:file-entry manifest:full-path="${XmlText.escapeAttr(meta.path)}" manifest:media-type="${XmlText.escapeAttr(OdfPackage.mediaTypeFor(meta.path))}" manifest:size="${meta.plainSize}">""").append('\n')
        append("""  <manifest:encryption-data manifest:checksum-type="$ODF_CHECKSUM_SHA256_1K" manifest:checksum="${meta.checksumB64}">""").append('\n')
        append("""   <manifest:algorithm manifest:algorithm-name="$ODF_ALG_AES256_CBC" manifest:initialisation-vector="${meta.ivB64}"/>""").append('\n')
        append("""   <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:key-size="32" manifest:iteration-count="${keyMaterial.iterations}" manifest:salt="${keyMaterial.saltB64}"/>""").append('\n')
        append("""   <manifest:start-key-generation manifest:start-key-generation-name="$ODF_START_KEY_SHA256" manifest:key-size="32"/>""").append('\n')
        append("""  </manifest:encryption-data>""").append('\n')
        append(""" </manifest:file-entry>""").append('\n')
    }

    /**
     * Whether [file] is an encrypted ODF package that [OdfArchiveSealer] can decrypt (either
     * standard OASIS ODF 1.2 AES-256-CBC/PBKDF2 or legacy LibreProject `.enc` AES-256-GCM).
     * Archives using algorithms unsupported here (e.g. Blowfish/Argon2id from desktop LO) return
     * `false` so Full LibreOfficeKit's native password handler opens them directly.
     */
    fun isSealed(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() == 0L) return false
        ZipFile(file).use { zip ->
            val entries = BoundedZipReader.listEntries(zip)
            val names = entries.mapTo(HashSet()) { it.name }
            if (ENCRYPTED_CONTENT_ENTRY in names && OdfPackage.CONTENT_ENTRY !in names) return true
            val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY } ?: return false
            val manifestXml = BoundedInputStream(zip.getInputStream(manifestEntry), MAX_MANIFEST_BYTES, manifestEntry.name)
                .use { it.readBytes().toString(Charsets.UTF_8) }
            val descriptors = parseEncryptionDescriptors(manifestXml)
            val contentDesc = descriptors[OdfPackage.CONTENT_ENTRY] ?: return false
            contentDesc.kind == EncryptionKind.STANDARD_AES256_CBC
        }
    }.getOrDefault(false)

    /** Whether [file] has ANY ODF encryption metadata (standard, legacy, or external algorithm). */
    fun isEncryptedArchive(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() == 0L) return false
        ZipFile(file).use { zip ->
            val entries = BoundedZipReader.listEntries(zip)
            val names = entries.mapTo(HashSet()) { it.name }
            if (ENCRYPTED_CONTENT_ENTRY in names) return true
            val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY } ?: return false
            val manifestXml = BoundedInputStream(zip.getInputStream(manifestEntry), MAX_MANIFEST_BYTES, manifestEntry.name)
                .use { it.readBytes().toString(Charsets.UTF_8) }
            manifestXml.contains("encryption-data", ignoreCase = true)
        }
    }.getOrDefault(false)

    /**
     * Whether an encrypted ODF archive contains any payload entry (outside `mimetype` and
     * `META-INF/`) that is NOT covered by encryption metadata (#44).
     */
    fun hasUnencryptedPayloadEntries(file: File): Boolean = runCatching {
        if (!file.isFile || file.length() == 0L) return false
        ZipFile(file).use { zip ->
            val entries = BoundedZipReader.listEntries(zip)
            val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY } ?: return false
            val manifestXml = BoundedInputStream(zip.getInputStream(manifestEntry), MAX_MANIFEST_BYTES, manifestEntry.name)
                .use { it.readBytes().toString(Charsets.UTF_8) }
            if (!manifestXml.contains("encryption-data", ignoreCase = true) &&
                entries.none { it.name == ENCRYPTED_CONTENT_ENTRY }
            ) {
                return false
            }
            val encryptedPaths = parseAllEncryptedManifestPaths(manifestXml)
            entries.any { entry ->
                isSealablePayloadEntry(entry.name) && entry.name !in encryptedPaths
            }
        }
    }.getOrDefault(false)

    /** In-place unseal convenience wrapper used by tests and legacy callers. */
    fun unseal(
        file: File,
        password: String,
        maxEntryBytes: Long = MAX_OPEN_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_OPEN_TOTAL_BYTES,
    ): SealingKeyMaterial = unseal(file, file, password, maxEntryBytes, maxTotalBytes)

    /**
     * Streaming decryption of [sourceFile] into [targetFile] (which may be a separate temp file so
     * [sourceFile] remains encrypted on disk at all times). Returns reusable OASIS ODF 1.2
     * [SealingKeyMaterial] for subsequent saves; legacy `.enc` archives are automatically upgraded
     * to standard OASIS ODF 1.2 key material for future saves.
     */
    fun unseal(
        sourceFile: File,
        targetFile: File,
        password: String,
        maxEntryBytes: Long = MAX_OPEN_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_OPEN_TOTAL_BYTES,
    ): SealingKeyMaterial {
        val keys = ArchiveKeys(password)
        // Verify password against content.xml (or content.xml.enc) BEFORE creating or mutating any file.
        val opened = ZipFile(sourceFile).use { verifyAndOpenHeader(it, keys, maxEntryBytes) }
        val tempDir = (targetFile.absoluteFile.parentFile ?: sourceFile.absoluteFile.parentFile)
            ?: File(System.getProperty("java.io.tmpdir", "."))

        AtomicFiles.writeAtomically(targetFile) { fos ->
            ZipFile(sourceFile).use { sourceZip ->
                writeUnsealed(fos, sourceZip, opened, keys, tempDir, maxEntryBytes, maxTotalBytes)
            }
        }

        val contentDesc = opened.contentDescriptor
        // Standard ODF 1.2 with current iteration baseline: reuse derived key material directly.
        if (contentDesc.kind == EncryptionKind.STANDARD_AES256_CBC &&
            contentDesc.startKeyAlgorithm == ODF_START_KEY_SHA256 &&
            contentDesc.iterationCount >= STANDARD_PBKDF2_ITERATIONS
        ) {
            return SealingKeyMaterial(
                saltB64 = contentDesc.saltB64,
                iterations = contentDesc.iterationCount,
                key = keys.resolve(contentDesc),
            )
        }
        // Legacy `.enc` or lower-iteration standard archive -> upgrade to current standard key material.
        return deriveKeyMaterial(password)
    }

    /**
     * Decrypts [sourceFile] into [targetFile] using already-derived [keyMaterial] (e.g. to verify
     * signatures over plaintext payload entries of an active encrypted session without re-deriving).
     */
    fun unsealWithKeyMaterial(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
        maxEntryBytes: Long = MAX_OPEN_ENTRY_BYTES,
        maxTotalBytes: Long = MAX_OPEN_TOTAL_BYTES,
    ) {
        val fixedKeys = ArchiveKeys(password = null, prederivedKey = keyMaterial)
        val opened = ZipFile(sourceFile).use { verifyAndOpenHeader(it, fixedKeys, maxEntryBytes) }
        val tempDir = (targetFile.absoluteFile.parentFile ?: sourceFile.absoluteFile.parentFile)
            ?: File(System.getProperty("java.io.tmpdir", "."))
        AtomicFiles.writeAtomically(targetFile) { fos ->
            ZipFile(sourceFile).use { sourceZip ->
                writeUnsealed(fos, sourceZip, opened, fixedKeys, tempDir, maxEntryBytes, maxTotalBytes)
            }
        }
    }

    /** Verifies [password] and decrypts only `content.xml` into memory. */
    fun decryptContent(encryptedFile: File, password: String): ByteArray {
        val keys = ArchiveKeys(password)
        return ZipFile(encryptedFile).use { zip ->
            val opened = verifyAndOpenHeader(zip, keys, MAX_OPEN_ENTRY_BYTES)
            val entry = zip.getEntry(opened.contentEntryName) ?: error("Missing encrypted content entry")
            val out = ByteArrayOutputStream()
            decryptEntryToStream(zip, entry, opened.contentDescriptor, keys.resolve(opened.contentDescriptor), MAX_OPEN_ENTRY_BYTES, out)
            out.toByteArray()
        }
    }

    private class OpenedHeader(
        val manifestXml: String,
        val descriptors: Map<String, EncryptedEntryDescriptor>,
        val contentEntryName: String,
        val contentDescriptor: EncryptedEntryDescriptor,
    )

    private fun verifyAndOpenHeader(
        zip: ZipFile,
        keys: ArchiveKeys,
        maxEntryBytes: Long,
    ): OpenedHeader {
        val entries = BoundedZipReader.listEntries(zip)
        val manifestEntry = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
            ?: error("Missing manifest encryption metadata")
        val manifestXml = BoundedInputStream(zip.getInputStream(manifestEntry), MAX_MANIFEST_BYTES, manifestEntry.name)
            .use { it.readBytes().toString(Charsets.UTF_8) }
        val descriptors = parseEncryptionDescriptors(manifestXml)
        val contentEntry = entries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }
            ?: entries.firstOrNull { it.name == OdfPackage.CONTENT_ENTRY }
            ?: error("Missing encrypted content stream")
        val contentDescriptor = descriptors[contentEntry.name]
            ?: error("Missing manifest encryption metadata for ${contentEntry.name}")
        // Verify password by streaming content entry to a discarding sink.
        val key = keys.resolve(contentDescriptor)
        decryptEntryToStream(zip, contentEntry, contentDescriptor, key, maxEntryBytes, DiscardingOutputStream)
        return OpenedHeader(manifestXml, descriptors, contentEntry.name, contentDescriptor)
    }

    private fun writeUnsealed(
        fos: FileOutputStream,
        sourceZip: ZipFile,
        opened: OpenedHeader,
        keys: ArchiveKeys,
        tempDir: File,
        maxEntryBytes: Long,
        maxTotalBytes: Long,
    ) {
        val entries = BoundedZipReader.listEntries(sourceZip)
        val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }?.let { entry ->
            BoundedInputStream(sourceZip.getInputStream(entry), 4096L, entry.name).use { it.readBytes() }
        }
        var remainingTotal = maxTotalBytes

        OdfPackage.writeOdf(fos, mimeType) { out ->
            for (entry in entries) {
                if (entry.name == OdfPackage.MIMETYPE_ENTRY) continue
                val entryCap = minOf(maxEntryBytes, remainingTotal.coerceAtLeast(0L))
                val descriptor = opened.descriptors[entry.name]
                when {
                    descriptor != null -> {
                        val key = keys.resolve(descriptor)
                        if (descriptor.originalMethod == ZipEntry.STORED) {
                            val staging = File(tempDir, ".unseal_entry_${System.nanoTime()}.tmp")
                            try {
                                val crc = CRC32()
                                var size = 0L
                                FileOutputStream(staging).use { raw ->
                                    val sink = object : OutputStream() {
                                        private val one = ByteArray(1)
                                        override fun write(b: Int) {
                                            one[0] = b.toByte()
                                            write(one, 0, 1)
                                        }

                                        override fun write(b: ByteArray, off: Int, len: Int) {
                                            raw.write(b, off, len)
                                            crc.update(b, off, len)
                                            size += len
                                        }
                                    }
                                    val written = decryptEntryToStream(sourceZip, entry, descriptor, key, entryCap, sink)
                                    remainingTotal -= written
                                    raw.flush()
                                }
                                out.putStream(
                                    name = descriptor.plainPath,
                                    method = ZipEntry.STORED,
                                    size = size,
                                    crc = crc.value,
                                ) { sink ->
                                    FileInputStream(staging).use { it.copyTo(sink, BUFFER_BYTES) }
                                }
                            } finally {
                                staging.delete()
                            }
                        } else {
                            out.putStream(name = descriptor.plainPath, method = ZipEntry.DEFLATED) { sink ->
                                val written = decryptEntryToStream(sourceZip, entry, descriptor, key, entryCap, sink)
                                remainingTotal -= written
                            }
                        }
                    }
                    entry.name == OdfPackage.MANIFEST_ENTRY -> {
                        val restoredManifest = restorePlainManifest(opened.manifestXml, opened.descriptors)
                        out.put(
                            OdfPackage.Entry(
                                name = OdfPackage.MANIFEST_ENTRY,
                                bytes = restoredManifest.toByteArray(Charsets.UTF_8),
                                method = BoundedZipReader.writableMethod(entry),
                            ),
                        )
                    }
                    else -> {
                        out.putCopy(entry) { sink ->
                            BoundedInputStream(sourceZip.getInputStream(entry), entryCap, entry.name).use { input ->
                                try {
                                    input.copyTo(sink, BUFFER_BYTES)
                                } finally {
                                    remainingTotal -= input.readBytes
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Decrypts a single ZIP [entry] directly to [sink] in streaming chunks without loading the
     * entry into memory. Returns the number of plaintext bytes written.
     */
    private fun decryptEntryToStream(
        zip: ZipFile,
        entry: ZipEntry,
        descriptor: EncryptedEntryDescriptor,
        key: SecretKeySpec,
        maxPlainBytes: Long,
        sink: OutputStream,
    ): Long = when (descriptor.kind) {
        EncryptionKind.STANDARD_AES256_CBC -> decryptStandardCbcStream(zip, entry, descriptor, key, maxPlainBytes, sink)
        EncryptionKind.LEGACY_AES256_GCM -> decryptLegacyGcmStream(zip, entry, descriptor, key, maxPlainBytes, sink)
    }

    /**
     * Streams AES-256-CBC decryption handling both W3C XML Encryption (ISO 10126 random padding used
     * by desktop LibreOffice) and PKCS#7 padding, checks the `sha256-1k`/`sha1-1k` compressed-prefix
     * digest, and raw-inflates into [sink].
     */
    private fun decryptStandardCbcStream(
        zip: ZipFile,
        entry: ZipEntry,
        descriptor: EncryptedEntryDescriptor,
        key: SecretKeySpec,
        maxPlainBytes: Long,
        sink: OutputStream,
    ): Long {
        val iv = Base64.getDecoder().decode(descriptor.ivB64)
        if (iv.size != 16) throw IncorrectArchivePasswordException()
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, IvParameterSpec(iv))

        val checksumAlg = when {
            descriptor.checksumType.endsWith("#sha1-1k", ignoreCase = true) ||
                descriptor.checksumType.equals("SHA1/1K", ignoreCase = true) -> "SHA-1"
            else -> "SHA-256"
        }
        val checksumDigest = MessageDigest.getInstance(checksumAlg)
        var hashedCompressed = 0

        // Decrypt stream with a 16-byte trailing holdback so the final block's W3C padding byte is stripped.
        val rawCompressedStream = object : InputStream() {
            private val input = zip.getInputStream(entry)
            private val readBuf = ByteArray(BUFFER_BYTES)
            private var holdback: ByteArray? = null
            private var outBuf = ByteArray(0)
            private var outPos = 0
            private var outLen = 0
            private var eof = false

            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n < 0) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                while (outPos >= outLen) {
                    if (eof) return -1
                    fillNext()
                }
                val count = minOf(len, outLen - outPos)
                System.arraycopy(outBuf, outPos, b, off, count)
                outPos += count
                return count
            }

            private fun fillNext() {
                val n = input.read(readBuf)
                if (n < 0) {
                    eof = true
                    val tail = cipher.doFinal()
                    val combined = concat(holdback, tail)
                    holdback = null
                    if (combined.size < 16 || combined.size % 16 != 0) {
                        throw IncorrectArchivePasswordException()
                    }
                    val padLen = combined[combined.size - 1].toInt() and 0xFF
                    if (padLen !in 1..16 || padLen > combined.size) {
                        throw IncorrectArchivePasswordException()
                    }
                    val unpaddedLen = combined.size - padLen
                    emitDecryptedCompressed(combined, unpaddedLen)
                    verifyChecksum()
                    return
                }
                val plain = cipher.update(readBuf, 0, n) ?: return
                if (plain.isEmpty()) return
                val combined = concat(holdback, plain)
                if (combined.size <= 16) {
                    holdback = combined
                    return
                }
                val emitLen = combined.size - 16
                holdback = combined.copyOfRange(emitLen, combined.size)
                emitDecryptedCompressed(combined, emitLen)
            }

            private fun emitDecryptedCompressed(data: ByteArray, length: Int) {
                if (length <= 0) return
                val remainingPrefix = CHECKSUM_PREFIX_BYTES - hashedCompressed
                if (remainingPrefix > 0) {
                    val toHash = minOf(length, remainingPrefix)
                    checksumDigest.update(data, 0, toHash)
                    hashedCompressed += toHash
                }
                outBuf = data
                outPos = 0
                outLen = length
            }

            private fun verifyChecksum() {
                val expected = descriptor.checksumB64 ?: return
                val actual = Base64.getEncoder().encodeToString(checksumDigest.digest())
                if (actual != expected) throw IncorrectArchivePasswordException()
            }

            private fun concat(a: ByteArray?, b: ByteArray): ByteArray {
                if (a == null || a.isEmpty()) return b
                if (b.isEmpty()) return a
                val out = ByteArray(a.size + b.size)
                System.arraycopy(a, 0, out, 0, a.size)
                System.arraycopy(b, 0, out, a.size, b.size)
                return out
            }

            override fun close() {
                input.close()
            }
        }

        val inflater = Inflater(true)
        var written = 0L
        try {
            InflaterInputStream(rawCompressedStream, inflater, BUFFER_BYTES).use { inflateIn ->
                BoundedInputStream(inflateIn, maxPlainBytes, descriptor.plainPath).use { bounded ->
                    val buf = ByteArray(BUFFER_BYTES)
                    while (true) {
                        val read = bounded.read(buf)
                        if (read < 0) break
                        sink.write(buf, 0, read)
                        written += read
                    }
                }
            }
        } catch (err: ZipLimitExceededException) {
            throw err
        } catch (err: IncorrectArchivePasswordException) {
            throw err
        } catch (err: DataFormatException) {
            throw IncorrectArchivePasswordException(err)
        } catch (err: IOException) {
            if (err.cause is DataFormatException || err.cause is IncorrectArchivePasswordException) {
                throw IncorrectArchivePasswordException(err)
            }
            // Wrong password commonly manifests as corrupt raw-deflate stream (ZipException).
            if (err is java.util.zip.ZipException) throw IncorrectArchivePasswordException(err)
            throw err
        } finally {
            inflater.end()
        }

        if (descriptor.plainSize != null && written != descriptor.plainSize) {
            throw IncorrectArchivePasswordException()
        }
        return written
    }

    /**
     * Streams legacy `.enc` AES-256-GCM decryption into a bounded staging check (verifying GCM auth
     * tag before writing to [sink] — wait: GCM tag only verifies at `doFinal()`, and [writeUnsealed]
     * writes atomically to a sibling temp file, so any `AEADBadTagException` aborts the atomic write
     * and leaves the target file untouched!).
     */
    private fun decryptLegacyGcmStream(
        zip: ZipFile,
        entry: ZipEntry,
        descriptor: EncryptedEntryDescriptor,
        key: SecretKeySpec,
        maxPlainBytes: Long,
        sink: OutputStream,
    ): Long {
        val iv = Base64.getDecoder().decode(descriptor.ivB64)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        if (descriptor.useFullPathAad) {
            cipher.updateAAD(descriptor.plainPath.toByteArray(Charsets.UTF_8))
        }
        var written = 0L
        try {
            BoundedInputStream(zip.getInputStream(entry), maxPlainBytes + 16L, entry.name).use { input ->
                val buf = ByteArray(BUFFER_BYTES)
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    val chunk = cipher.update(buf, 0, read)
                    if (chunk != null && chunk.isNotEmpty()) {
                        written += chunk.size
                        if (written > maxPlainBytes) {
                            throw ZipLimitExceededException("Decrypted entry '${descriptor.plainPath}' exceeded $maxPlainBytes bytes")
                        }
                        sink.write(chunk)
                    }
                }
            }
            val tail = cipher.doFinal()
            if (tail.isNotEmpty()) {
                written += tail.size
                if (written > maxPlainBytes) {
                    throw ZipLimitExceededException("Decrypted entry '${descriptor.plainPath}' exceeded $maxPlainBytes bytes")
                }
                sink.write(tail)
            }
            return written
        } catch (wrong: AEADBadTagException) {
            throw IncorrectArchivePasswordException(wrong)
        }
    }

    private fun restorePlainManifest(
        manifestXml: String,
        descriptors: Map<String, EncryptedEntryDescriptor>,
    ): String {
        val hasStandard = descriptors.values.any { it.kind == EncryptionKind.STANDARD_AES256_CBC }
        if (!hasStandard) {
            // Legacy `.enc` archives kept the original plain `<manifest:file-entry>` lines alongside
            // the appended `libre:sealed="true"` entries.
            return stripLegacyEncryptionEntries(manifestXml)
        }
        // Standard ODF 1.2: replace each `<manifest:file-entry ...><manifest:encryption-data>...</manifest:file-entry>`
        // with a clean self-closing `<manifest:file-entry manifest:full-path="..." manifest:media-type="..."/>`.
        val stripped = stripLegacyEncryptionEntries(manifestXml)
        return FILE_ENTRY_BLOCK_REGEX.replace(stripped) { match ->
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            if (!body.contains("encryption-data", ignoreCase = true)) {
                match.value
            } else {
                val fullPath = xmlAttr(attrs, "manifest:full-path") ?: return@replace ""
                val mediaType = xmlAttr(attrs, "manifest:media-type")
                    ?: OdfPackage.mediaTypeFor(XmlText.unescape(fullPath))
                """ <manifest:file-entry manifest:full-path="$fullPath" manifest:media-type="$mediaType"/>""" + "\n"
            }
        }
    }

    private fun stripLegacyEncryptionEntries(manifestXml: String): String =
        manifestXml.replace(SEALED_MANIFEST_ENTRY_REGEX, "").replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")

    private fun stripAllEncryptionEntries(manifestXml: String): String =
        FILE_ENTRY_BLOCK_REGEX.replace(stripLegacyEncryptionEntries(manifestXml)) { match ->
            if (match.groupValues[2].contains("encryption-data", ignoreCase = true)) "" else match.value
        }

    private fun removeFileEntriesForPaths(manifestXml: String, paths: Set<String>): String {
        if (paths.isEmpty()) return manifestXml
        val step1 = SELF_CLOSING_FILE_ENTRY_REGEX.replace(manifestXml) { match ->
            val path = xmlAttr(match.groupValues[1], "manifest:full-path")?.let(XmlText::unescape)
            if (path != null && path in paths) "" else match.value
        }
        return FILE_ENTRY_BLOCK_REGEX.replace(step1) { match ->
            val path = xmlAttr(match.groupValues[1], "manifest:full-path")?.let(XmlText::unescape)
            if (path != null && path in paths) "" else match.value
        }
    }

    private enum class EncryptionKind {
        STANDARD_AES256_CBC,
        LEGACY_AES256_GCM,
    }

    private data class EncryptedEntryDescriptor(
        val kind: EncryptionKind,
        val encryptedPath: String,
        val plainPath: String,
        val ivB64: String,
        val saltB64: String,
        val iterationCount: Int,
        val checksumType: String,
        val checksumB64: String?,
        val startKeyAlgorithm: String,
        val plainSize: Long?,
        val useFullPathAad: Boolean,
        val originalMethod: Int,
    )

    /**
     * Derives and caches keys for one archive within a single total PBKDF2 iteration budget.
     * Prevents crafted manifests with unique salts per entry from causing CPU DoS.
     */
    private class ArchiveKeys(
        private val password: String?,
        private val prederivedKey: SealingKeyMaterial? = null,
    ) {
        private data class CacheKey(
            val kind: EncryptionKind,
            val saltB64: String,
            val iterations: Int,
            val startKeyAlg: String,
        )

        private val cache = HashMap<CacheKey, SecretKeySpec>()
        private var derivedIterations = 0L

        fun resolve(descriptor: EncryptedEntryDescriptor): SecretKeySpec {
            if (prederivedKey != null &&
                descriptor.kind == EncryptionKind.STANDARD_AES256_CBC &&
                descriptor.saltB64 == prederivedKey.saltB64 &&
                descriptor.iterationCount == prederivedKey.iterations
            ) {
                return prederivedKey.key
            }
            val pw = password ?: throw IncorrectArchivePasswordException()
            val cacheKey = CacheKey(descriptor.kind, descriptor.saltB64, descriptor.iterationCount, descriptor.startKeyAlgorithm)
            return cache.getOrPut(cacheKey) {
                derivedIterations += descriptor.iterationCount
                if (derivedIterations > MAX_TOTAL_PBKDF2_ITERATIONS) {
                    throw ZipLimitExceededException("Archive key derivation exceeded $MAX_TOTAL_PBKDF2_ITERATIONS PBKDF2 iterations")
                }
                val salt = Base64.getDecoder().decode(descriptor.saltB64)
                when (descriptor.kind) {
                    EncryptionKind.STANDARD_AES256_CBC -> {
                        val digestName = if (descriptor.startKeyAlgorithm.endsWith("#sha1", ignoreCase = true) ||
                            descriptor.startKeyAlgorithm.equals("SHA1", ignoreCase = true)
                        ) {
                            "SHA-1"
                        } else {
                            "SHA-256"
                        }
                        val startKey = MessageDigest.getInstance(digestName).digest(pw.toByteArray(Charsets.UTF_8))
                        val keyBytes = pbkdf2Hmac("HmacSHA1", startKey, salt, descriptor.iterationCount, 32)
                        SecretKeySpec(keyBytes, "AES")
                    }
                    EncryptionKind.LEGACY_AES256_GCM -> deriveLegacyAes256Key(pw, salt, descriptor.iterationCount)
                }
            }
        }
    }

    private fun parseAllEncryptedManifestPaths(manifestXml: String): Set<String> {
        val result = HashSet<String>()
        for (match in FILE_ENTRY_BLOCK_REGEX.findAll(manifestXml)) {
            val headerAttrs = match.groupValues[1]
            val body = match.groupValues[2]
            if (!body.contains("encryption-data", ignoreCase = true)) continue
            val path = xmlAttr(headerAttrs, "manifest:full-path")?.let(XmlText::unescape) ?: continue
            result += path
        }
        return result
    }

    private fun parseEncryptionDescriptors(manifestXml: String): Map<String, EncryptedEntryDescriptor> {
        val result = linkedMapOf<String, EncryptedEntryDescriptor>()
        for (match in FILE_ENTRY_BLOCK_REGEX.findAll(manifestXml)) {
            val headerAttrs = match.groupValues[1]
            val body = match.groupValues[2]
            if (!body.contains("encryption-data", ignoreCase = true)) continue
            val fullPath = xmlAttr(headerAttrs, "manifest:full-path")?.let(XmlText::unescape) ?: continue
            val algName = Regex("""algorithm-name="([^"]+)"""").find(body)?.groupValues?.get(1).orEmpty()
            val ivB64 = Regex("""initialisation-vector="([^"]+)"""").find(body)?.groupValues?.get(1) ?: continue
            val saltB64 = Regex("""salt="([^"]+)"""").find(body)?.groupValues?.get(1) ?: continue
            val kdfName = Regex("""key-derivation-name="([^"]+)"""").find(body)?.groupValues?.get(1).orEmpty()
            if (kdfName.isNotEmpty() && !kdfName.equals("PBKDF2", ignoreCase = true)) continue

            val rawIterations = Regex("""iteration-count="(\d+)"""").find(body)?.groupValues?.get(1)?.toIntOrNull()
                ?: LEGACY_PBKDF2_ITERATIONS
            require(rawIterations in MIN_PBKDF2_ITERATIONS..MAX_PBKDF2_ITERATIONS) {
                "Unsupported PBKDF2 iteration count: $rawIterations"
            }

            val isLegacyGcm = fullPath.endsWith(ENCRYPTED_ENTRY_SUFFIX) &&
                algName.equals("AES-256-GCM", ignoreCase = true)
            val isStandardAesCbc = algName.equals(ODF_ALG_AES256_CBC, ignoreCase = true) ||
                algName.equals("AES-256-CBC", ignoreCase = true)

            if (isLegacyGcm) {
                val useAad = body.contains("""libre:aad="full-path"""")
                val origMethod = if (xmlAttr(headerAttrs, "libre:orig-method") == "STORED") {
                    ZipEntry.STORED
                } else {
                    ZipEntry.DEFLATED
                }
                result[fullPath] = EncryptedEntryDescriptor(
                    kind = EncryptionKind.LEGACY_AES256_GCM,
                    encryptedPath = fullPath,
                    plainPath = fullPath.removeSuffix(ENCRYPTED_ENTRY_SUFFIX),
                    ivB64 = ivB64,
                    saltB64 = saltB64,
                    iterationCount = rawIterations,
                    checksumType = "SHA-256",
                    checksumB64 = null,
                    startKeyAlgorithm = "",
                    plainSize = null,
                    useFullPathAad = useAad,
                    originalMethod = origMethod,
                )
            } else if (isStandardAesCbc) {
                val checksumType = Regex("""checksum-type="([^"]+)"""").find(body)?.groupValues?.get(1)
                    ?: ODF_CHECKSUM_SHA256_1K
                if (!checksumType.endsWith("#sha256-1k", ignoreCase = true) &&
                    !checksumType.endsWith("#sha1-1k", ignoreCase = true) &&
                    !checksumType.equals("SHA1/1K", ignoreCase = true)
                ) {
                    continue
                }
                val checksumB64 = Regex("""\bmanifest:checksum="([^"]+)"""").find(body)?.groupValues?.get(1)
                val startKeyAlg = Regex("""start-key-generation-name="([^"]+)"""").find(body)?.groupValues?.get(1)
                    ?: ODF_START_KEY_SHA1
                val plainSize = xmlAttr(headerAttrs, "manifest:size")?.toLongOrNull()
                result[fullPath] = EncryptedEntryDescriptor(
                    kind = EncryptionKind.STANDARD_AES256_CBC,
                    encryptedPath = fullPath,
                    plainPath = fullPath,
                    ivB64 = ivB64,
                    saltB64 = saltB64,
                    iterationCount = rawIterations,
                    checksumType = checksumType,
                    checksumB64 = checksumB64,
                    startKeyAlgorithm = startKeyAlg,
                    plainSize = plainSize,
                    useFullPathAad = false,
                    originalMethod = ZipEntry.DEFLATED,
                )
            }
        }
        return result
    }

    /** RFC 2898 PBKDF2-HMAC taking raw binary [passwordBytes] (required for ODF SHA-256 start keys). */
    internal fun pbkdf2Hmac(
        macAlgorithm: String,
        passwordBytes: ByteArray,
        salt: ByteArray,
        iterations: Int,
        keyLenBytes: Int,
    ): ByteArray {
        val mac = Mac.getInstance(macAlgorithm)
        mac.init(SecretKeySpec(passwordBytes, macAlgorithm))
        val hLen = mac.macLength
        val blockCount = (keyLenBytes + hLen - 1) / hLen
        val out = ByteArray(blockCount * hLen)
        val blockIndex = ByteArray(4)
        for (i in 1..blockCount) {
            blockIndex[0] = (i ushr 24).toByte()
            blockIndex[1] = (i ushr 16).toByte()
            blockIndex[2] = (i ushr 8).toByte()
            blockIndex[3] = i.toByte()
            mac.reset()
            mac.update(salt)
            mac.update(blockIndex)
            var u = mac.doFinal()
            val t = u.copyOf()
            for (iter in 2..iterations) {
                mac.reset()
                u = mac.doFinal(u)
                for (j in t.indices) {
                    t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
            }
            System.arraycopy(t, 0, out, (i - 1) * hLen, hLen)
        }
        return out.copyOf(keyLenBytes)
    }

    private fun deriveLegacyAes256Key(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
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

    private object DiscardingOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    private val FILE_ENTRY_BLOCK_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b((?:[^>"']|"[^"]*"|'[^']*')*)(?<!/)>([\s\S]*?)</manifest:file-entry>\s*""")
    private val SELF_CLOSING_FILE_ENTRY_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b((?:[^>"']|"[^"]*"|'[^']*')*)/>\s*""")
    private val SEALED_MANIFEST_ENTRY_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*libre:sealed="true"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")
    private val LEGACY_ENCRYPTION_ENTRY_REGEX =
        Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*manifest:full-path="content\.xml\.enc"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")
}
