package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.StarBasicMacroEntry
import com.libreproject.core.model.X509CertificateSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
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
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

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

/**
 * Inspects and updates OpenDocument security layers:
 * 1. ODF `META-INF/documentsignatures.xml` X.509 XMLDSig / XAdES verification (with Inclusive/Exclusive C14N,
 *    same-document `#id` references, XAdES certificate binding, and package coverage) & local signing
 * 2. Streaming full-package password-based AES-256-GCM ODF encryption (`META-INF/manifest.xml` metadata)
 * 3. XXE-safe StarBasic macro discovery (`Basic/<Lib>/<Mod>.xml`) for explicit user-approval sandboxing
 */
@Singleton
class DocumentSecurityInspector private constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val trustAnchorsProvider: () -> Set<TrustAnchor>,
) {

    @Inject
    constructor(
        @IoDispatcher ioDispatcher: CoroutineDispatcher,
    ) : this(ioDispatcher, ::loadSystemTrustAnchors)

    /** Internal constructor for unit tests supplying explicit PKIX trust anchors. */
    internal constructor(
        ioDispatcher: CoroutineDispatcher,
        trustAnchors: Set<TrustAnchor>,
    ) : this(ioDispatcher, { trustAnchors })

    /** Derives a fresh salted AES-256 [SealingKeyMaterial] at [PBKDF2_ITERATIONS] off the main thread. */
    internal suspend fun deriveSealingKeyMaterial(password: String): SealingKeyMaterial = withContext(ioDispatcher) {
        require(password.isNotEmpty()) { "Encryption password must not be empty" }
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val key = deriveAes256Key(password, salt, PBKDF2_ITERATIONS)
        SealingKeyMaterial(saltB64 = saltB64, iterations = PBKDF2_ITERATIONS, key = key)
    }

    suspend fun inspectSecurity(workingFilePath: String): DocumentSecurityState = withContext(ioDispatcher) {
        val file = File(workingFilePath)
        if (!file.exists()) return@withContext DocumentSecurityState()

        val entryNames = runCatching {
            BoundedZipReader.listEntryNames(file, ZipReadLimits.PACKAGE_LIMITS.maxEntries).toSet()
        }.getOrNull() ?: return@withContext DocumentSecurityState()

        val metaEntries = runCatching {
            BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
                name == MANIFEST_ENTRY || name == SIGNATURES_ENTRY
            }
        }.getOrDefault(emptyMap())

        val manifestXml = metaEntries[MANIFEST_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
        val signaturesBytes = metaEntries[SIGNATURES_ENTRY]
        val signaturesXml = signaturesBytes?.toString(Charsets.UTF_8).orEmpty()

        val isEncrypted = manifestXml.contains("encryption-data", ignoreCase = true) ||
            ENCRYPTED_CONTENT_ENTRY in entryNames
        val hasModifyPw = manifestXml.contains("modify-password", ignoreCase = true)

        if (signaturesXml.isBlank() || signaturesBytes == null) {
            return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.NONE,
                signatures = emptyList(),
            )
        }

        val trimmedSigBytes = trimLeadingXmlPrologWhitespace(signaturesBytes)
        val doc = runCatching { XmlText.parseDocument(trimmedSigBytes, namespaceAware = true) }.getOrNull()
            ?: return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.INVALID,
                signatures = emptyList(),
            )

        val evaluation = evaluateDocumentSignatures(doc, file, entryNames)

        val signatureState = when {
            evaluation.summaries.isEmpty() -> SignatureState.INVALID
            !evaluation.allDigestsValid -> SignatureState.INVALID
            evaluation.signatureValueTampered -> SignatureState.INVALID
            evaluation.summaries.any { !it.isTrusted } || !evaluation.cryptographicSignatureVerified ->
                SignatureState.UNTRUSTED_CERT
            !evaluation.allPayloadEntriesCovered -> SignatureState.PARTIAL
            else -> SignatureState.VALID
        }

        DocumentSecurityState(
            isPasswordEncrypted = isEncrypted,
            hasModifyPassword = hasModifyPw,
            signatureState = signatureState,
            signatures = evaluation.summaries,
        )
    }

    suspend fun scanStarBasicMacros(workingFilePath: String): List<StarBasicMacroEntry> = withContext(ioDispatcher) {
        val file = File(workingFilePath)
        if (!file.exists()) return@withContext emptyList()

        val macroEntries = runCatching {
            BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { path ->
                isMacroSourcePath(path)
            }
        }.getOrDefault(emptyMap())

        val result = mutableListOf<StarBasicMacroEntry>()

        for ((path, bytes) in macroEntries) {
            val segments = path.removePrefix("Scripts/").split('/')
            val library = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "Standard"
            val module = segments.last().substringBeforeLast('.').ifBlank { "Module1" }
            val sourceText = extractStarBasicSource(bytes)
            val names = STARBASIC_PROC_REGEX.findAll(sourceText).map { it.groupValues[1] }.distinct().toList()
            val macroNames = names.ifEmpty { listOf("Main") }
            val preview = sourceText.lines().take(10).joinToString("\n").ifBlank { "Sub Main\nEnd Sub" }

            for (macroName in macroNames) {
                result += StarBasicMacroEntry(
                    library = library,
                    module = module,
                    macroName = macroName,
                    scriptUri = "vnd.sun.star.script:$library.$module.$macroName?language=Basic&location=document",
                    sourcePreview = preview,
                )
            }
        }
        result
    }

    private fun extractStarBasicSource(bytes: ByteArray): String {
        val domText = runCatching {
            XmlText.parseDocument(bytes, namespaceAware = false).documentElement?.textContent
        }.getOrNull()
        if (domText != null) return domText.trim()
        // Fallback for malformed XML: strip tags BEFORE unescaping so StarBasic `<`/`>` operators survive.
        val strippedTags = bytes.toString(Charsets.UTF_8).replace(Regex("<[^>]+>"), "")
        return XmlText.unescape(strippedTags).trim()
    }

    /**
     * Embeds an ODF `META-INF/documentsignatures.xml` local self-issued integrity record computing
     * real SHA-256 digests over all document payload entries and a certificate fingerprint.
     *
     * Because this local summary is not backed by a CA-verified X.509 certificate chain,
     * [inspectSecurity] classifies it as [SignatureState.UNTRUSTED_CERT] (tamper-evident, not CA-trusted).
     */
    suspend fun signDocumentArchive(
        workingFilePath: String,
        signerCommonName: String,
        issuerName: String = "CN=LibreProject Android Local CA",
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        suspendRunCatching {
            val file = File(workingFilePath)
            require(file.exists()) { "Document working copy not found" }
            val ext = file.extension.lowercase()
            require(ext in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) {
                "Local X.509 archive signing requires an OpenDocument format (.$ext is not supported)"
            }
            val cleanSigner = signerCommonName.trim().ifEmpty { "LibreProject Signer" }
            val entries = OdfPackage.readEntries(file)

            val payloadTargets = entries.filter { isRequiredSignedEntry(it.name) }
            val manifestTarget = entries.firstOrNull { it.name == MANIFEST_ENTRY }
            val targets = buildList {
                addAll(payloadTargets)
                if (manifestTarget != null) add(manifestTarget)
            }
            val referencesXml = StringBuilder()
            var primaryDigestB64 = ""
            if (targets.isNotEmpty()) {
                for (entry in targets) {
                    val digestB64 = Base64.getEncoder().encodeToString(sha256(entry.bytes))
                    if (entry.name == CONTENT_ENTRY || primaryDigestB64.isEmpty()) {
                        primaryDigestB64 = digestB64
                    }
                    referencesXml.append(
                        """      <ds:Reference URI="${XmlText.escapeAttr(encodeUriPath(entry.name))}">
        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
        <ds:DigestValue>$digestB64</ds:DigestValue>
      </ds:Reference>
""",
                    )
                }
            } else {
                val digestB64 = Base64.getEncoder().encodeToString(sha256(file.readBytes()))
                primaryDigestB64 = digestB64
                referencesXml.append(
                    """      <ds:Reference URI="$CONTENT_ENTRY">
        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
        <ds:DigestValue>$digestB64</ds:DigestValue>
      </ds:Reference>
""",
                )
            }

            val now = Instant.now()
            val until = now.plus(365L, ChronoUnit.DAYS)
            val iso = DateTimeFormatter.ISO_INSTANT
            val serialHex = ByteArray(8).also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02X".format(it) }
            val fingerprint = sha256("CN=$cleanSigner|$serialHex|$primaryDigestB64".toByteArray(Charsets.UTF_8))
                .joinToString(":") { "%02X".format(it) }

            val signatureXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
                append("""<document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"""").append('\n')
                append("""    xmlns:ds="http://www.w3.org/2000/09/xmldsig#"""").append('\n')
                append("""    xmlns:libre="urn:libreproject:xmlsecurity:1.0">""").append('\n')
                append("""  <ds:Signature Id="ID_$serialHex">""").append('\n')
                append("""    <ds:SignedInfo>""").append('\n')
                append(referencesXml)
                append("""    </ds:SignedInfo>""").append('\n')
                append("""    <ds:KeyInfo>""").append('\n')
                append(
                    """      <libre:X509Summary subject="CN=${XmlText.escapeAttr(cleanSigner)}" issuer="${XmlText.escapeAttr(issuerName)}"""",
                ).append('\n')
                append(
                    """          serial="$serialHex" validFrom="${iso.format(now)}" validUntil="${iso.format(until)}"""",
                ).append('\n')
                append("""          sha256="$fingerprint"/>""").append('\n')
                append("""    </ds:KeyInfo>""").append('\n')
                append("""  </ds:Signature>""").append('\n')
                append("""</document-signatures>""")
            }

            val signatureEntry = OdfPackage.Entry(SIGNATURES_ENTRY, signatureXml.toByteArray(Charsets.UTF_8))
            val signed = if (entries.any { it.name == SIGNATURES_ENTRY }) {
                entries.map { if (it.name == SIGNATURES_ENTRY) signatureEntry else it }
            } else {
                entries + signatureEntry
            }
            OdfPackage.writeEntriesAtomically(file, signed)
            inspectSecurity(workingFilePath)
        }
    }

    /**
     * Encrypts ALL non-metadata payload entries (`content.xml`, `styles.xml`, `meta.xml`,
     * `settings.xml`, `Thumbnails/`, `Pictures/`, `Basic/`, etc.) with PBKDF2-HMAC-SHA256
     * ([PBKDF2_ITERATIONS]) and unique per-entry AES-256-GCM random IVs + entry-path AAD.
     */
    suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        password: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
            require(password.isNotEmpty()) { "Encryption password must not be empty" }
            val keyMaterial = deriveSealingKeyMaterial(password)
            savePasswordProtectedArchive(sourceFile, targetFile, keyMaterial).getOrThrow()
        }
    }

    /**
     * Streaming full-package seal using pre-derived [keyMaterial] and unique per-entry random 12-byte
     * GCM IVs. Reads and writes one entry at a time via [ZipFile] -> [AtomicFiles.writeAtomically],
     * avoiding full-archive RAM duplication and repeated PBKDF2 derivation on autosaves.
     */
    internal suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching {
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

                    val hasPlainContent = rawEntries.any { it.name == CONTENT_ENTRY }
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
                                if (entry.name == MANIFEST_ENTRY) {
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
                                OdfPackage.Entry(MANIFEST_ENTRY, manifestXml.toByteArray(Charsets.UTF_8), manifestMethod),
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
                Unit
            } finally {
                if (temp.exists()) runCatching { temp.delete() }
            }
        }
    }

    /**
     * Whether [file] is a package sealed by [savePasswordProtectedArchive] (encrypted stream, no plain content).
     * Inspects central-directory entry names only without decompressing archive bytes.
     */
    suspend fun isPasswordSealedArchive(file: File): Boolean = withContext(ioDispatcher) {
        runCatching {
            val names = BoundedZipReader.listEntryNames(file, ZipReadLimits.PACKAGE_LIMITS.maxEntries).toSet()
            ENCRYPTED_CONTENT_ENTRY in names && CONTENT_ENTRY !in names
        }.getOrDefault(false)
    }

    /**
     * Decrypts a package sealed by [savePasswordProtectedArchive] in place, giving back the plain
     * ODF package. Supports both full-package v2 archives and legacy v1 (`content.xml.enc`-only) archives.
     * Fails with [IncorrectArchivePasswordException] when [password] does not match;
     * the file is left untouched on any failure.
     */
    suspend fun restorePasswordProtectedArchive(
        file: File,
        password: String,
    ): Result<Unit> = restoreAndDeriveKeyMaterial(file, password).map { }

    /**
     * Streaming in-place decryption returning reusable [SealingKeyMaterial] so subsequent saves
     * during the session skip redundant 600,000-iteration PBKDF2 key derivations. Legacy archives
     * (`< PBKDF2_ITERATIONS`) are automatically upgraded to [PBKDF2_ITERATIONS] for future saves.
     */
    internal suspend fun restoreAndDeriveKeyMaterial(
        file: File,
        password: String,
    ): Result<SealingKeyMaterial> = withContext(ioDispatcher) {
        suspendRunCatching {
            val limits = ZipReadLimits.PACKAGE_LIMITS

            val parent = file.absoluteFile.parentFile
                ?: throw IOException("No parent directory for ${file.absolutePath}")
            parent.mkdirs()
            val temp = File(parent, ".${file.name}.${System.nanoTime()}.tmp")
            try {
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

                    val manifestEntry = rawEntries.firstOrNull { it.name == MANIFEST_ENTRY }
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
                                            OdfPackage.Entry(CONTENT_ENTRY, plainContentBytes, contentDescriptor.originalMethod),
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
                                    entry.name == MANIFEST_ENTRY -> {
                                        val cleanedManifest = manifestXml
                                            .replace(SEALED_MANIFEST_ENTRY_REGEX, "")
                                            .replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")
                                        val method = if (entry.method == ZipEntry.STORED) ZipEntry.STORED else ZipEntry.DEFLATED
                                        OdfPackage.putEntry(
                                            zip,
                                            OdfPackage.Entry(MANIFEST_ENTRY, cleanedManifest.toByteArray(Charsets.UTF_8), method),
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
    }

    /** Verifies password and decrypts `content.xml` from an encrypted ODF archive. */
    suspend fun decryptPasswordProtectedArchive(
        encryptedFile: File,
        password: String,
    ): Result<ByteArray> = withContext(ioDispatcher) {
        suspendRunCatching {
            val entries = BoundedZipReader.readFilteredEntries(
                encryptedFile,
                ZipReadLimits.PACKAGE_LIMITS,
            ) { name -> name == MANIFEST_ENTRY || name == ENCRYPTED_CONTENT_ENTRY }
            val manifestXml = entries[MANIFEST_ENTRY]?.toString(Charsets.UTF_8)
                ?: error("Missing manifest encryption metadata")
            val ciphertext = entries[ENCRYPTED_CONTENT_ENTRY]
                ?: error("Missing encrypted content stream")
            val descriptor = parseEncryptionDescriptors(manifestXml)[ENCRYPTED_CONTENT_ENTRY]
                ?: error("Missing manifest encryption metadata for $ENCRYPTED_CONTENT_ENTRY")
            val key = deriveAes256Key(password, Base64.getDecoder().decode(descriptor.saltB64), descriptor.iterationCount)
            decryptEntryBytes(ciphertext, descriptor, key)
        }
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

    private data class ParsedTransform(
        val algorithm: String,
        val inclusivePrefixes: Set<String>,
    )

    private data class ParsedReference(
        val rawUri: String,
        val digestMethodAlgorithm: String?,
        val digestValue: String,
        val transforms: List<ParsedTransform>,
    )

    private data class SignatureDocumentEvaluation(
        val summaries: List<X509CertificateSummary>,
        val allDigestsValid: Boolean,
        val cryptographicSignatureVerified: Boolean,
        val signatureValueTampered: Boolean,
        val allPayloadEntriesCovered: Boolean,
    )

    private fun evaluateDocumentSignatures(
        doc: Document,
        archiveFile: File,
        entryNames: Set<String>,
    ): SignatureDocumentEvaluation {
        val signatureElements = findElementsByLocalName(doc.documentElement, "Signature")
        if (signatureElements.isEmpty()) {
            return SignatureDocumentEvaluation(
                summaries = emptyList(),
                allDigestsValid = false,
                cryptographicSignatureVerified = false,
                signatureValueTampered = false,
                allPayloadEntriesCovered = false,
            )
        }

        val idIndex = buildElementIdIndex(doc.documentElement)
        val parsedPerSignature = signatureElements.map { sigEl ->
            val signedInfoEl = firstDirectChild(sigEl, "SignedInfo")
            val refs = signedInfoEl?.let(::parseDomReferences).orEmpty()
            Triple(sigEl, signedInfoEl, refs)
        }

        val packageUrisNeeded = parsedPerSignature.flatMap { (_, _, refs) -> refs }
            .filterNot { it.rawUri.startsWith("#") }
            .mapTo(HashSet()) { decodeUriPath(it.rawUri) }

        val referencedEntries = if (packageUrisNeeded.isEmpty()) {
            emptyMap()
        } else {
            runCatching {
                BoundedZipReader.readFilteredEntries(archiveFile, ZipReadLimits.PACKAGE_LIMITS) { name ->
                    name in packageUrisNeeded
                }
            }.getOrDefault(emptyMap())
        }

        var totalReferences = 0
        var allDigestsValid = true
        val coveredPackageEntries = HashSet<String>()

        for ((_, _, refs) in parsedPerSignature) {
            if (refs.isEmpty()) {
                allDigestsValid = false
                continue
            }
            for (ref in refs) {
                totalReferences += 1
                val digestAlgo = resolveDigestAlgorithm(ref.digestMethodAlgorithm)
                if (digestAlgo == null) {
                    allDigestsValid = false
                    continue
                }
                val targetBytes: ByteArray? = if (ref.rawUri.startsWith("#")) {
                    val fragmentId = ref.rawUri.removePrefix("#")
                    val targetEl = idIndex[fragmentId]
                    if (targetEl == null) {
                        null
                    } else {
                        val c14nTransform = ref.transforms.lastOrNull { isC14nAlgorithm(it.algorithm) }
                        XmlDsigCanonicalizer.canonicalize(
                            element = targetEl,
                            algorithmUri = c14nTransform?.algorithm ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
                            inclusivePrefixes = c14nTransform?.inclusivePrefixes ?: emptySet(),
                        )
                    }
                } else {
                    val decodedPath = decodeUriPath(ref.rawUri)
                    referencedEntries[decodedPath]?.also {
                        // Track verified entry after digest check below
                    }
                }
                if (targetBytes == null) {
                    allDigestsValid = false
                    continue
                }
                val actualDigest = Base64.getEncoder().encodeToString(digest(targetBytes, digestAlgo))
                if (actualDigest != ref.digestValue) {
                    allDigestsValid = false
                } else if (!ref.rawUri.startsWith("#")) {
                    coveredPackageEntries += decodeUriPath(ref.rawUri)
                }
            }
        }
        if (totalReferences == 0) allDigestsValid = false

        val factory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull()
        val iso = DateTimeFormatter.ISO_INSTANT
        val anchors = runCatching { trustAnchorsProvider() }.getOrDefault(emptySet())

        val x509Summaries = mutableListOf<X509CertificateSummary>()
        val fallbackSummaries = mutableListOf<X509CertificateSummary>()
        var allCryptoVerified = true
        var anyCryptoTampered = false

        parsedPerSignature.forEach { (sigEl, signedInfoEl, _) ->
            val certElements = findElementsByLocalName(sigEl, "X509Certificate")
            val certs = if (factory != null) {
                certElements.mapNotNull { el ->
                    runCatching {
                        val der = Base64.getMimeDecoder().decode(el.textContent.trim())
                        factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
                    }.getOrNull()
                }
            } else {
                emptyList()
            }

            if (certs.isEmpty()) {
                fallbackSummaries += parseLibreSummaries(sigEl)
                allCryptoVerified = false
                return@forEach
            }

            val leaf = certs.first()
            val chainTrusted = verifyCertificateChain(certs, anchors)

            val sigValueEl = firstDirectChild(sigEl, "SignatureValue")
            val sigValueRaw = sigValueEl?.textContent?.trim()
            val sigMethodEl = signedInfoEl?.let { firstDirectChild(it, "SignatureMethod") }
            val sigMethodAlg = sigMethodEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val c14nEl = signedInfoEl?.let { firstDirectChild(it, "CanonicalizationMethod") }
            val c14nAlg = c14nEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val c14nPrefixes = c14nEl?.let(::extractInclusivePrefixes).orEmpty()

            val cryptoVerified = if (signedInfoEl != null && !sigValueRaw.isNullOrEmpty()) {
                val c14nBytes = XmlDsigCanonicalizer.canonicalize(
                    element = signedInfoEl,
                    algorithmUri = c14nAlg ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
                    inclusivePrefixes = c14nPrefixes,
                )
                // Only the SignedInfo element whose references were digest-checked above may carry the
                // signature. (Verifying some other SignedInfo text found in the file, e.g. one hidden in
                // a comment, would let a re-pointed SignedInfo pass as signed.)
                val verified = verifyCryptographicSignature(leaf, c14nBytes, sigValueRaw, sigMethodAlg)
                val xadesCertOk = verifyXadesSigningCertificate(sigEl, leaf)
                if (!verified || !xadesCertOk) anyCryptoTampered = true
                verified && xadesCertOk
            } else {
                false
            }
            if (!cryptoVerified) allCryptoVerified = false

            val fingerprint = sha256(leaf.encoded).joinToString(":") { "%02X".format(it) }
            x509Summaries += X509CertificateSummary(
                subjectDn = leaf.subjectX500Principal.name,
                issuerDn = leaf.issuerX500Principal.name,
                serialHex = leaf.serialNumber.toString(16).uppercase(),
                validFromIso = iso.format(leaf.notBefore.toInstant().atOffset(ZoneOffset.UTC)),
                validUntilIso = iso.format(leaf.notAfter.toInstant().atOffset(ZoneOffset.UTC)),
                sha256Fingerprint = fingerprint,
                isTrusted = chainTrusted && cryptoVerified,
            )
        }

        val summaries = if (x509Summaries.isNotEmpty()) x509Summaries else fallbackSummaries
        val requiredPayloadEntries = entryNames.filter { isRequiredSignedEntry(it) }
        val allPayloadCovered = requiredPayloadEntries.all { it in coveredPackageEntries }

        return SignatureDocumentEvaluation(
            summaries = summaries,
            allDigestsValid = allDigestsValid,
            cryptographicSignatureVerified = x509Summaries.isNotEmpty() && allCryptoVerified,
            signatureValueTampered = anyCryptoTampered,
            allPayloadEntriesCovered = allPayloadCovered,
        )
    }

    private fun parseDomReferences(signedInfoEl: Element): List<ParsedReference> {
        val result = ArrayList<ParsedReference>()
        val children = signedInfoEl.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) != "Reference") continue
            val uri = child.getAttribute("URI").trim()
            if (uri.isEmpty()) continue
            val digestMethodEl = firstDirectChild(child, "DigestMethod")
            val digestValueEl = firstDirectChild(child, "DigestValue")
            val digestValue = digestValueEl?.textContent?.replace(Regex("\\s+"), "").orEmpty()
            if (digestValue.isEmpty()) continue
            val digestMethodAlg = digestMethodEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val transformsEl = firstDirectChild(child, "Transforms")
            val transforms = if (transformsEl != null) {
                directChildren(transformsEl, "Transform").mapNotNull { tEl ->
                    val alg = tEl.getAttribute("Algorithm").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    ParsedTransform(algorithm = alg, inclusivePrefixes = extractInclusivePrefixes(tEl))
                }
            } else {
                emptyList()
            }
            result += ParsedReference(
                rawUri = uri,
                digestMethodAlgorithm = digestMethodAlg,
                digestValue = digestValue,
                transforms = transforms,
            )
        }
        return result
    }

    /**
     * Verifies XAdES `SigningCertificate` / `SigningCertificateV2` `<CertDigest>` binding against
     * [leafCert] when present in `<Signature>`. Returns `true` when no XAdES cert binding exists.
     */
    private fun verifyXadesSigningCertificate(sigEl: Element, leafCert: X509Certificate): Boolean {
        val containers = findElementsByLocalName(sigEl, "SigningCertificate") +
            findElementsByLocalName(sigEl, "SigningCertificateV2")
        if (containers.isEmpty()) return true
        val certDigests = containers.flatMap { findElementsByLocalName(it, "CertDigest") }
        if (certDigests.isEmpty()) return true
        val leafDer = leafCert.encoded
        return certDigests.any { certDigestEl ->
            val algUri = firstDirectChild(certDigestEl, "DigestMethod")?.getAttribute("Algorithm")?.trim()
            val expectedB64 = firstDirectChild(certDigestEl, "DigestValue")
                ?.textContent?.replace(Regex("\\s+"), "").orEmpty()
            val jcaAlg = resolveDigestAlgorithm(algUri) ?: return@any false
            if (expectedB64.isEmpty()) return@any false
            val actualB64 = Base64.getEncoder().encodeToString(digest(leafDer, jcaAlg))
            actualB64 == expectedB64
        }
    }

    /**
     * Parses local `<libre:X509Summary>` elements for display metadata only.
     * Intentionally ignores any document-supplied `trusted="..."` attribute: trust can NEVER be
     * asserted by untrusted XML inside the document itself.
     */
    private fun parseLibreSummaries(sigEl: Element): List<X509CertificateSummary> =
        findElementsByLocalName(sigEl, "X509Summary").map { el ->
            X509CertificateSummary(
                subjectDn = el.getAttribute("subject"),
                issuerDn = el.getAttribute("issuer"),
                serialHex = el.getAttribute("serial"),
                validFromIso = el.getAttribute("validFrom"),
                validUntilIso = el.getAttribute("validUntil"),
                sha256Fingerprint = el.getAttribute("sha256"),
                isTrusted = false,
            )
        }

    private fun extractInclusivePrefixes(el: Element): Set<String> {
        val nsEl = firstDirectChild(el, "InclusiveNamespaces") ?: return emptySet()
        val list = nsEl.getAttribute("PrefixList").trim()
        if (list.isEmpty()) return emptySet()
        return list.split(Regex("\\s+")).mapNotNull { token ->
            when {
                token == "#default" -> ""
                token.isNotEmpty() -> token
                else -> null
            }
        }.toSet()
    }

    private fun buildElementIdIndex(root: Element?): Map<String, Element> {
        if (root == null) return emptyMap()
        val map = HashMap<String, Element>()
        fun walk(el: Element) {
            val id = el.getAttribute("Id").ifEmpty {
                el.getAttribute("ID").ifEmpty { el.getAttribute("id") }
            }
            if (id.isNotEmpty()) map.putIfAbsent(id, el)
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) walk(child as Element)
            }
        }
        walk(root)
        return map
    }

    private fun findElementsByLocalName(root: Element?, targetLocalName: String): List<Element> {
        if (root == null) return emptyList()
        val out = ArrayList<Element>()
        fun walk(el: Element) {
            if (localNameOf(el) == targetLocalName) out += el
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) walk(child as Element)
            }
        }
        walk(root)
        return out
    }

    private fun directChildren(parent: Element, targetLocalName: String): List<Element> {
        val out = ArrayList<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == targetLocalName) out += child
        }
        return out
    }

    private fun firstDirectChild(parent: Element, targetLocalName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == targetLocalName) return child
        }
        return null
    }

    private fun localNameOf(el: Element): String =
        el.localName ?: el.nodeName.substringAfter(':')

    private fun isC14nAlgorithm(algorithmUri: String): Boolean =
        algorithmUri.contains("c14n", ignoreCase = true)

    private fun verifyCertificateChain(
        certs: List<X509Certificate>,
        anchors: Set<TrustAnchor>,
    ): Boolean {
        if (certs.isEmpty() || anchors.isEmpty()) return false
        return runCatching {
            certs.forEach { it.checkValidity() }
            val factory = CertificateFactory.getInstance("X.509")
            val certPath = factory.generateCertPath(certs)
            val params = PKIXParameters(anchors).apply {
                isRevocationEnabled = false
            }
            CertPathValidator.getInstance("PKIX").validate(certPath, params)
            true
        }.getOrDefault(false)
    }

    private fun verifyCryptographicSignature(
        leafCert: X509Certificate,
        signedInfoBytes: ByteArray,
        signatureValueB64: String,
        signatureMethodAlgorithm: String?,
    ): Boolean {
        val jcaAlgorithm = resolveSignatureAlgorithm(signatureMethodAlgorithm, leafCert.publicKey.algorithm)
            ?: return false
        return runCatching {
            val sigBytes = Base64.getMimeDecoder().decode(signatureValueB64)
            val verifier = Signature.getInstance(jcaAlgorithm)
            verifier.initVerify(leafCert.publicKey)
            verifier.update(signedInfoBytes)
            verifier.verify(sigBytes)
        }.getOrDefault(false)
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

    private fun sha256(bytes: ByteArray): ByteArray = digest(bytes, "SHA-256")

    private fun digest(bytes: ByteArray, algorithm: String): ByteArray =
        MessageDigest.getInstance(algorithm).digest(bytes)

    /** Percent-decodes RFC 3986 UTF-8 URI paths without corrupting literal `+` characters. */
    private fun decodeUriPath(uri: String): String {
        val stripped = uri.removePrefix("./").removePrefix("/")
        if ('%' !in stripped) return stripped
        val out = ByteArrayOutputStream(stripped.length)
        var i = 0
        while (i < stripped.length) {
            if (stripped[i] == '%' && i + 2 < stripped.length) {
                val hi = Character.digit(stripped[i + 1], 16)
                val lo = Character.digit(stripped[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val chBytes = stripped[i].toString().toByteArray(Charsets.UTF_8)
            out.write(chBytes)
            i += 1
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun encodeUriPath(path: String): String {
        val sb = StringBuilder(path.length)
        for (ch in path) {
            if (ch == ' ' || ch == '#' || ch == '%' || ch == '?' || ch.code > 0x7E) {
                for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                    sb.append("%%%02X".format(b.toInt() and 0xFF))
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun isSealablePayloadEntry(name: String): Boolean =
        name != OdfPackage.MIMETYPE_ENTRY && !name.startsWith("META-INF/")

    private fun isRequiredSignedEntry(name: String): Boolean =
        name != OdfPackage.MIMETYPE_ENTRY && !name.startsWith("META-INF/")

    private fun isMacroSourcePath(path: String): Boolean {
        if (!path.startsWith("Basic/", ignoreCase = true) &&
            !path.startsWith("Scripts/Basic/", ignoreCase = true)
        ) {
            return false
        }
        if (!path.endsWith(".xml", ignoreCase = true) && !path.endsWith(".xba", ignoreCase = true)) {
            return false
        }
        val module = path.substringAfterLast('/').substringBeforeLast('.')
        return !module.equals("script-lc", ignoreCase = true) &&
            !module.equals("dialog-lc", ignoreCase = true) &&
            !module.equals("script-lb", ignoreCase = true)
    }

    private fun resolveDigestAlgorithm(algorithmUri: String?): String? = when {
        algorithmUri.isNullOrBlank() -> "SHA-256"
        algorithmUri.endsWith("#sha256", ignoreCase = true) -> "SHA-256"
        algorithmUri.endsWith("#sha384", ignoreCase = true) -> "SHA-384"
        algorithmUri.endsWith("#sha512", ignoreCase = true) -> "SHA-512"
        algorithmUri.endsWith("#sha1", ignoreCase = true) -> "SHA-1"
        else -> null
    }

    private fun resolveSignatureAlgorithm(algorithmUri: String?, keyAlgorithm: String): String? = when {
        algorithmUri == null -> when (keyAlgorithm.uppercase()) {
            "RSA" -> "SHA256withRSA"
            "EC" -> "SHA256withECDSA"
            else -> null
        }
        algorithmUri.endsWith("#rsa-sha256", ignoreCase = true) -> "SHA256withRSA"
        algorithmUri.endsWith("#rsa-sha384", ignoreCase = true) -> "SHA384withRSA"
        algorithmUri.endsWith("#rsa-sha512", ignoreCase = true) -> "SHA512withRSA"
        algorithmUri.endsWith("#ecdsa-sha256", ignoreCase = true) -> "SHA256withECDSA"
        algorithmUri.endsWith("#ecdsa-sha384", ignoreCase = true) -> "SHA384withECDSA"
        algorithmUri.endsWith("#ecdsa-sha512", ignoreCase = true) -> "SHA512withECDSA"
        else -> null
    }

    private fun trimLeadingXmlPrologWhitespace(bytes: ByteArray): ByteArray {
        var start = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < bytes.size) {
            val b = bytes[start].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) {
                start += 1
            } else {
                break
            }
        }
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }

    private fun xmlAttr(attrs: String, name: String): String? =
        Regex("""(?:^|\s)${Regex.escape(name)}="([^"]*)"""").find(attrs)?.groupValues?.get(1)

    companion object {
        const val MANIFEST_ENTRY = "META-INF/manifest.xml"
        const val SIGNATURES_ENTRY = "META-INF/documentsignatures.xml"
        const val CONTENT_ENTRY = "content.xml"
        const val ENCRYPTED_ENTRY_SUFFIX = ".enc"
        const val ENCRYPTED_CONTENT_ENTRY = "content.xml.enc"

        /** OWASP 2023 recommended PBKDF2-HMAC-SHA256 iteration baseline. */
        const val PBKDF2_ITERATIONS = 600_000
        private const val LEGACY_PBKDF2_ITERATIONS = 10_000
        private const val MIN_PBKDF2_ITERATIONS = 10_000
        private const val MAX_PBKDF2_ITERATIONS = 2_000_000

        /** Iterations one archive may spend across all of its distinct (salt, count) keys. */
        internal const val MAX_TOTAL_PBKDF2_ITERATIONS = MAX_PBKDF2_ITERATIONS.toLong()

        private val STARBASIC_PROC_REGEX =
            Regex("""(?im)^\s*(?:(?:Public|Private|Static|Global)\s+)*(?:Sub|Function)\s+([A-Za-z_][A-Za-z0-9_]*)\b""")
        private val SEALED_MANIFEST_ENTRY_REGEX =
            Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*libre:sealed="true"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")
        private val LEGACY_ENCRYPTION_ENTRY_REGEX =
            Regex("""[ \t]*<manifest:file-entry\b(?:[^>"']|"[^"]*")*manifest:full-path="content\.xml\.enc"(?:[^>"']|"[^"]*")*(?<!/)>[\s\S]*?</manifest:file-entry>\s*""")

        private fun loadSystemTrustAnchors(): Set<TrustAnchor> = runCatching {
            val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            tmf.init(null as KeyStore?)
            tmf.trustManagers
                .filterIsInstance<X509TrustManager>()
                .flatMap { it.acceptedIssuers.toList() }
                .mapTo(HashSet()) { TrustAnchor(it, null) }
        }.getOrDefault(emptySet())
    }
}

/** The password given for a sealed document does not decrypt it. */
class IncorrectArchivePasswordException(cause: Throwable? = null) : Exception("Incorrect document password", cause)
