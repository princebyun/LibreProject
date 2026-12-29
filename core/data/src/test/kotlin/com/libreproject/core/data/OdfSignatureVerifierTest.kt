package com.libreproject.core.data

import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.data.testing.TestCertificates
import com.libreproject.core.model.SignatureState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.zip.ZipFile

class OdfSignatureVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    // --- Documents signed by LibreOffice itself ---

    @Test
    fun documentsSignedByLibreOffice_areTamperedOnlyWhenTheyAre() {
        // Their test CA is not trusted here; what matters is that intact is not reported as altered.
        assertEquals(SignatureState.UNTRUSTED_CERT, verifySample("good.odt").state)
        assertEquals(SignatureState.UNTRUSTED_CERT, verifySample("good-xades.odt").state)
        assertEquals(SignatureState.INVALID, verifySample("bad.odt").state)
        // OpenPGP: cannot be checked, which is not the same as altered.
        assertEquals(SignatureState.UNVERIFIABLE, verifySample("goodGPG.odt").state)
    }

    @Test
    fun alteredEntryOfALibreOfficeDocument_isDetectedThroughItsCanonicalForm() {
        val source = sample("good-xades.odt")
        val altered = OdfPackage.readEntries(source).map { entry ->
            if (entry.name != "meta.xml") return@map entry
            OdfPackage.Entry(entry.name, entry.bytes.toString(Charsets.UTF_8).replaceFirst("</", " </").toByteArray(), entry.method)
        }
        OdfPackage.writeEntries(source, altered)
        assertEquals(SignatureState.INVALID, verify(source).state)
    }

    // --- Canonical form, compared with the JDK's own implementation ---

    @Test
    fun streamedCanonicalForm_equalsTheReferenceImplementation() {
        val documents = listOf(
            """<?xml version="1.0" encoding="UTF-8"?><a/>""",
            "<?xml version=\"1.0\"?>\r\n<?before one?><!-- c1 --><?bare?>\n<a>x</a>\n<?after two?><!-- c2 -->\n",
            """<a xmlns="urn:d" xmlns:z="urn:z" xmlns:b="urn:b" z:q="1" b="2" a="3" b:a="4"><c xmlns=""><d xmlns="urn:d"/></c><z:e/></a>""",
            """<p:a xmlns:p="urn:1" xmlns:unused="urn:u"><p:b xmlns:p="urn:2"><p:c xmlns:p="urn:2" p:x="y"/></p:b><p:d/></p:a>""",
            "<a t=\"tab&#9;nl&#10;cr&#13;quote&quot;lt&lt;amp&amp;gt>\">cr&#13;gt&gt;<![CDATA[<raw> & ]]>\r\nline\ttab</a>",
            "<문서 이름='값' xml:space=\"preserve\"> 한글 😀 </문서>",
            "<a>\n  <!-- inside --><?pi  data ?>\n</a>",
        )
        for (algorithm in listOf(
            XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
            XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0_WITH_COMMENTS,
            XmlDsigCanonicalizer.EXCLUSIVE_C14N_1_0,
            XmlDsigCanonicalizer.EXCLUSIVE_C14N_1_0_WITH_COMMENTS,
        )) {
            for (document in documents) {
                val expected = referenceCanonicalForm(document, algorithm)
                val streamed = ByteArrayOutputStream()
                XmlDsigCanonicalizer.canonicalizeDocument(ByteArrayInputStream(document.toByteArray()), streamed, algorithm)
                assertEquals("$algorithm: $document", expected, streamed.toString("UTF-8"))
            }
        }
    }

    @Test
    fun streamedCanonicalForm_refusesADoctype() {
        val document = """<!DOCTYPE a [<!ENTITY e "x">]><a>&e;</a>"""
        val result = runCatching {
            XmlDsigCanonicalizer.canonicalizeDocument(
                ByteArrayInputStream(document.toByteArray()), ByteArrayOutputStream(), XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
            )
        }
        assertTrue(result.exceptionOrNull() is org.xml.sax.SAXException)
    }

    // --- Verdicts on documents signed here ---

    private val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
    private val rootKeys = rsa.generateKeyPair()
    private val root = certificate("Root", "Root", rootKeys, rootKeys, isCa = true)
    private val intermediateKeys = rsa.generateKeyPair()
    private val intermediate = certificate("Intermediate", "Root", intermediateKeys, rootKeys, isCa = true)
    private val leafKeys = rsa.generateKeyPair()
    private val leaf = certificate("Signer", "Intermediate", leafKeys, intermediateKeys, isCa = false)

    private val content = OdfPackage.Entry("content.xml", "<a>\n<b  y='1' x='2'/></a>".toByteArray())
    private val styles = OdfPackage.Entry("styles.xml", "<s/>".toByteArray())

    @Test
    fun certificatesInAnyOrder_findTheSignerAndTheChain() {
        for (order in listOf(listOf(leaf, intermediate, root), listOf(root, intermediate, leaf), listOf(intermediate, leaf))) {
            val verdict = verify(signed(listOf(content), signatureOf(listOf(content), certificates = order)))
            assertEquals(SignatureState.VALID, verdict.state)
            assertEquals("CN=Signer", verdict.signers.single().subjectDn)
        }
    }

    @Test
    fun coverage_isJudgedPerSignature() {
        val both = listOf(content, styles)
        assertEquals(SignatureState.VALID, verify(signed(both, signatureOf(both))).state)
        // Each signer saw only half of the document: together they do not vouch for all of it.
        val halves = verify(signed(both, signatureOf(listOf(content)), signatureOf(listOf(styles))))
        assertEquals(SignatureState.PARTIAL, halves.state)
        assertEquals(2, halves.signers.size)
    }

    @Test
    fun missingSignatureValue_isInvalidNotJustUntrusted() {
        val unsigned = signatureOf(listOf(content)).replace(Regex("<SignatureValue>[^<]*"), "<SignatureValue>")
        assertEquals(SignatureState.INVALID, verify(signed(listOf(content), unsigned)).state)
    }

    @Test
    fun ecdsaSignature_isReadInItsXmlForm() {
        val ecKeys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp521r1")) }.generateKeyPair()
        val ecLeaf = certificate("EC Signer", "Root", ecKeys, rootKeys, isCa = false)
        val signature = signatureOf(
            listOf(content),
            certificates = listOf(ecLeaf),
            keys = ecKeys,
            method = "http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256",
            jcaAlgorithm = "SHA256withECDSAinP1363Format",
        )
        assertEquals(SignatureState.VALID, verify(signed(listOf(content), signature)).state)
    }

    @Test
    fun whatCannotBeChecked_isNeitherValidNorAltered() {
        val signature = signatureOf(listOf(content))
        val archive = signed(listOf(content), signature)
        val limited = OdfSignatureVerifier.verify(archive, signaturesEntry(archive), { setOf(TrustAnchor(root, null)) }, maxDigestedBytes = 4)
        assertEquals(SignatureState.UNVERIFIABLE, limited.state)

        val unknownTransform = signatureOf(listOf(content), transform = "http://www.w3.org/TR/1999/REC-xpath-19991116")
        assertEquals(SignatureState.UNVERIFIABLE, verify(signed(listOf(content), unknownTransform)).state)
        val unknownDigest = signatureOf(listOf(content), digestMethod = "urn:unknown-digest")
        assertEquals(SignatureState.UNVERIFIABLE, verify(signed(listOf(content), unknownDigest)).state)
    }

    @Test
    fun rsaSha1_isCheckedButNeverTrusted() {
        val signature = signatureOf(
            listOf(content), method = "http://www.w3.org/2000/09/xmldsig#rsa-sha1", jcaAlgorithm = "SHA1withRSA",
        )
        val verdict = verify(signed(listOf(content), signature))
        assertEquals(SignatureState.UNTRUSTED_CERT, verdict.state)
        assertFalse(verdict.signers.single().isTrusted)
        assertTrue(verdict.signers.single().isWeakAlgorithm)
    }

    @Test
    fun sha1ReferenceDigest_isFlaggedAsWeakAndNeverTrusted_andPartialFlagPreserved() {
        val sha1Digest = MessageDigest.getInstance("SHA-1").digest(
            referenceCanonicalForm(content.bytes.toString(Charsets.UTF_8), XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0).toByteArray(),
        )
        val ref = """<Reference URI="content.xml"><Transforms><Transform Algorithm="${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}"/></Transforms>""" +
            """<DigestMethod Algorithm="http://www.w3.org/2000/09/xmldsig#sha1"/><DigestValue>${encode(sha1Digest)}</DigestValue></Reference>"""
        val signedInfo = "<SignedInfo><CanonicalizationMethod Algorithm=\"${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}\"/>" +
            "<SignatureMethod Algorithm=\"http://www.w3.org/2001/04/xmldsig-more#rsa-sha256\"/>$ref</SignedInfo>"
        val open = """<Signature xmlns="http://www.w3.org/2000/09/xmldsig#">"""
        val element = XmlText.parseDocument("$open$signedInfo</Signature>".toByteArray()).documentElement.firstChild as Element
        val sigVal = Signature.getInstance("SHA256withRSA").run {
            initSign(leafKeys.private)
            update(XmlDsigCanonicalizer.canonicalize(element))
            sign()
        }
        val sig = "$open$signedInfo<SignatureValue>${encode(sigVal)}</SignatureValue>" +
            "<KeyInfo><X509Data><X509Certificate>${encode(leaf.encoded)}</X509Certificate><X509Certificate>${encode(intermediate.encoded)}</X509Certificate></X509Data></KeyInfo></Signature>"
        // Sign only content.xml of a two-entry document using SHA-1 digest.
        // "Untrusted" reads as "the content is unchanged", which nobody vouches for in styles.xml.
        val verdict = verify(signed(listOf(content, styles), sig))
        assertEquals(SignatureState.PARTIAL, verdict.state)
        val signer = verdict.signers.single()
        assertFalse(signer.isTrusted)
        assertTrue("SHA-1 reference digest must be marked weak", signer.isWeakAlgorithm)
        assertTrue("Partial coverage must still be flagged even when untrusted", signer.isPartialCoverage)
    }

    // --- Helpers ---

    private fun verify(archive: File) =
        OdfSignatureVerifier.verify(archive, signaturesEntry(archive), { setOf(TrustAnchor(root, null)) })

    private fun verifySample(name: String) = verify(sample(name))

    private fun sample(name: String): File = File(tempFolder.root, name).apply {
        this@OdfSignatureVerifierTest.javaClass.getResourceAsStream("/signed/$name")!!.use { input -> outputStream().use(input::copyTo) }
    }

    private fun signaturesEntry(archive: File): ByteArray =
        ZipFile(archive).use { it.getInputStream(it.getEntry(OdfSignatureVerifier.SIGNATURES_ENTRY)).readBytes() }

    private fun certificate(subject: String, issuer: String, keys: KeyPair, issuerKeys: KeyPair, isCa: Boolean) =
        TestCertificates.generate(subject, issuer, keys.public, issuerKeys.private, isCa)

    private fun signed(entries: List<OdfPackage.Entry>, vararg signatures: String): File {
        val xml = """<document-signatures xmlns="urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0">""" +
            signatures.joinToString("") + "</document-signatures>"
        return tempFolder.newFile().also {
            OdfPackage.write(
                it, "application/vnd.oasis.opendocument.text",
                entries + OdfPackage.Entry(OdfSignatureVerifier.SIGNATURES_ENTRY, xml.toByteArray()),
            )
        }
    }

    /** A `Signature` over the canonical form of [entries], made the way LibreOffice does it. */
    private fun signatureOf(
        entries: List<OdfPackage.Entry>,
        certificates: List<X509Certificate> = listOf(leaf, intermediate),
        keys: KeyPair = leafKeys,
        method: String = "http://www.w3.org/2001/04/xmldsig-more#rsa-sha256",
        jcaAlgorithm: String = "SHA256withRSA",
        transform: String = XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
        digestMethod: String = "http://www.w3.org/2001/04/xmlenc#sha256",
    ): String {
        val references = entries.joinToString("") { entry ->
            val canonical = referenceCanonicalForm(entry.bytes.toString(Charsets.UTF_8), XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0)
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray())
            """<Reference URI="${entry.name}"><Transforms><Transform Algorithm="$transform"/></Transforms>""" +
                """<DigestMethod Algorithm="$digestMethod"/><DigestValue>${encode(digest)}</DigestValue></Reference>"""
        }
        val signedInfo = "<SignedInfo><CanonicalizationMethod Algorithm=\"${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}\"/>" +
            "<SignatureMethod Algorithm=\"$method\"/>$references</SignedInfo>"
        val open = """<Signature xmlns="http://www.w3.org/2000/09/xmldsig#">"""
        val element = XmlText.parseDocument("$open$signedInfo</Signature>".toByteArray()).documentElement.firstChild as Element
        val value = Signature.getInstance(jcaAlgorithm).run {
            initSign(keys.private)
            update(XmlDsigCanonicalizer.canonicalize(element))
            sign()
        }
        val x509 = certificates.joinToString("") { "<X509Certificate>${encode(it.encoded)}</X509Certificate>" }
        return "$open$signedInfo<SignatureValue>${encode(value)}</SignatureValue><KeyInfo><X509Data>$x509</X509Data></KeyInfo></Signature>"
    }

    private fun encode(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    /** The JDK's canonicalizer, by reflection: `javax.xml.crypto` is not on Android's compile classpath. */
    private fun referenceCanonicalForm(xml: String, algorithm: String): String {
        val factoryClass = Class.forName("javax.xml.crypto.dsig.XMLSignatureFactory")
        val factory = factoryClass.getMethod("getInstance", String::class.java).invoke(null, "DOM")
        val transform = factoryClass
            .getMethod("newTransform", String::class.java, Class.forName("javax.xml.crypto.dsig.spec.TransformParameterSpec"))
            .invoke(factory, algorithm, null)
        val dataClass = Class.forName("javax.xml.crypto.OctetStreamData")
        val data = dataClass.getConstructor(InputStream::class.java).newInstance(ByteArrayInputStream(xml.toByteArray()))
        val result = Class.forName("javax.xml.crypto.dsig.Transform")
            .getMethod("transform", Class.forName("javax.xml.crypto.Data"), Class.forName("javax.xml.crypto.XMLCryptoContext"))
            .invoke(transform, data, null)
        val stream = dataClass.getMethod("getOctetStream").invoke(result) as InputStream
        return stream.readBytes().toString(Charsets.UTF_8)
    }
}
