package com.libreproject.core.data

import com.libreproject.core.common.OdfPackage
import com.libreproject.core.data.testing.TestCertificates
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
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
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
                OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, forgedSigXml.toByteArray()),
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
                OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, noDigestSig.toByteArray()),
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
        val caCert = TestCertificates.generate(
            subjectCn = "Test Trusted Root CA",
            issuerCn = "Test Trusted Root CA",
            subjectPublicKey = caPair.public,
            issuerPrivateKey = caPair.private,
            isCa = true,
        )
        val leafCert = TestCertificates.generate(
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
                OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, xmlSig.toByteArray()),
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
                OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, tamperedSigXml.toByteArray()),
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
                OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, wrappedXml.toByteArray()),
            ),
        )
        val wrappedState = trustedInspector.inspectSecurity(wrappedOdt.absolutePath)
        assertEquals(SignatureState.INVALID, wrappedState.signatureState)
    }

    @Test
    fun savePasswordProtectedArchive_encryptsAllPayloadEntriesWithStandardOdf12Encryption() = runTest(testDispatcher) {
        val inspector = DocumentSecurityInspector(testDispatcher)
        val originalEntries = listOf(
            OdfPackage.Entry("content.xml", "<office:document-content>Top Secret 한글</office:document-content>".toByteArray()),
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
        assertFalse(OdfArchiveSealer.hasUnencryptedPayloadEntries(sealedOdt))
        val sealedEntries = OdfPackage.readEntries(sealedOdt).associateBy { it.name }

        // Standard OASIS ODF 1.2 keeps real entry names stored as ciphertext (never plaintext, no .enc suffix).
        for (orig in originalEntries) {
            val encEntry = sealedEntries[orig.name]!!
            assertFalse("Plaintext leaked for ${orig.name}", orig.bytes.contentEquals(encEntry.bytes))
            assertEquals("Encrypted ODF entries must be STORED", ZipEntry.STORED, encEntry.method)
            assertFalse("Legacy .enc suffix must not be emitted", "${orig.name}.enc" in sealedEntries)
        }
        assertTrue("mimetype" in sealedEntries)
        assertTrue(OdfPackage.MANIFEST_ENTRY in sealedEntries)

        // Verify OASIS ODF 1.2 standard encryption metadata and unique per-entry 16-byte IVs.
        val sealedManifest = sealedEntries.getValue(OdfPackage.MANIFEST_ENTRY).bytes.decodeToString()
        assertTrue(sealedManifest.contains(OdfArchiveSealer.ODF_ALG_AES256_CBC))
        assertTrue(sealedManifest.contains(OdfArchiveSealer.ODF_CHECKSUM_SHA256_1K))
        assertTrue(sealedManifest.contains(OdfArchiveSealer.ODF_START_KEY_SHA256))
        assertTrue(sealedManifest.contains("""manifest:iteration-count="${OdfArchiveSealer.STANDARD_PBKDF2_ITERATIONS}""""))
        val ivs = Regex("""initialisation-vector="([^"]+)"""").findAll(sealedManifest).map { it.groupValues[1] }.toList()
        assertEquals(originalEntries.size, ivs.size)
        assertEquals("Every encrypted entry must have a unique 16-byte CBC IV", originalEntries.size, ivs.toSet().size)

        // Swapping ciphertext between two entries must fail sha256-1k checksum / inflate verification.
        val swappedOdt = tempFolder.newFile("swapped.odt")
        val swappedEntries = OdfPackage.readEntries(sealedOdt).map { entry ->
            when (entry.name) {
                "content.xml" -> OdfPackage.Entry("content.xml", sealedEntries.getValue("styles.xml").bytes, ZipEntry.STORED)
                "styles.xml" -> OdfPackage.Entry("styles.xml", sealedEntries.getValue("content.xml").bytes, ZipEntry.STORED)
                else -> entry
            }
        }
        OdfPackage.writeEntries(swappedOdt, swappedEntries)
        assertTrue(
            "Swapping encrypted entries must be rejected by ODF checksum",
            inspector.restorePasswordProtectedArchive(swappedOdt, "Strong#Pass2026").exceptionOrNull() is IncorrectArchivePasswordException,
        )

        // Restoring gives back EVERY entry's exact plaintext bytes and restores clean manifest.
        inspector.restorePasswordProtectedArchive(sealedOdt, "Strong#Pass2026").getOrThrow()
        val restored = OdfPackage.readEntries(sealedOdt).associateBy { it.name }
        for (orig in originalEntries) {
            val got = restored[orig.name]!!
            assertTrue("Content mismatch for ${orig.name}", orig.bytes.contentEquals(got.bytes))
        }
        assertEquals(originalManifest, restored.getValue(OdfPackage.MANIFEST_ENTRY).bytes.decodeToString())
    }

    @Test
    fun realPkcs12Signing_encryptSignReopenAndStrictVerification_workEndToEnd() = runTest(testDispatcher) {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val caPair = kpg.generateKeyPair()
        val leafPair = kpg.generateKeyPair()
        val caCert = TestCertificates.generate("Bundle3 Root CA", "Bundle3 Root CA", caPair.public, caPair.private, isCa = true)
        val leafCert = TestCertificates.generate("Bundle3 Signer", "Bundle3 Root CA", leafPair.public, caPair.private, isCa = false)

        // Build real PKCS#12 keystore bytes in memory.
        val ks = java.security.KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("signer", leafPair.private, "p12pass".toCharArray(), arrayOf(leafCert, caCert))
        }
        val p12Bytes = java.io.ByteArrayOutputStream().also { ks.store(it, "p12pass".toCharArray()) }.toByteArray()

        val odt = writeOdt(
            "signed_p12.odt",
            listOf(OdfPackage.Entry("content.xml", "<office:document-content>Contract</office:document-content>".toByteArray())),
        )
        val inspector = DocumentSecurityInspector(testDispatcher, trustAnchors = setOf(TrustAnchor(caCert, null)))
        val signedState = inspector.signDocumentWithPkcs12(odt.absolutePath, p12Bytes, "p12pass", includeManifest = false).getOrThrow()
        assertEquals(SignatureState.VALID, signedState.signatureState)
        assertTrue(signedState.signatures.single().isTrusted)
        assertFalse(signedState.signatures.single().isLocalIntegrityRecord)

        // Encrypt the signed archive, then decrypt into a temp copy and verify signature STILL holds (#22).
        val sealed = tempFolder.newFile("signed_and_sealed.odt")
        inspector.savePasswordProtectedArchive(odt, sealed, "DocPass#22").getOrThrow()
        val unsealedCopy = tempFolder.newFile("signed_and_unsealed.odt")
        inspector.unsealToFile(sealed, unsealedCopy, "DocPass#22").getOrThrow()
        val afterReopen = inspector.inspectSecurity(unsealedCopy.absolutePath, overrideEncrypted = true)
        assertEquals(SignatureState.VALID, afterReopen.signatureState)
        assertTrue(afterReopen.isPasswordEncrypted)

        // Local integrity record (#21) never fabricates an issuer or serial.
        val localDoc = writeOdt("local_record.odt", listOf(OdfPackage.Entry("content.xml", "<c/>".toByteArray())))
        val localState = inspector.signDocumentArchive(localDoc.absolutePath, "홍길동").getOrThrow()
        assertEquals(SignatureState.UNTRUSTED_CERT, localState.signatureState)
        val summary = localState.signatures.single()
        assertTrue(summary.isLocalIntegrityRecord)
        assertEquals("", summary.issuerDn)
        assertEquals("", summary.serialHex)

        // Unencrypted payload entry mixed into an encrypted ODF triggers warning (#44).
        val mixedEntries = OdfPackage.readEntries(sealed) + OdfPackage.Entry("leaked.txt", "plain".toByteArray())
        val mixedFile = tempFolder.newFile("mixed_encrypted.odt")
        OdfPackage.writeEntries(mixedFile, mixedEntries)
        assertTrue(inspector.inspectSecurity(mixedFile.absolutePath).hasUnencryptedEntries)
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
}
