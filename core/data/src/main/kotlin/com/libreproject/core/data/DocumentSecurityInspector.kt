package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.StarBasicMacroEntry
import com.libreproject.core.model.X509CertificateSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
 * Inspects and updates OpenDocument security layers:
 * 1. ODF `META-INF/documentsignatures.xml` X.509 digital signature verification & signing (`xmlsecurity`)
 * 2. Full-package password-based AES-256-GCM ODF encryption (`META-INF/manifest.xml` encryption metadata)
 * 3. StarBasic macro discovery (`Basic/<Lib>/<Mod>.xml`) for explicit user-approval sandboxing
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
        val signaturesXml = metaEntries[SIGNATURES_ENTRY]?.toString(Charsets.UTF_8).orEmpty()

        val isEncrypted = manifestXml.contains("encryption-data", ignoreCase = true) ||
            ENCRYPTED_CONTENT_ENTRY in entryNames
        val hasModifyPw = manifestXml.contains("modify-password", ignoreCase = true)

        if (signaturesXml.isBlank()) {
            return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.NONE,
                signatures = emptyList(),
            )
        }

        val references = parseSignatureReferences(signaturesXml)
        val referencedUris = references.mapTo(HashSet()) { it.uri }
        val referencedEntries = if (referencedUris.isEmpty()) {
            emptyMap()
        } else {
            runCatching {
                BoundedZipReader.readFilteredEntries(file, ZipReadLimits.PACKAGE_LIMITS) { name ->
                    name in referencedUris
                }
            }.getOrDefault(emptyMap())
        }

        val allDigestsValid = references.isNotEmpty() && references.all { ref ->
            val targetBytes = referencedEntries[ref.uri] ?: return@all false
            val digestAlgo = resolveDigestAlgorithm(ref.digestMethodAlgorithm) ?: return@all false
            val actualDigest = Base64.getEncoder().encodeToString(digest(targetBytes, digestAlgo))
            actualDigest == ref.digestValue
        }

        val x509Eval = evaluateX509Signatures(signaturesXml)
        val allCerts = if (x509Eval.summaries.isNotEmpty()) {
            x509Eval.summaries
        } else {
            parseXmlDsigSummaries(signaturesXml)
        }

        val signatureState = when {
            allCerts.isEmpty() -> SignatureState.INVALID
            !allDigestsValid -> SignatureState.INVALID
            x509Eval.signatureValueTampered -> SignatureState.INVALID
            allCerts.any { !it.isTrusted } || !x509Eval.cryptographicSignatureVerified -> SignatureState.UNTRUSTED_CERT
            else -> SignatureState.VALID
        }

        DocumentSecurityState(
            isPasswordEncrypted = isEncrypted,
            hasModifyPassword = hasModifyPw,
            signatureState = signatureState,
            signatures = allCerts,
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
        val procRegex = Regex("""(?im)^\s*(?:Sub|Function)\s+([A-Za-z_][A-Za-z0-9_]*)\b""")

        for ((path, bytes) in macroEntries) {
            val segments = path.removePrefix("Scripts/").split('/')
            val library = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "Standard"
            val module = segments.last().substringBeforeLast('.').ifBlank { "Module1" }
            val rawSource = bytes.toString(Charsets.UTF_8)
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&")
            val stripped = rawSource.replace(Regex("<[^>]+>"), "").trim()
            val names = procRegex.findAll(stripped).map { it.groupValues[1] }.distinct().toList()
            val macroNames = names.ifEmpty { listOf("Main") }
            val preview = stripped.lines().take(10).joinToString("\n").ifBlank { "Sub Main\nEnd Sub" }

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

    /**
     * Embeds an ODF `META-INF/documentsignatures.xml` local self-issued integrity record computing
     * a real SHA-256 digest of `content.xml` and certificate fingerprint.
     *
     * Because this local summary is not backed by a CA-verified X.509 certificate chain,
     * [inspectSecurity] classifies it as [SignatureState.UNTRUSTED_CERT] (tamper-evident, not CA-trusted).
     */
    suspend fun signDocumentArchive(
        workingFilePath: String,
        signerCommonName: String,
        issuerName: String = "CN=LibreProject Android Local CA",
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        runCatching {
            val file = File(workingFilePath)
            require(file.exists()) { "Document working copy not found" }
            val cleanSigner = signerCommonName.trim().ifEmpty { "LibreProject Signer" }
            val entries = OdfPackage.readEntries(file)
            val targetEntry = entries.firstOrNull { it.name == CONTENT_ENTRY }
                ?: entries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }
            val targetUri = targetEntry?.name ?: CONTENT_ENTRY
            val contentBytes = targetEntry?.bytes ?: file.readBytes()
            val digestB64 = Base64.getEncoder().encodeToString(sha256(contentBytes))

            val now = Instant.now()
            val until = now.plus(365L, ChronoUnit.DAYS)
            val iso = DateTimeFormatter.ISO_INSTANT
            val serialHex = ByteArray(8).also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02X".format(it) }
            val fingerprint = sha256("CN=$cleanSigner|$serialHex|$digestB64".toByteArray(Charsets.UTF_8))
                .joinToString(":") { "%02X".format(it) }

            val signatureXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"
                    xmlns:ds="http://www.w3.org/2000/09/xmldsig#"
                    xmlns:libre="urn:libreproject:xmlsecurity:1.0">
                  <ds:Signature Id="ID_$serialHex">
                    <ds:SignedInfo>
                      <ds:Reference URI="${escapeXml(targetUri)}">
                        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                        <ds:DigestValue>$digestB64</ds:DigestValue>
                      </ds:Reference>
                    </ds:SignedInfo>
                    <ds:KeyInfo>
                      <libre:X509Summary subject="CN=${escapeXml(cleanSigner)}" issuer="${escapeXml(issuerName)}"
                          serial="$serialHex" validFrom="${iso.format(now)}" validUntil="${iso.format(until)}"
                          sha256="$fingerprint"/>
                    </ds:KeyInfo>
                  </ds:Signature>
                </document-signatures>
            """.trimIndent()

            val signatureEntry = OdfPackage.Entry(SIGNATURES_ENTRY, signatureXml.toByteArray(Charsets.UTF_8))
            val signed = if (entries.any { it.name == SIGNATURES_ENTRY }) {
                entries.map { if (it.name == SIGNATURES_ENTRY) signatureEntry else it }
            } else {
                entries + signatureEntry
            }
            writeEntriesAtomically(file, signed)
            inspectSecurity(workingFilePath)
        }
    }

    /**
     * Encrypts ALL non-metadata payload entries (`content.xml`, `styles.xml`, `meta.xml`,
     * `settings.xml`, `Thumbnails/`, `Pictures/`, `Basic/`, etc.) with a single PBKDF2-HMAC-SHA256
     * key derivation ([PBKDF2_ITERATIONS]) and unique per-entry AES-256-GCM random IVs + entry-path AAD.
     *
     * The package keeps its ODF shape: `mimetype` stays the first, STORED entry, `META-INF/` stays
     * readable for manifest/encryption discovery, and the original manifest is preserved with appended
     * encryption descriptors so [restorePasswordProtectedArchive] restores the exact original package.
     * A package that is already sealed (no plain `content.xml`) is left as it is.
     */
    suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        password: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            require(password.isNotEmpty()) { "Encryption password must not be empty" }
            require(sourceFile.exists()) { "Source document not found" }

            val entries = OdfPackage.readEntries(sourceFile)
            val plainContent = entries.firstOrNull { it.name == CONTENT_ENTRY }?.bytes
            if (plainContent == null) {
                require(entries.any { it.name == ENCRYPTED_CONTENT_ENTRY }) {
                    "Only OpenDocument files can be password-protected"
                }
                if (sourceFile.canonicalPath != targetFile.canonicalPath) {
                    sourceFile.copyTo(targetFile, overwrite = true)
                }
                return@runCatching
            }

            val random = SecureRandom()
            val salt = ByteArray(16).also(random::nextBytes)
            val saltB64 = Base64.getEncoder().encodeToString(salt)
            val key = deriveAes256Key(password, salt, PBKDF2_ITERATIONS)

            val manifestAdditions = StringBuilder()
            val sealedEntries = ArrayList<OdfPackage.Entry>(entries.size + 1)

            for (entry in entries) {
                if (!isSealablePayloadEntry(entry.name)) {
                    sealedEntries += entry
                    continue
                }
                val iv = ByteArray(12).also(random::nextBytes)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(entry.name.toByteArray(Charsets.UTF_8))
                val ciphertext = cipher.doFinal(entry.bytes)

                val encName = "${entry.name}$ENCRYPTED_ENTRY_SUFFIX"
                val ivB64 = Base64.getEncoder().encodeToString(iv)
                val origMethod = if (entry.method == ZipEntry.STORED) "STORED" else "DEFLATED"
                manifestAdditions.append(
                    """ <manifest:file-entry xmlns:libre="urn:libreproject:encryption:1.0" manifest:full-path="${escapeXml(encName)}" manifest:media-type="${escapeXml(OdfPackage.mediaTypeFor(entry.name))}" libre:sealed="true" libre:orig-method="$origMethod">""",
                ).append('\n')
                manifestAdditions.append(
                    """  <manifest:encryption-data manifest:checksum-type="SHA-256" libre:aad="full-path">""",
                ).append('\n')
                manifestAdditions.append(
                    """   <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>""",
                ).append('\n')
                manifestAdditions.append(
                    """   <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="$PBKDF2_ITERATIONS" manifest:salt="$saltB64"/>""",
                ).append('\n')
                manifestAdditions.append("""  </manifest:encryption-data>""").append('\n')
                manifestAdditions.append(""" </manifest:file-entry>""").append('\n')

                sealedEntries += OdfPackage.Entry(encName, ciphertext, ZipEntry.STORED)
            }

            val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }
                ?.bytes?.toString(Charsets.US_ASCII)?.trim().orEmpty()
            val baseManifest = entries.firstOrNull { it.name == MANIFEST_ENTRY }?.bytes?.toString(Charsets.UTF_8)
                ?.replace(SEALED_MANIFEST_ENTRY_REGEX, "")
                ?.replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")
                ?: OdfPackage.buildManifest(mimeType, entries.map { it.name })
            val closing = baseManifest.lastIndexOf("</manifest:manifest>")
            require(closing >= 0) { "META-INF/manifest.xml has no closing manifest element" }
            val manifestXml = baseManifest.substring(0, closing) + manifestAdditions + baseManifest.substring(closing)
            val manifestBytes = manifestXml.toByteArray(Charsets.UTF_8)

            val finalEntries = if (sealedEntries.any { it.name == MANIFEST_ENTRY }) {
                sealedEntries.map { entry ->
                    if (entry.name == MANIFEST_ENTRY) {
                        OdfPackage.Entry(MANIFEST_ENTRY, manifestBytes, entry.method)
                    } else {
                        entry
                    }
                }
            } else {
                sealedEntries + OdfPackage.Entry(MANIFEST_ENTRY, manifestBytes)
            }
            writeEntriesAtomically(targetFile, finalEntries)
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
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val entries = OdfPackage.readEntries(file)
            val manifestEntry = entries.firstOrNull { it.name == MANIFEST_ENTRY }
                ?: error("Missing manifest encryption metadata")
            val manifestXml = manifestEntry.bytes.toString(Charsets.UTF_8)
            val descriptors = parseEncryptionDescriptors(manifestXml)
            val contentDescriptor = descriptors[ENCRYPTED_CONTENT_ENTRY]
                ?: error("Missing manifest encryption metadata for $ENCRYPTED_CONTENT_ENTRY")

            val keyCache = HashMap<Pair<String, Int>, SecretKeySpec>()
            fun resolveKey(desc: EncryptedEntryDescriptor): SecretKeySpec =
                keyCache.getOrPut(desc.saltB64 to desc.iterationCount) {
                    deriveAes256Key(password, Base64.getDecoder().decode(desc.saltB64), desc.iterationCount)
                }

            // Always verify password against content.xml.enc first before mutating anything.
            val encContentBytes = entries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }?.bytes
                ?: error("Missing encrypted content stream")
            decryptEntryBytes(encContentBytes, contentDescriptor, resolveKey(contentDescriptor))

            val restored = entries.map { entry ->
                val descriptor = descriptors[entry.name]
                when {
                    descriptor != null -> {
                        val plainBytes = decryptEntryBytes(entry.bytes, descriptor, resolveKey(descriptor))
                        val restoredName = entry.name.removeSuffix(ENCRYPTED_ENTRY_SUFFIX)
                        val restoredMethod = if (descriptor.originalMethod == ZipEntry.STORED) {
                            ZipEntry.STORED
                        } else {
                            ZipEntry.DEFLATED
                        }
                        OdfPackage.Entry(restoredName, plainBytes, restoredMethod)
                    }
                    entry.name == MANIFEST_ENTRY -> {
                        val cleanedManifest = manifestXml
                            .replace(SEALED_MANIFEST_ENTRY_REGEX, "")
                            .replace(LEGACY_ENCRYPTION_ENTRY_REGEX, "")
                        OdfPackage.Entry(MANIFEST_ENTRY, cleanedManifest.toByteArray(Charsets.UTF_8), entry.method)
                    }
                    else -> entry
                }
            }
            writeEntriesAtomically(file, restored)
        }
    }

    /** Verifies password and decrypts `content.xml` from an encrypted ODF archive. */
    suspend fun decryptPasswordProtectedArchive(
        encryptedFile: File,
        password: String,
    ): Result<ByteArray> = withContext(ioDispatcher) {
        runCatching {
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
            val encPath = xmlAttr(headerAttrs, "manifest:full-path")?.let(::unescapeXml) ?: continue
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

    private data class XmlReference(
        val uri: String,
        val digestMethodAlgorithm: String?,
        val digestValue: String,
    )

    private fun parseSignatureReferences(signaturesXml: String): List<XmlReference> {
        val refRegex = Regex("""<ds:Reference\b([^>]*)>([\s\S]*?)</ds:Reference>""")
        val digestMethodRegex = Regex("""<ds:DigestMethod\b[^>]*Algorithm="([^"]+)"""")
        val digestValueRegex = Regex("""<ds:DigestValue>([^<]+)</ds:DigestValue>""")
        return refRegex.findAll(signaturesXml).mapNotNull { match ->
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]
            val uri = xmlAttr(attrs, "URI")?.let(::unescapeXml)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val digestValue = digestValueRegex.find(body)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val algorithm = digestMethodRegex.find(body)?.groupValues?.get(1)?.trim()
            XmlReference(uri = uri, digestMethodAlgorithm = algorithm, digestValue = digestValue)
        }.toList()
    }

    private data class X509Evaluation(
        val summaries: List<X509CertificateSummary>,
        val cryptographicSignatureVerified: Boolean,
        val signatureValueTampered: Boolean,
    )

    private fun evaluateX509Signatures(signaturesXml: String): X509Evaluation {
        val factory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull()
            ?: return X509Evaluation(emptyList(), cryptographicSignatureVerified = false, signatureValueTampered = false)
        val sigBlocks = Regex("""<ds:Signature\b[^>]*>([\s\S]*?)</ds:Signature>""").findAll(signaturesXml).toList()
        val blocksToInspect = if (sigBlocks.isNotEmpty()) sigBlocks.map { it.groupValues[1] } else listOf(signaturesXml)

        val certRegex = Regex("""<ds:X509Certificate>([^<]+)</ds:X509Certificate>""")
        val signedInfoRegex = Regex("""(<ds:SignedInfo\b[^>]*>[\s\S]*?</ds:SignedInfo>)""")
        val sigMethodRegex = Regex("""<ds:SignatureMethod\b[^>]*Algorithm="([^"]+)"""")
        val sigValueRegex = Regex("""<ds:SignatureValue\b[^>]*>([^<]+)</ds:SignatureValue>""")
        val iso = DateTimeFormatter.ISO_INSTANT
        val anchors = runCatching { trustAnchorsProvider() }.getOrDefault(emptySet())

        val summaries = mutableListOf<X509CertificateSummary>()
        var allCryptoVerified = true
        var anyCryptoTampered = false

        for (block in blocksToInspect) {
            val certs = certRegex.findAll(block).mapNotNull { match ->
                runCatching {
                    val der = Base64.getMimeDecoder().decode(match.groupValues[1].trim())
                    factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
                }.getOrNull()
            }.toList()
            if (certs.isEmpty()) continue

            val leaf = certs.first()
            val chainTrusted = verifyCertificateChain(certs, anchors)

            val signedInfoXml = signedInfoRegex.find(block)?.groupValues?.get(1)
            val sigValueRaw = sigValueRegex.find(block)?.groupValues?.get(1)?.trim()
            val sigMethodAlg = sigMethodRegex.find(block)?.groupValues?.get(1)?.trim()

            val cryptoVerified = if (signedInfoXml != null && !sigValueRaw.isNullOrEmpty()) {
                val ok = verifyCryptographicSignature(leaf, signedInfoXml, sigValueRaw, sigMethodAlg)
                if (!ok) anyCryptoTampered = true
                ok
            } else {
                false
            }
            if (!cryptoVerified) allCryptoVerified = false

            val fingerprint = sha256(leaf.encoded).joinToString(":") { "%02X".format(it) }
            summaries += X509CertificateSummary(
                subjectDn = leaf.subjectX500Principal.name,
                issuerDn = leaf.issuerX500Principal.name,
                serialHex = leaf.serialNumber.toString(16).uppercase(),
                validFromIso = iso.format(leaf.notBefore.toInstant().atOffset(ZoneOffset.UTC)),
                validUntilIso = iso.format(leaf.notAfter.toInstant().atOffset(ZoneOffset.UTC)),
                sha256Fingerprint = fingerprint,
                isTrusted = chainTrusted && cryptoVerified,
            )
        }

        return X509Evaluation(
            summaries = summaries,
            cryptographicSignatureVerified = summaries.isNotEmpty() && allCryptoVerified,
            signatureValueTampered = anyCryptoTampered,
        )
    }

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
        signedInfoXml: String,
        signatureValueB64: String,
        signatureMethodAlgorithm: String?,
    ): Boolean {
        val jcaAlgorithm = resolveSignatureAlgorithm(signatureMethodAlgorithm, leafCert.publicKey.algorithm)
            ?: return false
        return runCatching {
            val sigBytes = Base64.getMimeDecoder().decode(signatureValueB64)
            val verifier = Signature.getInstance(jcaAlgorithm)
            verifier.initVerify(leafCert.publicKey)
            verifier.update(signedInfoXml.toByteArray(Charsets.UTF_8))
            verifier.verify(sigBytes)
        }.getOrDefault(false)
    }

    /**
     * Parses local `<libre:X509Summary>` elements for display metadata only.
     * Intentionally ignores any document-supplied `trusted="..."` attribute: trust can NEVER be
     * asserted by untrusted XML inside the document itself.
     */
    private fun parseXmlDsigSummaries(signaturesXml: String): List<X509CertificateSummary> {
        val tagRegex = Regex("""<libre:X509Summary\s+([^>]+)/?>""")
        return tagRegex.findAll(signaturesXml).map { match ->
            val attrs = match.groupValues[1]
            X509CertificateSummary(
                subjectDn = xmlAttr(attrs, "subject").orEmpty(),
                issuerDn = xmlAttr(attrs, "issuer").orEmpty(),
                serialHex = xmlAttr(attrs, "serial").orEmpty(),
                validFromIso = xmlAttr(attrs, "validFrom").orEmpty(),
                validUntilIso = xmlAttr(attrs, "validUntil").orEmpty(),
                sha256Fingerprint = xmlAttr(attrs, "sha256").orEmpty(),
                isTrusted = false,
            )
        }.toList()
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

    /** Writes [entries] to a sibling temp file and moves it over [targetFile], so a failure never leaves half a package. */
    private fun writeEntriesAtomically(targetFile: File, entries: List<OdfPackage.Entry>) {
        val tmp = File(targetFile.absoluteFile.parentFile, "${targetFile.name}.tmp_${System.nanoTime()}")
        try {
            OdfPackage.writeEntries(tmp, entries)
            try {
                Files.move(tmp.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            tmp.delete()
        }
    }

    private fun isSealablePayloadEntry(name: String): Boolean =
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

    private fun xmlAttr(attrs: String, name: String): String? =
        Regex("""(?:^|\s)${Regex.escape(name)}="([^"]*)"""").find(attrs)?.groupValues?.get(1)

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescapeXml(raw: String): String =
        raw.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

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
