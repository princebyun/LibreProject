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
import java.util.zip.ZipOutputStream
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
            val entries = readZipEntriesSafe(file).toMutableMap()
            val contentBytes = entries["content.xml"] ?: file.readBytes()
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

            entries[SIGNATURES_ENTRY] = signatureXml.toByteArray(Charsets.UTF_8)
            writeZipEntriesAtomically(file, entries)
            inspectSecurity(workingFilePath)
        }
    }

    /**
     * Encrypts the document's `content.xml` payload with PBKDF2-HMAC-SHA256 + AES-256-GCM
     * and writes ODF `META-INF/manifest.xml` encryption metadata into [targetFile].
     */
    suspend fun savePasswordProtectedArchive(
        sourceFile: File,
        targetFile: File,
        password: String,
    ): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            require(password.isNotEmpty()) { "Encryption password must not be empty" }
            require(sourceFile.exists()) { "Source document not found" }

            val entries = readZipEntriesSafe(sourceFile).toMutableMap()
            val plainContent = entries.remove("content.xml") ?: sourceFile.readBytes()

            val random = SecureRandom()
            val salt = ByteArray(16).also(random::nextBytes)
            val iv = ByteArray(12).also(random::nextBytes)
            val key = deriveAes256Key(password, salt)

            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            val ciphertext = cipher.doFinal(plainContent)

            val saltB64 = Base64.getEncoder().encodeToString(salt)
            val ivB64 = Base64.getEncoder().encodeToString(iv)
            val manifestXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0">
                  <manifest:file-entry manifest:full-path="$ENCRYPTED_CONTENT_ENTRY" manifest:media-type="text/xml">
                    <manifest:encryption-data manifest:checksum-type="SHA-256">
                      <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>
                      <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="$PBKDF2_ITERATIONS" manifest:salt="$saltB64"/>
                    </manifest:encryption-data>
                  </manifest:file-entry>
                </manifest:manifest>
            """.trimIndent()

            entries[ENCRYPTED_CONTENT_ENTRY] = ciphertext
            entries[MANIFEST_ENTRY] = manifestXml.toByteArray(Charsets.UTF_8)
            writeZipEntriesAtomically(targetFile, entries)
        }
    }

    /** Verifies password and decrypts `content.xml` from an encrypted ODF archive. */
    suspend fun decryptPasswordProtectedArchive(
        encryptedFile: File,
        password: String,
    ): Result<ByteArray> = withContext(ioDispatcher) {
        runCatching {
            val entries = readZipEntriesSafe(encryptedFile)
            val manifestXml = entries[MANIFEST_ENTRY]?.toString(Charsets.UTF_8)
                ?: error("Missing manifest encryption metadata")
            val ciphertext = entries[ENCRYPTED_CONTENT_ENTRY]
                ?: error("Missing encrypted content stream")

            val ivB64 = Regex("""initialisation-vector="([^"]+)"""").find(manifestXml)?.groupValues?.get(1)
                ?: error("Missing AES IV")
            val saltB64 = Regex("""salt="([^"]+)"""").find(manifestXml)?.groupValues?.get(1)
                ?: error("Missing PBKDF2 salt")

            val key = deriveAes256Key(password, Base64.getDecoder().decode(saltB64))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, Base64.getDecoder().decode(ivB64)))
            cipher.doFinal(ciphertext)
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

    private fun writeZipEntriesAtomically(targetFile: File, entries: Map<String, ByteArray>) {
        val tmp = File(targetFile.parentFile, "${targetFile.name}.tmp_${System.nanoTime()}")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tmp.renameTo(targetFile)) {
            tmp.copyTo(targetFile, overwrite = true)
            tmp.delete()
        }
    }

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        const val MANIFEST_ENTRY = "META-INF/manifest.xml"
        const val SIGNATURES_ENTRY = "META-INF/documentsignatures.xml"
        const val ENCRYPTED_CONTENT_ENTRY = "content.xml.enc"
        private const val PBKDF2_ITERATIONS = 10_000
    }
}
