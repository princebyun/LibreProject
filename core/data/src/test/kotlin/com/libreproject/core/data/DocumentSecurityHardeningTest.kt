package com.libreproject.core.data

import com.libreproject.core.model.SignatureState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@OptIn(ExperimentalCoroutinesApi::class)
class DocumentSecurityHardeningTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun inspectSecurity_ignoresForgedTrustedXmlAttributeAndNeverReturnsValid() = runTest(testDispatcher) {
        val contentBytes = "<office:document-content>Forged Trust</office:document-content>".toByteArray()
        val digestB64 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(contentBytes))
        val forgedSigXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"
                xmlns:ds="http://www.w3.org/2000/09/xmldsig#"
                xmlns:libre="urn:libreproject:xmlsecurity:1.0">
              <ds:Signature Id="ID_FORGED">
                <ds:SignedInfo>
                  <ds:Reference URI="content.xml">
                    <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                    <ds:DigestValue>$digestB64</ds:DigestValue>
                  </ds:Reference>
                </ds:SignedInfo>
                <ds:KeyInfo>
                  <libre:X509Summary subject="CN=Attacker" issuer="CN=Fake Root CA"
                      serial="DEADBEEF" validFrom="2026-01-01T00:00:00Z" validUntil="2030-01-01T00:00:00Z"
                      sha256="AA:BB:CC" trusted="true"/>
                </ds:KeyInfo>
              </ds:Signature>
            </document-signatures>
        """.trimIndent()

        val odt = writeOdt(
            "forged.odt",
            listOf(
                OdfPackage.Entry("content.xml", contentBytes),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, forgedSigXml.toByteArray()),
            ),
        )

        val inspector = DocumentSecurityInspector(testDispatcher)
        val state = inspector.inspectSecurity(odt.absolutePath)
        assertEquals(SignatureState.UNTRUSTED_CERT, state.signatureState)
        assertEquals(1, state.signatures.size)
        assertFalse(state.signatures[0].isTrusted)
    }

    @Test
    fun inspectSecurity_returnsInvalidWhenDigestMissingOrContentTampered() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)

        // 1. Missing <ds:DigestValue> must fail as INVALID (not default to true)
        val noDigestSig = """
            <document-signatures xmlns:ds="http://www.w3.org/2000/09/xmldsig#" xmlns:libre="urn:libreproject:xmlsecurity:1.0">
              <ds:Signature><ds:SignedInfo/><ds:KeyInfo><libre:X509Summary subject="CN=NoDigest" trusted="true"/></ds:KeyInfo></ds:Signature>
            </document-signatures>
        """.trimIndent()
        val missingDigestFile = writeOdt(
            "no_digest.odt",
            listOf(
                OdfPackage.Entry("content.xml", "<office:document-content>Hello</office:document-content>".toByteArray()),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, noDigestSig.toByteArray()),
            ),
        )
        assertEquals(SignatureState.INVALID, inspector.inspectSecurity(missingDigestFile.absolutePath).signatureState)

        // 2. Tampering content.xml after signing flips status to INVALID
        val signedFile = writeOdt(
            "tampered.odt",
            listOf(OdfPackage.Entry("content.xml", "<office:document-content>Original</office:document-content>".toByteArray())),
        )
        inspector.signDocumentArchive(signedFile.absolutePath, "Signer").getOrThrow()
        val entries = OdfPackage.readEntries(signedFile).map { entry ->
            if (entry.name == "content.xml") {
                OdfPackage.Entry("content.xml", "<office:document-content>Tampered!</office:document-content>".toByteArray())
            } else {
                entry
            }
        }
        OdfPackage.writeEntries(signedFile, entries)
        assertEquals(SignatureState.INVALID, inspector.inspectSecurity(signedFile.absolutePath).signatureState)
    }

    @Test
    fun signDocumentArchive_rejectsNonOdfFormatsWithoutCorruptingOriginalBytes() = runTest {
        val inspector = DocumentSecurityInspector(StandardTestDispatcher(testScheduler))
        val docxFile = tempFolder.newFile("contract.docx").apply {
            OoxmlPackageBuilder.writeBlankDocx(this)
        }
        val originalDocxBytes = docxFile.readBytes()
        val docxResult = inspector.signDocumentArchive(docxFile.absolutePath, "Signer")
        assertTrue("Signing .docx with ODF signature wrapper must fail", docxResult.isFailure)
        assertTrue("Original .docx bytes must remain completely untouched", originalDocxBytes.contentEquals(docxFile.readBytes()))

        val legacyDocFile = tempFolder.newFile("legacy.doc").apply { writeText("binary-doc-content") }
        val originalDocBytes = legacyDocFile.readBytes()
        val docResult = inspector.signDocumentArchive(legacyDocFile.absolutePath, "Signer")
        assertTrue("Signing .doc with ODF signature wrapper must fail", docResult.isFailure)
        assertTrue("Original .doc bytes must remain completely untouched", originalDocBytes.contentEquals(legacyDocFile.readBytes()))
    }

    @Test
    fun inspectSecurity_verifiesRealX509PkixChainAndCryptographicSignature() = runTest(testDispatcher) {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val caPair = kpg.generateKeyPair()
        val leafPair = kpg.generateKeyPair()
        val caCert = generateTestX509Cert(
            subjectCn = "Test Trusted Root CA",
            issuerCn = "Test Trusted Root CA",
            subjectPublicKey = caPair.public,
            issuerPrivateKey = caPair.private,
            isCa = true,
        )
        val leafCert = generateTestX509Cert(
            subjectCn = "Verified Enterprise Signer",
            issuerCn = "Test Trusted Root CA",
            subjectPublicKey = leafPair.public,
            issuerPrivateKey = caPair.private,
            isCa = false,
        )

        val contentBytes = "<office:document-content>Enterprise Approved</office:document-content>".toByteArray()
        val digestB64 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(contentBytes))
        val signedInfo = """
            <ds:SignedInfo>
              <ds:CanonicalizationMethod Algorithm="${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}"/>
              <ds:SignatureMethod Algorithm="http://www.w3.org/2001/04/xmldsig-more#rsa-sha256"/>
              <ds:Reference URI="content.xml">
                <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                <ds:DigestValue>$digestB64</ds:DigestValue>
              </ds:Reference>
            </ds:SignedInfo>
        """.trimIndent()

        val leafB64 = Base64.getEncoder().encodeToString(leafCert.encoded)
        // Signed like real XMLDSig: over the canonical form of SignedInfo in its document context.
        fun signatureXml(sigValue: String) = """
            <?xml version="1.0" encoding="UTF-8"?>
            <document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"
                xmlns:ds="http://www.w3.org/2000/09/xmldsig#">
              <ds:Signature Id="ID_REAL_X509">
                $signedInfo
                <ds:SignatureValue>$sigValue</ds:SignatureValue>
                <ds:KeyInfo>
                  <ds:X509Data>
                    <ds:X509Certificate>$leafB64</ds:X509Certificate>
                  </ds:X509Data>
                </ds:KeyInfo>
              </ds:Signature>
            </document-signatures>
        """.trimIndent()
        val unsignedXml = signatureXml("").trim()
        val signedInfoElement = com.libreproject.core.common.XmlText
            .parseDocument(unsignedXml.toByteArray(), namespaceAware = true)
            .getElementsByTagNameNS("http://www.w3.org/2000/09/xmldsig#", "SignedInfo")
            .item(0) as org.w3c.dom.Element
        val sigValue = Signature.getInstance("SHA256withRSA").run {
            initSign(leafPair.private)
            update(XmlDsigCanonicalizer.canonicalize(signedInfoElement))
            Base64.getEncoder().encodeToString(sign())
        }
        val xmlSig = signatureXml(sigValue)

        val signedOdt = writeOdt(
            "real_x509.odt",
            listOf(
                OdfPackage.Entry("content.xml", contentBytes),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, xmlSig.toByteArray()),
            ),
        )

        // Without the CA in trust anchors -> UNTRUSTED_CERT
        val untrustedInspector = DocumentSecurityInspector(testDispatcher, trustAnchors = emptySet())
        val untrustedState = untrustedInspector.inspectSecurity(signedOdt.absolutePath)
        assertEquals(SignatureState.UNTRUSTED_CERT, untrustedState.signatureState)
        assertFalse(untrustedState.signatures.single().isTrusted)

        // With the CA in trust anchors -> VALID
        val trustedInspector = DocumentSecurityInspector(
            testDispatcher,
            trustAnchors = setOf(TrustAnchor(caCert, null)),
        )
        val trustedState = trustedInspector.inspectSecurity(signedOdt.absolutePath)
        assertEquals(SignatureState.VALID, trustedState.signatureState)
        assertTrue(trustedState.signatures.single().isTrusted)

        // Tampered <ds:SignatureValue> with the same trusted CA cert -> INVALID
        val tamperedSigXml = xmlSig.replace(sigValue, Base64.getEncoder().encodeToString(ByteArray(256) { 0x42 }))
        val tamperedSigOdt = writeOdt(
            "tampered_sigval.odt",
            listOf(
                OdfPackage.Entry("content.xml", contentBytes),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, tamperedSigXml.toByteArray()),
            ),
        )
        assertEquals(SignatureState.INVALID, trustedInspector.inspectSecurity(tamperedSigOdt.absolutePath).signatureState)

        // Signature wrapping: the genuine signed SignedInfo parked in a comment, while the real
        // SignedInfo (no CanonicalizationMethod) points at tampered content. Must never be VALID.
        val forgedContent = "<office:document-content>Tampered</office:document-content>".toByteArray()
        val forgedDigest = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(forgedContent))
        val genuineCanonical = String(XmlDsigCanonicalizer.canonicalize(signedInfoElement), Charsets.UTF_8)
        val wrappedXml = xmlSig
            .replace("""<ds:Signature Id="ID_REAL_X509">""", """<!--$genuineCanonical--><ds:Signature Id="ID_REAL_X509">""")
            .replace("""<ds:CanonicalizationMethod Algorithm="${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}"/>""", "")
            .replace(digestB64, forgedDigest)
        val wrappedOdt = writeOdt(
            "wrapped_signature.odt",
            listOf(
                OdfPackage.Entry("content.xml", forgedContent),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, wrappedXml.toByteArray()),
            ),
        )
        val wrappedState = trustedInspector.inspectSecurity(wrappedOdt.absolutePath)
        assertEquals(SignatureState.INVALID, wrappedState.signatureState)
    }

    @Test
    fun savePasswordProtectedArchive_encryptsAllPayloadEntriesWithStrongPbkdf2AndAad() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)
        val originalEntries = listOf(
            OdfPackage.Entry("content.xml", "<office:document-content>Top Secret</office:document-content>".toByteArray()),
            OdfPackage.Entry("styles.xml", "<office:document-styles>Private Style</office:document-styles>".toByteArray()),
            OdfPackage.Entry("meta.xml", "<office:document-meta>Author Secret</office:document-meta>".toByteArray()),
            OdfPackage.Entry("Thumbnails/thumbnail.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4), ZipEntry.STORED),
            OdfPackage.Entry("Pictures/chart.png", byteArrayOf(10, 20, 30, 40, 50), ZipEntry.STORED),
            OdfPackage.Entry("Basic/Standard/Module1.xml", "<script:module>Sub SecretMacro()\nEnd Sub</script:module>".toByteArray()),
        )
        val plainOdt = writeOdt("full_secret.odt", originalEntries)
        val originalManifest = ZipFile(plainOdt).use { zip ->
            zip.getInputStream(zip.getEntry(OdfPackage.MANIFEST_ENTRY)).readBytes().decodeToString()
        }

        val sealedOdt = tempFolder.newFile("full_secret_sealed.odt")
        inspector.savePasswordProtectedArchive(plainOdt, sealedOdt, "Strong#Pass2026").getOrThrow()

        assertTrue(inspector.isPasswordSealedArchive(sealedOdt))
        val sealedEntries = OdfPackage.readEntries(sealedOdt).associateBy { it.name }

        // ZERO plaintext payload entries remain in the sealed archive
        for (orig in originalEntries) {
            assertFalse("Plaintext entry ${orig.name} leaked in sealed archive!", orig.name in sealedEntries)
            assertTrue("Expected encrypted entry ${orig.name}.enc", "${orig.name}.enc" in sealedEntries)
        }
        assertTrue("mimetype" in sealedEntries)
        assertTrue(OdfPackage.MANIFEST_ENTRY in sealedEntries)

        // Verify PBKDF2 iteration count = 600,000 and unique per-entry IVs
        val sealedManifest = sealedEntries.getValue(OdfPackage.MANIFEST_ENTRY).bytes.decodeToString()
        assertTrue(sealedManifest.contains("""manifest:iteration-count="${DocumentSecurityInspector.PBKDF2_ITERATIONS}""""))
        val ivs = Regex("""initialisation-vector="([^"]+)"""").findAll(sealedManifest).map { it.groupValues[1] }.toList()
        assertEquals(originalEntries.size, ivs.size)
        assertEquals("Every encrypted entry must have a unique GCM IV", originalEntries.size, ivs.toSet().size)

        // Macros are NOT readable in plaintext from the sealed package
        assertTrue(inspector.scanStarBasicMacros(sealedOdt.absolutePath).isEmpty())

        // Swapping ciphertext between two entries must fail GCM AAD authentication
        val swappedOdt = tempFolder.newFile("swapped.odt")
        val swappedEntries = OdfPackage.readEntries(sealedOdt).map { entry ->
            when (entry.name) {
                "content.xml.enc" -> OdfPackage.Entry("content.xml.enc", sealedEntries.getValue("styles.xml.enc").bytes, ZipEntry.STORED)
                "styles.xml.enc" -> OdfPackage.Entry("styles.xml.enc", sealedEntries.getValue("content.xml.enc").bytes, ZipEntry.STORED)
                else -> entry
            }
        }
        OdfPackage.writeEntries(swappedOdt, swappedEntries)
        assertTrue(
            "Swapping encrypted entries must be rejected by GCM AAD",
            inspector.restorePasswordProtectedArchive(swappedOdt, "Strong#Pass2026").exceptionOrNull() is IncorrectArchivePasswordException,
        )

        // Restoring gives back EVERY entry, compression method, and exact original manifest
        inspector.restorePasswordProtectedArchive(sealedOdt, "Strong#Pass2026").getOrThrow()
        val restored = OdfPackage.readEntries(sealedOdt).associateBy { it.name }
        for (orig in originalEntries) {
            val got = restored[orig.name]!!
            assertTrue("Content mismatch for ${orig.name}", orig.bytes.contentEquals(got.bytes))
            assertEquals("Compression method mismatch for ${orig.name}", orig.method, got.method)
        }
        assertEquals(originalManifest, restored.getValue(OdfPackage.MANIFEST_ENTRY).bytes.decodeToString())
    }

    @Test
    fun restorePasswordProtectedArchive_keepsBackwardCompatibilityWithLegacyV1Archives() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)
        val plainBytes = "<office:document-content>Legacy V1 Doc</office:document-content>".toByteArray()
        val salt = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(12) { (it + 10).toByte() }
        val key = SecretKeySpec(
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec("legacyPw".toCharArray(), salt, 10_000, 256)).encoded,
            "AES",
        )
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        }
        val ciphertext = cipher.doFinal(plainBytes)
        val saltB64 = Base64.getEncoder().encodeToString(salt)
        val ivB64 = Base64.getEncoder().encodeToString(iv)
        val v1Manifest = """
            <?xml version="1.0" encoding="UTF-8"?>
            <manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">
             <manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="application/vnd.oasis.opendocument.text"/>
             <manifest:file-entry manifest:full-path="content.xml.enc" manifest:media-type="text/xml">
              <manifest:encryption-data manifest:checksum-type="SHA-256">
               <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="$ivB64"/>
               <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="10000" manifest:salt="$saltB64"/>
              </manifest:encryption-data>
             </manifest:file-entry>
            </manifest:manifest>
        """.trimIndent()

        val legacyFile = tempFolder.newFile("legacy_v1.odt")
        OdfPackage.write(
            legacyFile,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml.enc", ciphertext, ZipEntry.STORED),
                OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, v1Manifest.toByteArray()),
            ),
        )

        val decrypted = inspector.decryptPasswordProtectedArchive(legacyFile, "legacyPw").getOrThrow()
        assertEquals("<office:document-content>Legacy V1 Doc</office:document-content>", decrypted.decodeToString())

        inspector.restorePasswordProtectedArchive(legacyFile, "legacyPw").getOrThrow()
        val restored = OdfPackage.readEntries(legacyFile).associateBy { it.name }
        assertTrue("content.xml" in restored)
        assertFalse("content.xml.enc" in restored)
        assertEquals("<office:document-content>Legacy V1 Doc</office:document-content>", restored["content.xml"]!!.bytes.decodeToString())
    }

    @Test
    fun restorePasswordProtectedArchive_rejectsAManifestThatMultipliesKeyDerivationsPerEntry() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)
        fun manifestEntry(path: String, iv: ByteArray, salt: ByteArray, iterations: Int) = """
             <manifest:file-entry manifest:full-path="$path" manifest:media-type="text/xml">
              <manifest:encryption-data manifest:checksum-type="SHA-256">
               <manifest:algorithm manifest:algorithm-name="AES-256-GCM" manifest:initialisation-vector="${Base64.getEncoder().encodeToString(iv)}"/>
               <manifest:key-derivation manifest:key-derivation-name="PBKDF2" manifest:iteration-count="$iterations" manifest:salt="${Base64.getEncoder().encodeToString(salt)}"/>
              </manifest:encryption-data>
             </manifest:file-entry>"""
        // content.xml.enc is genuine, so the password check passes; every later entry carries its
        // own salt at an expensive count, each one a fresh full-cost derivation.
        val contentIterations = 1_000_000
        val salt = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(12) { (it + 10).toByte() }
        val key = SecretKeySpec(
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(PBEKeySpec("pw".toCharArray(), salt, contentIterations, 256)).encoded,
            "AES",
        )
        val ciphertext = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        }.doFinal("<office:document-content/>".toByteArray())
        val otherSalt = ByteArray(16) { (it + 99).toByte() }
        val manifest = """<?xml version="1.0" encoding="UTF-8"?>
            <manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0" manifest:version="1.3">
             <manifest:file-entry manifest:full-path="/" manifest:version="1.3" manifest:media-type="application/vnd.oasis.opendocument.text"/>
            ${manifestEntry("content.xml.enc", iv, salt, contentIterations)}
            ${manifestEntry("styles.xml.enc", iv, otherSalt, contentIterations + 1)}
            </manifest:manifest>"""
        val crafted = tempFolder.newFile("salt_per_entry.odt")
        OdfPackage.write(
            crafted,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml.enc", ciphertext, ZipEntry.STORED),
                OdfPackage.Entry("styles.xml.enc", ByteArray(64) { 7 }, ZipEntry.STORED),
                OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray()),
            ),
        )

        val failure = inspector.restorePasswordProtectedArchive(crafted, "pw").exceptionOrNull()
        assertTrue("Expected the derivation budget to stop it, got $failure", failure is com.libreproject.core.common.ZipLimitExceededException)
    }

    private fun writeOdt(fileName: String, payloadEntries: List<OdfPackage.Entry>): File {
        val file = tempFolder.newFile(fileName)
        val manifest = OdfPackage.buildManifest("application/vnd.oasis.opendocument.text", payloadEntries.map { it.name })
        OdfPackage.write(
            file,
            "application/vnd.oasis.opendocument.text",
            payloadEntries + OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, manifest.toByteArray()),
        )
        return file
    }

    // Minimal RFC 5280 DER X.509 v3 certificate generator for pure-JVM PKIX verification tests.
    private fun generateTestX509Cert(
        subjectCn: String,
        issuerCn: String,
        subjectPublicKey: PublicKey,
        issuerPrivateKey: PrivateKey,
        isCa: Boolean,
    ): X509Certificate {
        val sha256RsaAlgId = derSequence(derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)), byteArrayOf(0x05, 0x00))
        val now = Instant.now().minus(1, ChronoUnit.HOURS)
        val later = Instant.now().plus(30, ChronoUnit.DAYS)
        val version = derTag(0xA0, derInteger(BigInteger.valueOf(2))) // v3
        val serial = derInteger(BigInteger.valueOf(System.nanoTime() and 0x7FFFFFFFL))
        val validity = derSequence(derUtcTime(now), derUtcTime(later))
        val tbsParts = mutableListOf(
            version,
            serial,
            sha256RsaAlgId,
            derX500Name(issuerCn),
            validity,
            derX500Name(subjectCn),
            subjectPublicKey.encoded,
        )
        if (isCa) {
            val basicConstraintsVal = derSequence(byteArrayOf(0x01, 0x01, 0xFF.toByte())) // CA = TRUE
            val bcExt = derSequence(
                derOid(intArrayOf(2, 5, 29, 19)),
                byteArrayOf(0x01, 0x01, 0xFF.toByte()), // critical = true
                derTag(0x04, basicConstraintsVal),
            )
            tbsParts += derTag(0xA3, derSequence(bcExt))
        }
        val tbs = derSequence(*tbsParts.toTypedArray())
        val sig = Signature.getInstance("SHA256withRSA").run {
            initSign(issuerPrivateKey)
            update(tbs)
            sign()
        }
        val certDer = derSequence(tbs, sha256RsaAlgId, derBitString(sig))
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derX500Name(cn: String): ByteArray {
        val cnAttr = derSequence(derOid(intArrayOf(2, 5, 4, 3)), derTag(0x0C, cn.toByteArray(Charsets.UTF_8)))
        return derSequence(derTag(0x31, cnAttr))
    }

    private fun derUtcTime(instant: Instant): ByteArray {
        val formatted = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC).format(instant)
        return derTag(0x17, formatted.toByteArray(Charsets.US_ASCII))
    }

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray = derTag(0x03, byteArrayOf(0x00) + bytes)

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val tmp = ByteArray(5)
            var idx = 4
            tmp[idx] = (v and 0x7F).toByte()
            v = v ushr 7
            while (v > 0) {
                idx -= 1
                tmp[idx] = ((v and 0x7F) or 0x80).toByte()
                v = v ushr 7
            }
            out.write(tmp, idx, 5 - idx)
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derSequence(vararg elements: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        elements.forEach(out::write)
        return derTag(0x30, out.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
