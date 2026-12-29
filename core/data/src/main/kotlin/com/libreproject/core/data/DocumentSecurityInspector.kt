package com.libreproject.core.data

import com.libreproject.core.common.AtomicFiles
import com.libreproject.core.common.BoundedInputStream
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.IoDispatcher
import com.libreproject.core.common.OdfFormats
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.common.suspendRunCatching
import com.libreproject.core.model.DocumentSecurityState
import com.libreproject.core.model.SignatureState
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Inspects and updates OpenDocument security layers:
 * 1. ODF `META-INF/documentsignatures.xml` X.509 XMLDSig / XAdES verification (with Inclusive/Exclusive C14N,
 *    same-document `#id` references, XAdES certificate binding, KeyUsage/EKU validation, and package coverage)
 *    & real PKCS#12 / Android KeyChain X.509 signing + honest local integrity digest recording.
 * 2. Streaming OASIS ODF 1.2 standard encryption (AES-256-CBC + PBKDF2 + sha256-1k) with legacy
 *    `.enc` (AES-256-GCM) backward-compatible decryption.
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

    /** Derives a fresh salted OASIS ODF 1.2 AES-256 [SealingKeyMaterial] off the main thread. */
    internal suspend fun deriveSealingKeyMaterial(password: String): SealingKeyMaterial = withContext(ioDispatcher) {
        OdfArchiveSealer.deriveKeyMaterial(password)
    }

    suspend fun inspectSecurity(
        workingFilePath: String,
        overrideEncrypted: Boolean? = null,
        overrideHasUnencryptedEntries: Boolean? = null,
    ): DocumentSecurityState = withContext(ioDispatcher) {
        val file = File(workingFilePath)
        if (!file.exists()) return@withContext DocumentSecurityState()

        val entryNames = runCatching {
            BoundedZipReader.listEntryNames(file, ZipReadLimits.PACKAGE_LIMITS.maxEntries).toSet()
        }.getOrNull() ?: return@withContext DocumentSecurityState()

        val metaEntries = runCatching {
            BoundedZipReader.readFilteredEntries(file, ZipReadLimits.METADATA_LIMITS) { name ->
                name == OdfPackage.MANIFEST_ENTRY || name == OdfSignatureVerifier.SIGNATURES_ENTRY
            }
        }.getOrDefault(emptyMap())

        val manifestXml = metaEntries[OdfPackage.MANIFEST_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
        val signaturesBytes = metaEntries[OdfSignatureVerifier.SIGNATURES_ENTRY]

        val isEncrypted = overrideEncrypted ?: (
            manifestXml.contains("encryption-data", ignoreCase = true) ||
                OdfArchiveSealer.ENCRYPTED_CONTENT_ENTRY in entryNames
            )
        val hasModifyPw = manifestXml.contains("modify-password", ignoreCase = true)
        val hasUnencrypted = overrideHasUnencryptedEntries ?: (
            isEncrypted && OdfArchiveSealer.hasUnencryptedPayloadEntries(file)
            )

        if (signaturesBytes == null || signaturesBytes.all { it <= ' '.code }) {
            return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                hasUnencryptedEntries = hasUnencrypted,
                signatureState = SignatureState.NONE,
                signatures = emptyList(),
            )
        }

        // Damaged archives and hostile nesting end up here: not checked, and never a crash on open.
        val verdict = runCatching { OdfSignatureVerifier.verify(file, signaturesBytes, trustAnchorsProvider) }
            .getOrDefault(OdfSignatureVerifier.Verdict(SignatureState.UNVERIFIABLE))
        DocumentSecurityState(
            isPasswordEncrypted = isEncrypted,
            hasModifyPassword = hasModifyPw,
            hasUnencryptedEntries = hasUnencrypted,
            signatureState = verdict.state,
            signatures = verdict.signers,
        )
    }

    /**
     * Records a local hash-only integrity record (`META-INF/documentsignatures.xml`) computing real
     * SHA-256 digests over document payload entries WITHOUT fabricating a CA issuer or serial.
     *
     * Because there is no cryptographic private key or CA certificate chain, [inspectSecurity]
     * always classifies this as [SignatureState.UNTRUSTED_CERT] (`isLocalIntegrityRecord = true`).
     * For real cryptographic signatures, use [signDocumentWithPkcs12] or [signDocumentWithKey].
     */
    suspend fun signDocumentArchive(
        workingFilePath: String,
        signerCommonName: String,
        includeManifest: Boolean = true,
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        suspendRunCatching {
            val file = File(workingFilePath)
            require(file.exists()) { "Document working copy not found" }
            val ext = file.extension.lowercase()
            require(ext in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) {
                "OpenDocument integrity signing requires an OpenDocument format (.$ext is not supported)"
            }
            val cleanSigner = signerCommonName.trim().ifEmpty { "작성자" }
            val digests = ZipFile(file).use { zip ->
                val entries = BoundedZipReader.listEntries(zip)
                val targets = entries.filter { OdfSignatureVerifier.isRequiredSignedEntry(it.name) } +
                    if (includeManifest) entries.filter { it.name == OdfPackage.MANIFEST_ENTRY } else emptyList()
                targets.map { it.name to OdfSignatureVerifier.sha256Of(zip, it) }
            }
            require(digests.isNotEmpty()) { "Nothing to sign in ${file.name}" }
            val referencesXml = digests.joinToString("") { (name, digestB64) ->
                """      <ds:Reference URI="${XmlText.escapeAttr(OdfSignatureVerifier.encodeUriPath(name))}">
        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
        <ds:DigestValue>$digestB64</ds:DigestValue>
      </ds:Reference>
"""
            }

            val nowIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
            val combinedHash = MessageDigest.getInstance("SHA-256").apply {
                for ((name, digestB64) in digests) {
                    update(name.toByteArray(Charsets.UTF_8))
                    update(':'.code.toByte())
                    update(digestB64.toByteArray(Charsets.UTF_8))
                    update('\n'.code.toByte())
                }
            }.digest().joinToString(":") { "%02X".format(it) }

            val signatureXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
                append("""<document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"""").append('\n')
                append("""    xmlns:ds="http://www.w3.org/2000/09/xmldsig#"""").append('\n')
                append("""    xmlns:libre="urn:libreproject:xmlsecurity:1.0">""").append('\n')
                append("""  <ds:Signature Id="ID_INTEGRITY_RECORD">""").append('\n')
                append("""    <ds:SignedInfo>""").append('\n')
                append(referencesXml)
                append("""    </ds:SignedInfo>""").append('\n')
                append("""    <ds:KeyInfo>""").append('\n')
                append(
                    """      <libre:X509Summary libre:kind="integrity-record" subject="CN=${XmlText.escapeAttr(cleanSigner)}" issuer="" serial="" validFrom="$nowIso" validUntil="" sha256="$combinedHash"/>""",
                ).append('\n')
                append("""    </ds:KeyInfo>""").append('\n')
                append("""  </ds:Signature>""").append('\n')
                append("""</document-signatures>""")
            }

            writeSignature(file, signatureXml.toByteArray(Charsets.UTF_8))
            inspectSecurity(workingFilePath)
        }
    }

    /**
     * Signs an OpenDocument archive with a real X.509 private key & certificate chain loaded from a
     * PKCS#12 (`.p12`/`.pfx`) keystore, producing standard OASIS ODF 1.2 / XAdES-BES XMLDSig.
     */
    suspend fun signDocumentWithPkcs12(
        workingFilePath: String,
        p12Bytes: ByteArray,
        p12Password: String,
        includeManifest: Boolean = true,
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        suspendRunCatching {
            val credentials = OdfXmlDsigSigner.loadPkcs12(p12Bytes, p12Password)
            signWithCredentials(workingFilePath, credentials, includeManifest)
        }
    }

    /**
     * Signs an OpenDocument archive with an X.509 [privateKey] and [certificateChain] (e.g. obtained
     * from Android `KeyChain`), producing standard OASIS ODF 1.2 / XAdES-BES XMLDSig.
     */
    suspend fun signDocumentWithKey(
        workingFilePath: String,
        privateKey: PrivateKey,
        certificateChain: List<X509Certificate>,
        includeManifest: Boolean = true,
    ): Result<DocumentSecurityState> = withContext(ioDispatcher) {
        suspendRunCatching {
            signWithCredentials(workingFilePath, SigningCredentials(privateKey, certificateChain), includeManifest)
        }
    }

    private suspend fun signWithCredentials(
        workingFilePath: String,
        credentials: SigningCredentials,
        includeManifest: Boolean,
    ): DocumentSecurityState {
        val file = File(workingFilePath)
        require(file.exists()) { "Document working copy not found" }
        val ext = file.extension.lowercase()
        require(ext in OdfFormats.OPEN_DOCUMENT_EXTENSIONS) {
            "X.509 archive signing requires an OpenDocument format (.$ext is not supported)"
        }
        val signatureXml = OdfXmlDsigSigner.buildSignatureXml(file, credentials, includeManifest)
        writeSignature(file, signatureXml)
        return inspectSecurity(workingFilePath)
    }

    /** Replaces the package's signature entry (or adds one), streaming every other entry across as it is. */
    private fun writeSignature(file: File, signatureXml: ByteArray) {
        val signature = OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, signatureXml)
        // The source ZIP is closed before the rename, which NTFS needs to replace the file in place.
        AtomicFiles.writeAtomically(file) { fos ->
            ZipFile(file).use { zip ->
                val entries = BoundedZipReader.listEntries(zip)
                val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }
                    ?.let { BoundedZipReader.EntryReader(zip).read(it) }
                OdfPackage.writeOdf(fos, mimeType) { out ->
                    for (entry in entries) {
                        when (entry.name) {
                            OdfPackage.MIMETYPE_ENTRY -> Unit
                            signature.name -> out.put(signature)
                            else -> out.putCopy(entry) { sink ->
                                BoundedInputStream(zip.getInputStream(entry), OdfSignatureVerifier.MAX_DIGESTED_BYTES, entry.name)
                                    .use { it.copyTo(sink) }
                            }
                        }
                    }
                    if (entries.none { it.name == signature.name }) out.put(signature)
                }
            }
        }
    }

    /**
     * Encrypts ALL non-metadata payload entries using standard OASIS ODF 1.2 encryption
     * (raw-DEFLATE + AES-256-CBC + `sha256-1k` + PBKDF2-HMAC-SHA1(SHA-256(password))).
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

    /** Streaming standard ODF 1.2 seal using pre-derived [keyMaterial] and unique per-entry random IVs. */
    internal suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.seal(sourceFile, targetFile, keyMaterial) }
    }

    /** Whether [file] is an encrypted ODF package handled by [OdfArchiveSealer]. */
    suspend fun isPasswordSealedArchive(file: File): Boolean = withContext(ioDispatcher) {
        OdfArchiveSealer.isSealed(file)
    }

    /** Whether [file] contains any ODF encryption metadata (standard or legacy). */
    suspend fun isEncryptedArchive(file: File): Boolean = withContext(ioDispatcher) {
        OdfArchiveSealer.isEncryptedArchive(file)
    }

    /** Decrypts a sealed ODF archive in place, supporting both standard ODF 1.2 and legacy `.enc`. */
    suspend fun restorePasswordProtectedArchive(
        file: File,
        password: String,
    ): Result<Unit> = restoreAndDeriveKeyMaterial(file, password).map { }

    /**
     * Streaming in-place decryption returning reusable standard ODF 1.2 [SealingKeyMaterial].
     * Legacy `.enc` archives are automatically upgraded to standard ODF 1.2 key material.
     */
    internal suspend fun restoreAndDeriveKeyMaterial(
        file: File,
        password: String,
    ): Result<SealingKeyMaterial> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.unseal(file, file, password) }
    }

    /**
     * Streaming decryption of [sourceFile] into a separate [targetFile] so [sourceFile] remains
     * encrypted on disk even if the process is terminated mid-open (#18).
     */
    internal suspend fun unsealToFile(
        sourceFile: File,
        targetFile: File,
        password: String,
    ): Result<SealingKeyMaterial> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.unseal(sourceFile, targetFile, password) }
    }

    /** Streaming decryption using cached session [keyMaterial] (for plaintext signature verification). */
    internal suspend fun unsealWithKeyMaterial(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.unsealWithKeyMaterial(sourceFile, targetFile, keyMaterial) }
    }

    /** Verifies password and decrypts `content.xml` from an encrypted ODF archive. */
    suspend fun decryptPasswordProtectedArchive(
        encryptedFile: File,
        password: String,
    ): Result<ByteArray> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.decryptContent(encryptedFile, password) }
    }

    private companion object {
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
