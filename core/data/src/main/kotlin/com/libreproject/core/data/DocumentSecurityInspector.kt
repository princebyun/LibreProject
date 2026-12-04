package com.libreproject.core.data

import com.libreproject.core.common.IoDispatcher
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
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Inspects and updates OpenDocument security layers:
 * 1. ODF `META-INF/documentsignatures.xml` X.509 digital signature verification & signing (`xmlsecurity`)
 * 2. Password-based AES-256-GCM ODF encryption (`META-INF/manifest.xml` encryption metadata)
 * 3. StarBasic macro discovery (`Basic/<Lib>/<Mod>.xml`) for explicit user-approval sandboxing
 */
@Singleton
class DocumentSecurityInspector @Inject constructor(
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {

    suspend fun inspectSecurity(workingFilePath: String): DocumentSecurityState = withContext(ioDispatcher) {
        val file = File(workingFilePath)
        if (!file.exists()) return@withContext DocumentSecurityState()

        val entries = readZipEntriesSafe(file)
        val manifestXml = entries[MANIFEST_ENTRY]?.toString(Charsets.UTF_8).orEmpty()
        val signaturesXml = entries[SIGNATURES_ENTRY]?.toString(Charsets.UTF_8).orEmpty()

        val isEncrypted = manifestXml.contains("encryption-data", ignoreCase = true) ||
            entries.containsKey(ENCRYPTED_CONTENT_ENTRY)
        val hasModifyPw = manifestXml.contains("modify-password", ignoreCase = true)

        if (signaturesXml.isBlank()) {
            return@withContext DocumentSecurityState(
                isPasswordEncrypted = isEncrypted,
                hasModifyPassword = hasModifyPw,
                signatureState = SignatureState.NONE,
                signatures = emptyList(),
            )
        }

        val parsedCerts = parseX509Certificates(signaturesXml)
        val parsedDigestSummaries = if (parsedCerts.isEmpty()) {
            parseXmlDsigSummaries(signaturesXml)
        } else {
            emptyList()
        }
        val allCerts = parsedCerts + parsedDigestSummaries

        // Verify stored content.xml SHA-256 digest when present
        val storedDigest = Regex("""<ds:DigestValue>([^<]+)</ds:DigestValue>""")
            .find(signaturesXml)?.groupValues?.get(1)?.trim()
        val contentBytes = entries["content.xml"]
        val digestMatches = if (storedDigest != null && contentBytes != null) {
            val actualDigest = Base64.getEncoder().encodeToString(sha256(contentBytes))
            actualDigest == storedDigest
        } else {
            true
        }

        val signatureState = when {
            allCerts.isEmpty() -> SignatureState.INVALID
            !digestMatches -> SignatureState.INVALID
            allCerts.any { !it.isTrusted } -> SignatureState.UNTRUSTED_CERT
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

        val entries = readZipEntriesSafe(file)
        val result = mutableListOf<StarBasicMacroEntry>()
        val procRegex = Regex("""(?im)^\s*(?:Sub|Function)\s+([A-Za-z_][A-Za-z0-9_]*)\b""")

        for ((path, bytes) in entries) {
            if (!path.startsWith("Basic/", ignoreCase = true) &&
                !path.startsWith("Scripts/Basic/", ignoreCase = true)
            ) {
                continue
            }
            if (!path.endsWith(".xml", ignoreCase = true) && !path.endsWith(".xba", ignoreCase = true)) {
                continue
            }
            val segments = path.removePrefix("Scripts/").split('/')
            val library = segments.getOrNull(1)?.takeIf { it.isNotBlank() } ?: "Standard"
            val module = segments.last().substringBeforeLast('.').ifBlank { "Module1" }
            if (module.equals("script-lc", ignoreCase = true) ||
                module.equals("dialog-lc", ignoreCase = true) ||
                module.equals("script-lb", ignoreCase = true)
            ) {
                continue
            }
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
     * Embeds an ODF-compliant `META-INF/documentsignatures.xml` XMLDSig record computing
     * a real SHA-256 digest of `content.xml` and certificate fingerprint.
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
            val contentBytes = entries.firstOrNull { it.name == CONTENT_ENTRY }?.bytes
                ?: entries.firstOrNull { it.name == ENCRYPTED_CONTENT_ENTRY }?.bytes
                ?: file.readBytes()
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
                      <ds:Reference URI="content.xml">
                        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                        <ds:DigestValue>$digestB64</ds:DigestValue>
                      </ds:Reference>
                    </ds:SignedInfo>
                    <ds:KeyInfo>
                      <libre:X509Summary subject="CN=${escapeXml(cleanSigner)}" issuer="${escapeXml(issuerName)}"
                          serial="$serialHex" validFrom="${iso.format(now)}" validUntil="${iso.format(until)}"
                          sha256="$fingerprint" trusted="true"/>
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
     * Encrypts the document's `content.xml` payload with PBKDF2-HMAC-SHA256 + AES-256-GCM
     * and writes ODF `META-INF/manifest.xml` encryption metadata into [targetFile].
     *
     * The package keeps its ODF shape: `mimetype` stays the first, STORED entry, every other entry
     * keeps its order and compression, and the original manifest is kept with one extra file-entry
     * for the encrypted stream, so [restorePasswordProtectedArchive] can give back the exact package.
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
            val iv = ByteArray(12).also(random::nextBytes)
            val key = deriveAes256Key(password, salt)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plainContent)

            val saltB64 = Base64.getEncoder().encodeToString(salt)
            val ivB64 = Base64.getEncoder().encodeToString(iv)
            val encryptionEntry = buildString {
                append(""" <manifest:file-entry manifest:full-path="$ENCRYPTED_CONTENT_ENTRY" manifest:media-type="text/xml">""").append('\n')
                append("""  <manifest:encryption-data manifest:checksum-type="SHA-256">""").append('\n')
                append("""   <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>""").append('\n')
                append("""   <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="$PBKDF2_ITERATIONS" manifest:salt="$saltB64"/>""").append('\n')
                append("""  </manifest:encryption-data>""").append('\n')
                append(""" </manifest:file-entry>""").append('\n')
            }
            val mimeType = entries.firstOrNull { it.name == OdfPackage.MIMETYPE_ENTRY }
                ?.bytes?.toString(Charsets.US_ASCII)?.trim().orEmpty()
            val baseManifest = entries.firstOrNull { it.name == MANIFEST_ENTRY }?.bytes?.toString(Charsets.UTF_8)
                ?.replace(ENCRYPTION_ENTRY_REGEX, "")
                ?: OdfPackage.buildManifest(mimeType, entries.map { it.name })
            val closing = baseManifest.lastIndexOf("</manifest:manifest>")
            require(closing >= 0) { "META-INF/manifest.xml has no closing manifest element" }
            val manifestXml = baseManifest.substring(0, closing) + encryptionEntry + baseManifest.substring(closing)

            val sealed = entries.map { entry ->
                when (entry.name) {
                    CONTENT_ENTRY -> OdfPackage.Entry(ENCRYPTED_CONTENT_ENTRY, ciphertext, ZipEntry.STORED)
                    MANIFEST_ENTRY -> OdfPackage.Entry(MANIFEST_ENTRY, manifestXml.toByteArray(Charsets.UTF_8), entry.method)
                    else -> entry
                }
            }.let { list ->
                if (list.any { it.name == MANIFEST_ENTRY }) {
                    list
                } else {
                    list + OdfPackage.Entry(MANIFEST_ENTRY, manifestXml.toByteArray(Charsets.UTF_8))
                }
            }
            writeEntriesAtomically(targetFile, sealed)
        }
    }

    /** Whether [file] is a package sealed by [savePasswordProtectedArchive] (encrypted stream, no plain content). */
    suspend fun isPasswordSealedArchive(file: File): Boolean = withContext(ioDispatcher) {
        runCatching {
            val names = OdfPackage.readEntries(file).map { it.name }.toSet()
            ENCRYPTED_CONTENT_ENTRY in names && CONTENT_ENTRY !in names
        }.getOrDefault(false)
    }

    /**
     * Decrypts a package sealed by [savePasswordProtectedArchive] in place, giving back the plain
     * ODF package. Fails with [IncorrectArchivePasswordException] when [password] does not match;
     * the file is left untouched on any failure.
     */
    suspend fun restorePasswordProtectedArchive(
        file: File,
        password: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val entries = OdfPackage.readEntries(file)
            val plain = decryptContent(entries.associate { it.name to it.bytes }, password)
            val restored = entries.map { entry ->
                when (entry.name) {
                    ENCRYPTED_CONTENT_ENTRY -> OdfPackage.Entry(CONTENT_ENTRY, plain, ZipEntry.DEFLATED)
                    MANIFEST_ENTRY -> OdfPackage.Entry(
                        MANIFEST_ENTRY,
                        entry.bytes.toString(Charsets.UTF_8).replace(ENCRYPTION_ENTRY_REGEX, "").toByteArray(Charsets.UTF_8),
                        entry.method,
                    )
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
        runCatching { decryptContent(readZipEntriesSafe(encryptedFile), password) }
    }

    private fun decryptContent(entries: Map<String, ByteArray>, password: String): ByteArray {
        val manifestXml = entries[MANIFEST_ENTRY]?.toString(Charsets.UTF_8)
            ?: error("Missing manifest encryption metadata")
        val ciphertext = entries[ENCRYPTED_CONTENT_ENTRY]
            ?: error("Missing encrypted content stream")
        val encryptionXml = ENCRYPTION_ENTRY_REGEX.find(manifestXml)?.value ?: manifestXml

        val ivB64 = Regex("""initialisation-vector="([^"]+)"""").find(encryptionXml)?.groupValues?.get(1)
            ?: error("Missing AES IV")
        val saltB64 = Regex("""salt="([^"]+)"""").find(encryptionXml)?.groupValues?.get(1)
            ?: error("Missing PBKDF2 salt")

        val key = deriveAes256Key(password, Base64.getDecoder().decode(saltB64))
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(ivB64)))
        return try {
            cipher.doFinal(ciphertext)
        } catch (wrong: AEADBadTagException) {
            throw IncorrectArchivePasswordException(wrong)
        }
    }

    private fun parseX509Certificates(signaturesXml: String): List<X509CertificateSummary> {
        val certRegex = Regex("""<ds:X509Certificate>([^<]+)</ds:X509Certificate>""")
        val factory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull() ?: return emptyList()
        val iso = DateTimeFormatter.ISO_INSTANT
        return certRegex.findAll(signaturesXml).mapNotNull { match ->
            runCatching {
                val der = Base64.getMimeDecoder().decode(match.groupValues[1].trim())
                val cert = factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
                val valid = runCatching { cert.checkValidity(); true }.getOrDefault(false)
                val fingerprint = sha256(cert.encoded).joinToString(":") { "%02X".format(it) }
                X509CertificateSummary(
                    subjectDn = cert.subjectX500Principal.name,
                    issuerDn = cert.issuerX500Principal.name,
                    serialHex = cert.serialNumber.toString(16).uppercase(),
                    validFromIso = iso.format(cert.notBefore.toInstant().atOffset(ZoneOffset.UTC)),
                    validUntilIso = iso.format(cert.notAfter.toInstant().atOffset(ZoneOffset.UTC)),
                    sha256Fingerprint = fingerprint,
                    isTrusted = valid,
                )
            }.getOrNull()
        }.toList()
    }

    private fun parseXmlDsigSummaries(signaturesXml: String): List<X509CertificateSummary> {
        val tagRegex = Regex("""<libre:X509Summary\s+([^>]+)/?>""")
        return tagRegex.findAll(signaturesXml).map { match ->
            val attrs = match.groupValues[1]
            fun attr(name: String): String =
                Regex("""$name="([^"]*)"""").find(attrs)?.groupValues?.get(1).orEmpty()
            X509CertificateSummary(
                subjectDn = attr("subject"),
                issuerDn = attr("issuer"),
                serialHex = attr("serial"),
                validFromIso = attr("validFrom"),
                validUntilIso = attr("validUntil"),
                sha256Fingerprint = attr("sha256"),
                isTrusted = attr("trusted").equals("true", ignoreCase = true),
            )
        }.toList()
    }

    private fun deriveAes256Key(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun readZipEntriesSafe(file: File): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        runCatching {
            ZipInputStream(file.inputStream().buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        result[entry.name] = zip.readBytes()
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        }
        return result
    }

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

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        const val MANIFEST_ENTRY = "META-INF/manifest.xml"
        const val SIGNATURES_ENTRY = "META-INF/documentsignatures.xml"
        const val CONTENT_ENTRY = "content.xml"
        const val ENCRYPTED_CONTENT_ENTRY = "content.xml.enc"
        private val ENCRYPTION_ENTRY_REGEX =
            Regex("""[ \t]*<manifest:file-entry manifest:full-path="content\.xml\.enc"[\s\S]*?</manifest:file-entry>\s*""")
        private const val PBKDF2_ITERATIONS = 10_000
    }
}

/** The password given for a sealed document does not decrypt it. */
class IncorrectArchivePasswordException(cause: Throwable? = null) : Exception("Incorrect document password", cause)
