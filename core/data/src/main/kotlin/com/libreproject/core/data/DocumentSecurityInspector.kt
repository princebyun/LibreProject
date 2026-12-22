package com.libreproject.core.data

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
import java.security.SecureRandom
import java.security.cert.TrustAnchor
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Inspects and updates OpenDocument security layers:
 * 1. ODF `META-INF/documentsignatures.xml` X.509 XMLDSig / XAdES verification (with Inclusive/Exclusive C14N,
 *    same-document `#id` references, XAdES certificate binding, and package coverage) & local signing
 * 2. Streaming full-package password-based AES-256-GCM ODF encryption (`META-INF/manifest.xml` metadata)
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

    /** Derives a fresh salted AES-256 [SealingKeyMaterial] off the main thread. */
    internal suspend fun deriveSealingKeyMaterial(password: String): SealingKeyMaterial = withContext(ioDispatcher) {
        OdfArchiveSealer.deriveKeyMaterial(password)
    }

    suspend fun inspectSecurity(workingFilePath: String): DocumentSecurityState = withContext(ioDispatcher) {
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
        val signaturesXml = signaturesBytes?.toString(Charsets.UTF_8).orEmpty()

        val isEncrypted = manifestXml.contains("encryption-data", ignoreCase = true) ||
            OdfArchiveSealer.ENCRYPTED_CONTENT_ENTRY in entryNames
        val hasModifyPw = manifestXml.contains("modify-password", ignoreCase = true)

        if (signaturesXml.isBlank() || signaturesBytes == null) {
            return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.NONE,
                signatures = emptyList(),
            )
        }

        val trimmedSigBytes = OdfSignatureVerifier.trimLeadingXmlPrologWhitespace(signaturesBytes)
        val doc = runCatching { XmlText.parseDocument(trimmedSigBytes, namespaceAware = true) }.getOrNull()
            ?: return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.INVALID,
                signatures = emptyList(),
            )

        val evaluation = OdfSignatureVerifier.evaluateDocumentSignatures(doc, file, entryNames, trustAnchorsProvider)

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

            val payloadTargets = entries.filter { OdfSignatureVerifier.isRequiredSignedEntry(it.name) }
            val manifestTarget = entries.firstOrNull { it.name == OdfPackage.MANIFEST_ENTRY }
            val targets = buildList {
                addAll(payloadTargets)
                if (manifestTarget != null) add(manifestTarget)
            }
            val referencesXml = StringBuilder()
            var primaryDigestB64 = ""
            if (targets.isNotEmpty()) {
                for (entry in targets) {
                    val digestB64 = Base64.getEncoder().encodeToString(OdfSignatureVerifier.sha256(entry.bytes))
                    if (entry.name == OdfPackage.CONTENT_ENTRY || primaryDigestB64.isEmpty()) {
                        primaryDigestB64 = digestB64
                    }
                    referencesXml.append(
                        """      <ds:Reference URI="${XmlText.escapeAttr(OdfSignatureVerifier.encodeUriPath(entry.name))}">
        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
        <ds:DigestValue>$digestB64</ds:DigestValue>
      </ds:Reference>
""",
                    )
                }
            } else {
                val digestB64 = Base64.getEncoder().encodeToString(OdfSignatureVerifier.sha256(file.readBytes()))
                primaryDigestB64 = digestB64
                referencesXml.append(
                    """      <ds:Reference URI="${OdfPackage.CONTENT_ENTRY}">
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
            val fingerprint = OdfSignatureVerifier.sha256("CN=$cleanSigner|$serialHex|$primaryDigestB64".toByteArray(Charsets.UTF_8))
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

            val signatureEntry = OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, signatureXml.toByteArray(Charsets.UTF_8))
            val signed = if (entries.any { it.name == OdfSignatureVerifier.SIGNATURES_ENTRY }) {
                entries.map { if (it.name == OdfSignatureVerifier.SIGNATURES_ENTRY) signatureEntry else it }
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
     * ([OdfArchiveSealer.PBKDF2_ITERATIONS]) and unique per-entry AES-256-GCM random IVs + entry-path AAD.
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
     * GCM IVs. Reads and writes one entry at a time ,
     * avoiding full-archive RAM duplication and repeated PBKDF2 derivation on autosaves.
     */
    internal suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        keyMaterial: SealingKeyMaterial,
    ): Result<Unit> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.seal(sourceFile, targetFile, keyMaterial) }
    }

    /**
     * Whether [file] is a package sealed by [savePasswordProtectedArchive] (encrypted stream, no plain content).
     * Inspects central-directory entry names only without decompressing archive bytes.
     */
    suspend fun isPasswordSealedArchive(file: File): Boolean = withContext(ioDispatcher) {
        OdfArchiveSealer.isSealed(file)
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
     * are automatically upgraded for future saves.
     */
    internal suspend fun restoreAndDeriveKeyMaterial(
        file: File,
        password: String,
    ): Result<SealingKeyMaterial> = withContext(ioDispatcher) {
        suspendRunCatching { OdfArchiveSealer.unseal(file, password) }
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
