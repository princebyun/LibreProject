package com.libreproject.core.data

import com.libreproject.core.common.XmlText
import com.libreproject.core.data.prefs.UserPreferences
import com.libreproject.core.data.prefs.UserPreferencesStore
import com.libreproject.core.data.testing.FileOriginConnector
import com.libreproject.core.data.testing.InMemoryDataStore
import com.libreproject.core.data.testing.TestCertificates
import com.libreproject.core.model.DocumentFamily
import com.libreproject.core.model.DocumentUri
import com.libreproject.core.model.OdbSavedQuery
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
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import javax.crypto.AEADBadTagException

@OptIn(ExperimentalCoroutinesApi::class)
class DataSecurityAndBaseR4Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun keystoreErrorPolicy_distinguishesTransientTeeErrorsFromPermanentInvalidation() {
        assertFalse(KeystoreErrorPolicy.isPermanentKeyInvalidation(GeneralSecurityException("Keystore daemon busy")))
        assertFalse(KeystoreErrorPolicy.isPermanentCiphertextFailure(GeneralSecurityException("Keystore daemon busy")))

        assertTrue(KeystoreErrorPolicy.isPermanentKeyInvalidation(UnrecoverableKeyException("wiped")))
        assertTrue(KeystoreErrorPolicy.isPermanentKeyInvalidation(RuntimeException(UnrecoverableKeyException("wrapped"))))
        assertTrue(KeystoreErrorPolicy.isPermanentCiphertextFailure(AEADBadTagException("tampered")))
        assertFalse(KeystoreErrorPolicy.isPermanentKeyInvalidation(AEADBadTagException("tampered")))
    }

    @Test
    fun inspectSecurity_verifiesInclusiveC14nXadesCertBindingAndFlagsPartialPackageCoverage() = runTest(testDispatcher) {
        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val caPair = kpg.generateKeyPair()
        val leafPair = kpg.generateKeyPair()
        val caCert = TestCertificates.generate("Test Root CA", "Test Root CA", caPair.public, caPair.private, isCa = true)
        val leafCert = TestCertificates.generate("C14N Enterprise Signer", "Test Root CA", leafPair.public, caPair.private, isCa = false)

        val contentBytes = "<office:document-content>Signed Content</office:document-content>".toByteArray()
        val stylesBytes = "<office:document-styles>Unsigned Style</office:document-styles>".toByteArray()
        val contentDigestB64 = Base64.getEncoder().encodeToString(sha256(contentBytes))
        val leafCertDigestB64 = Base64.getEncoder().encodeToString(sha256(leafCert.encoded))
        val leafB64 = Base64.getEncoder().encodeToString(leafCert.encoded)

        // Build XAdES SignedProperties first, canonicalize it with Inclusive C14N to compute its #id digest.
        val unsignedTemplate = """
            <?xml version="1.0" encoding="UTF-8"?>
            <document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"
                xmlns:ds="http://www.w3.org/2000/09/xmldsig#"
                xmlns:xades="http://uri.etsi.org/01903/v1.3.2#">
              <ds:Signature Id="ID_XADES">
                <ds:Object>
                  <xades:QualifyingProperties Target="#ID_XADES">
                    <xades:SignedProperties Id="idSignedProperties">
                      <xades:SignedSignatureProperties>
                        <xades:SigningCertificateV2>
                          <xades:Cert>
                            <xades:CertDigest>
                              <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                              <ds:DigestValue>$leafCertDigestB64</ds:DigestValue>
                            </xades:CertDigest>
                          </xades:Cert>
                        </xades:SigningCertificateV2>
                      </xades:SignedSignatureProperties>
                    </xades:SignedProperties>
                  </xades:QualifyingProperties>
                </ds:Object>
              </ds:Signature>
            </document-signatures>
        """.trimIndent()
        val templateDoc = XmlText.parseDocument(unsignedTemplate.toByteArray(Charsets.UTF_8))
        val signedPropsEl = templateDoc.getElementsByTagNameNS("*", "SignedProperties").item(0) as org.w3c.dom.Element
        val signedPropsDigestB64 = Base64.getEncoder().encodeToString(
            sha256(XmlDsigCanonicalizer.canonicalize(signedPropsEl, XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0)),
        )

        // Build full XML with <ds:CanonicalizationMethod> (non-canonical attribute order & extra whitespace).
        val preSignXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"
                xmlns:ds="http://www.w3.org/2000/09/xmldsig#"
                xmlns:xades="http://uri.etsi.org/01903/v1.3.2#">
              <ds:Signature Id="ID_XADES">
                <ds:SignedInfo>
                  <ds:CanonicalizationMethod Algorithm="http://www.w3.org/TR/2001/REC-xml-c14n-20010315"/>
                  <ds:SignatureMethod Algorithm="http://www.w3.org/2001/04/xmldsig-more#rsa-sha256"/>
                  <ds:Reference URI="content.xml">
                    <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                    <ds:DigestValue>$contentDigestB64</ds:DigestValue>
                  </ds:Reference>
                  <ds:Reference URI="#idSignedProperties">
                    <ds:Transforms>
                      <ds:Transform Algorithm="http://www.w3.org/TR/2001/REC-xml-c14n-20010315"/>
                    </ds:Transforms>
                    <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                    <ds:DigestValue>$signedPropsDigestB64</ds:DigestValue>
                  </ds:Reference>
                </ds:SignedInfo>
                <ds:SignatureValue>PLACEHOLDER</ds:SignatureValue>
                <ds:KeyInfo><ds:X509Data><ds:X509Certificate>$leafB64</ds:X509Certificate></ds:X509Data></ds:KeyInfo>
                <ds:Object>
                  <xades:QualifyingProperties Target="#ID_XADES">
                    <xades:SignedProperties Id="idSignedProperties">
                      <xades:SignedSignatureProperties>
                        <xades:SigningCertificateV2>
                          <xades:Cert>
                            <xades:CertDigest>
                              <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>
                              <ds:DigestValue>$leafCertDigestB64</ds:DigestValue>
                            </xades:CertDigest>
                          </xades:Cert>
                        </xades:SigningCertificateV2>
                      </xades:SignedSignatureProperties>
                    </xades:SignedProperties>
                  </xades:QualifyingProperties>
                </ds:Object>
              </ds:Signature>
            </document-signatures>
        """.trimIndent()
        val preSignDoc = XmlText.parseDocument(preSignXml.toByteArray(Charsets.UTF_8))
        val signedInfoEl = preSignDoc.getElementsByTagNameNS("*", "SignedInfo").item(0) as org.w3c.dom.Element
        val c14nSignedInfo = XmlDsigCanonicalizer.canonicalize(signedInfoEl, XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0)
        val sigValue = Signature.getInstance("SHA256withRSA").run {
            initSign(leafPair.private)
            update(c14nSignedInfo)
            Base64.getEncoder().encodeToString(sign())
        }
        val finalSigXml = preSignXml.replace("PLACEHOLDER", sigValue)

        val trustedInspector = DocumentSecurityInspector(testDispatcher, trustAnchors = setOf(TrustAnchor(caCert, null)))

        // 1. All payload entries covered -> VALID (even under C14N + XAdES #id reference)
        val fullOdt = tempFolder.newFile("c14n_valid.odt")
        OdfPackage.write(
            fullOdt,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml", contentBytes),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, finalSigXml.toByteArray()),
                OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, OdfPackage.buildManifest("application/vnd.oasis.opendocument.text", listOf("content.xml")).toByteArray()),
            ),
        )
        assertEquals(SignatureState.VALID, trustedInspector.inspectSecurity(fullOdt.absolutePath).signatureState)

        // 2. Extra unsigned payload entry (styles.xml) -> PARTIAL
        val partialOdt = tempFolder.newFile("c14n_partial.odt")
        OdfPackage.write(
            partialOdt,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml", contentBytes),
                OdfPackage.Entry("styles.xml", stylesBytes),
                OdfPackage.Entry(DocumentSecurityInspector.SIGNATURES_ENTRY, finalSigXml.toByteArray()),
                OdfPackage.Entry(OdfPackage.MANIFEST_ENTRY, OdfPackage.buildManifest("application/vnd.oasis.opendocument.text", listOf("content.xml", "styles.xml")).toByteArray()),
            ),
        )
        assertEquals(SignatureState.PARTIAL, trustedInspector.inspectSecurity(partialOdt.absolutePath).signatureState)
    }

    @Test
    fun scanStarBasicMacros_preservesComparisonOperatorsAndDetectsAccessModifiers() = runTest(testDispatcher) {
        val macroXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <script:module xmlns:script="http://openoffice.org/2000/script" script:name="Module1">
            Public Sub CheckBounds()
              If a &lt; b And c &lt;&gt; d Then
                MsgBox "ok"
              End If
            End Sub
            Private Function ComputeTotal(x As Integer) As Integer
              ComputeTotal = x
            End Function
            </script:module>
        """.trimIndent()
        val odt = tempFolder.newFile("macros_dom.odt")
        OdfPackage.write(
            odt,
            "application/vnd.oasis.opendocument.text",
            listOf(
                OdfPackage.Entry("content.xml", "<office:document-content/>".toByteArray()),
                OdfPackage.Entry("Basic/Standard/Module1.xml", macroXml.toByteArray(Charsets.UTF_8)),
            ),
        )

        val inspector = DocumentSecurityInspector(testDispatcher)
        val macros = inspector.scanStarBasicMacros(odt.absolutePath)
        assertEquals(listOf("CheckBounds", "ComputeTotal"), macros.map { it.macroName })
        assertTrue(
            "StarBasic `<` and `<>` comparisons must survive DOM extraction",
            macros.first().sourcePreview.contains("If a < b And c <> d Then"),
        )
    }

    @Test
    fun templateVault_createsStandardOdfWithStoredMimetypeAndRewrittenManifest() = runTest(testDispatcher) {
        val sessionsDir = tempFolder.newFolder("working_sessions")
        val connector = FileOriginConnector(sessionsDir)
        val prefsStore = UserPreferencesStore(InMemoryDataStore(UserPreferences()))
        val vault = TemplateAndFontVault(connector, prefsStore, testDispatcher)
        val templates = vault.listTemplates()
        val writerTemplate = templates.first { it.family == DocumentFamily.WRITER }
        val createdUri = vault.createDocumentFromTemplate(writerTemplate).getOrThrow()
        val createdFile = File(java.net.URI(createdUri.raw))

        ZipFile(createdFile).use { zip ->
            val firstEntry = zip.entries().nextElement()
            assertEquals("mimetype", firstEntry.name)
            assertEquals(ZipEntry.STORED, firstEntry.method)
            assertEquals(
                "application/vnd.oasis.opendocument.text",
                zip.getInputStream(firstEntry).readBytes().toString(Charsets.US_ASCII),
            )
            val manifest = zip.getInputStream(zip.getEntry(OdfPackage.MANIFEST_ENTRY)).readBytes().decodeToString()
            assertTrue(
                "Manifest root media-type must be rewritten from template MIME to document MIME",
                manifest.contains("""manifest:full-path="/" manifest:version="1.3" manifest:media-type="application/vnd.oasis.opendocument.text""""),
            )
        }
    }

    @Test
    fun odbSqlEngine_handlesDecimalParensAndTableLevelConstraintsWithoutBogusColumns() {
        val (updatedTables, queryResult) = OdbSqlEngine.execute(
            emptyList(),
            """
            CREATE TABLE IF NOT EXISTS ORDERS (
                ID INTEGER NOT NULL,
                CODE VARCHAR(32),
                AMOUNT DECIMAL(10, 2),
                PRIMARY KEY (ID, CODE),
                CONSTRAINT fk_customer FOREIGN KEY (ID) REFERENCES CUSTOMERS (ID)
            )
            """.trimIndent(),
        )
        assertFalse(queryResult.isError)
        val table = updatedTables.single { it.name == "ORDERS" }
        assertEquals(listOf("ID", "CODE", "AMOUNT"), table.columns.map { it.name })
        assertEquals("DECIMAL(10, 2)", table.columns[2].type)
        assertTrue(table.columns[0].isPrimaryKey)
        assertTrue(table.columns[1].isPrimaryKey)
        assertFalse(table.columns[2].isPrimaryKey)
    }

    @Test
    fun odbRepository_preservesDesktopQueryCollectionFoldersWhenSavingQueries() = runTest(testDispatcher) {
        val odbFile = tempFolder.newFile("desktop_queries.odb")
        val contentXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                xmlns:db="urn:oasis:names:tc:opendocument:xmlns:database:1.0" office:version="1.3">
              <office:body><office:database>
                <db:queries>
                  <db:query-collection db:name="Finance">
                    <db:query db:name="MonthlyTotal" db:command="SELECT SUM(PRICE) FROM ITEMS"/>
                  </db:query-collection>
                  <db:query db:name="AllItems" db:command="SELECT * FROM ITEMS"/>
                </db:queries>
              </office:database></office:body>
            </office:document-content>
        """.trimIndent()
        OdfPackage.write(
            odbFile,
            OdbDatabaseRepository.ODB_MIME_TYPE,
            listOf(
                OdfPackage.Entry("content.xml", contentXml.toByteArray(Charsets.UTF_8)),
                OdfPackage.Entry(
                    OdfPackage.MANIFEST_ENTRY,
                    OdfPackage.buildManifest(OdbDatabaseRepository.ODB_MIME_TYPE, listOf("content.xml")).toByteArray(),
                ),
            ),
        )

        val sessionsDir = tempFolder.newFolder("odb_sessions")
        val connector = FileOriginConnector(sessionsDir, fixedSource = odbFile)
        val repo = OdbDatabaseRepository(connector, testDispatcher)
        val uri = DocumentUri(odbFile.toURI().toString())
        val loaded = repo.openDatabase(uri).getOrThrow()
        assertEquals(listOf("MonthlyTotal", "AllItems"), loaded.savedQueries.map { it.name })

        val updated = loaded.copy(
            savedQueries = loaded.savedQueries + OdbSavedQuery("TopItems", "SELECT * FROM ITEMS LIMIT 5"),
        )
        repo.saveDatabase(updated).getOrThrow()

        val savedContent = ZipFile(odbFile).use { zip ->
            zip.getInputStream(zip.getEntry("content.xml")).readBytes().decodeToString()
        }
        assertTrue("Desktop <db:query-collection> folder must be preserved", savedContent.contains("""<db:query-collection db:name="Finance">"""))
        assertTrue(savedContent.contains("""db:name="TopItems""""))
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}
