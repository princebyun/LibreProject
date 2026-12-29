package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.ZipFile

/** Real X.509 signing key and certificate chain loaded from PKCS#12 (.p12/.pfx) or Android KeyChain. */
class SigningCredentials(
    val privateKey: PrivateKey,
    val certificateChain: List<X509Certificate>,
) {
    init {
        require(certificateChain.isNotEmpty()) { "Certificate chain must not be empty" }
    }

    val leafCertificate: X509Certificate get() = certificateChain.first()
}

/**
 * Produces standard OASIS ODF 1.2 / XAdES-BES XMLDSig signatures (`META-INF/documentsignatures.xml`)
 * using a real X.509 private key and certificate chain, canonicalized via [XmlDsigCanonicalizer].
 * Verifiable by desktop LibreOffice and [OdfSignatureVerifier].
 */
internal object OdfXmlDsigSigner {

    private const val XMLDSIG_NS = "http://www.w3.org/2000/09/xmldsig#"
    private const val XADES_NS = "http://uri.etsi.org/01903/v1.3.2#"
    private const val ODF_DSIG_NS = "urn:oasis:names:tc:opendocument:xmlns:digitalsignature:1.0"

    /** Loads the first private-key entry and its X.509 certificate chain from a PKCS#12 archive. */
    fun loadPkcs12(p12Bytes: ByteArray, password: String): SigningCredentials {
        val ks = KeyStore.getInstance("PKCS12")
        val passChars = password.toCharArray()
        try {
            ks.load(ByteArrayInputStream(p12Bytes), passChars)
            val aliases = ks.aliases()
            while (aliases.hasMoreElements()) {
                val alias = aliases.nextElement()
                if (!ks.isKeyEntry(alias)) continue
                val key = ks.getKey(alias, passChars) as? PrivateKey ?: continue
                val chain = ks.getCertificateChain(alias)
                    ?.filterIsInstance<X509Certificate>()
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOfNotNull(ks.getCertificate(alias) as? X509Certificate)
                if (chain.isNotEmpty()) {
                    return SigningCredentials(key, chain)
                }
            }
            throw IllegalArgumentException("No signing key found in PKCS#12 file")
        } finally {
            passChars.fill('\u0000')
        }
    }

    /**
     * Computes a standards-compliant XMLDSig / XAdES-BES `META-INF/documentsignatures.xml` over all
     * payload entries of [archive]. When [includeManifest] is `false` (for encrypted ODF packages),
     * `META-INF/manifest.xml` is omitted because per-save encryption IVs rewrite the manifest.
     */
    fun buildSignatureXml(
        archive: File,
        credentials: SigningCredentials,
        includeManifest: Boolean = true,
    ): ByteArray {
        val digests = ZipFile(archive).use { zip ->
            val entries = BoundedZipReader.listEntries(zip)
            val targets = entries.filter { OdfSignatureVerifier.isRequiredSignedEntry(it.name) } +
                if (includeManifest) entries.filter { it.name == OdfPackage.MANIFEST_ENTRY } else emptyList()
            targets.map { it.name to OdfSignatureVerifier.sha256Of(zip, it) }
        }
        require(digests.isNotEmpty()) { "Nothing to sign in ${archive.name}" }

        val leaf = credentials.leafCertificate
        val (sigMethodUri, jcaSigAlgorithm, isEcdsa) = resolveSigningAlgorithms(credentials.privateKey)

        val sigId = "ID_" + ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02X".format(it) }
        val signedPropsId = "${sigId}_SignedProperties"
        val signingTimeIso = DateTimeFormatter.ISO_INSTANT.format(Instant.now().atOffset(ZoneOffset.UTC))
        val leafCertDigestB64 = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(leaf.encoded),
        )

        val xadesObjectXml = buildString {
            append("""    <ds:Object>""").append('\n')
            append("""      <xades:QualifyingProperties xmlns:xades="$XADES_NS" Target="#$sigId">""").append('\n')
            append("""        <xades:SignedProperties Id="$signedPropsId">""").append('\n')
            append("""          <xades:SignedSignatureProperties>""").append('\n')
            append("""            <xades:SigningTime>$signingTimeIso</xades:SigningTime>""").append('\n')
            append("""            <xades:SigningCertificateV2>""").append('\n')
            append("""              <xades:Cert>""").append('\n')
            append("""                <xades:CertDigest>""").append('\n')
            append("""                  <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>""").append('\n')
            append("""                  <ds:DigestValue>$leafCertDigestB64</ds:DigestValue>""").append('\n')
            append("""                </xades:CertDigest>""").append('\n')
            append("""              </xades:Cert>""").append('\n')
            append("""            </xades:SigningCertificateV2>""").append('\n')
            append("""          </xades:SignedSignatureProperties>""").append('\n')
            append("""        </xades:SignedProperties>""").append('\n')
            append("""      </xades:QualifyingProperties>""").append('\n')
            append("""    </ds:Object>""")
        }

        val x509CertsXml = credentials.certificateChain.joinToString("\n") { cert ->
            val b64 = Base64.getEncoder().encodeToString(cert.encoded)
            """        <ds:X509Certificate>$b64</ds:X509Certificate>"""
        }

        fun assembleDocument(signedPropsDigestB64: String, signatureValueB64: String): String {
            val refsXml = buildString {
                for ((name, digestB64) in digests) {
                    append("""      <ds:Reference URI="${XmlText.escapeAttr(OdfSignatureVerifier.encodeUriPath(name))}">""").append('\n')
                    append("""        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>""").append('\n')
                    append("""        <ds:DigestValue>$digestB64</ds:DigestValue>""").append('\n')
                    append("""      </ds:Reference>""").append('\n')
                }
                append("""      <ds:Reference Type="http://uri.etsi.org/01903#SignedProperties" URI="#$signedPropsId">""").append('\n')
                append("""        <ds:Transforms>""").append('\n')
                append("""          <ds:Transform Algorithm="${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}"/>""").append('\n')
                append("""        </ds:Transforms>""").append('\n')
                append("""        <ds:DigestMethod Algorithm="http://www.w3.org/2001/04/xmlenc#sha256"/>""").append('\n')
                append("""        <ds:DigestValue>$signedPropsDigestB64</ds:DigestValue>""").append('\n')
                append("""      </ds:Reference>""")
            }
            return buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
                append("""<document-signatures xmlns="$ODF_DSIG_NS" xmlns:ds="$XMLDSIG_NS">""").append('\n')
                append("""  <ds:Signature Id="$sigId">""").append('\n')
                append("""    <ds:SignedInfo>""").append('\n')
                append("""      <ds:CanonicalizationMethod Algorithm="${XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0}"/>""").append('\n')
                append("""      <ds:SignatureMethod Algorithm="$sigMethodUri"/>""").append('\n')
                append(refsXml).append('\n')
                append("""    </ds:SignedInfo>""").append('\n')
                append("""    <ds:SignatureValue>$signatureValueB64</ds:SignatureValue>""").append('\n')
                append("""    <ds:KeyInfo>""").append('\n')
                append("""      <ds:X509Data>""").append('\n')
                append(x509CertsXml).append('\n')
                append("""      </ds:X509Data>""").append('\n')
                append("""    </ds:KeyInfo>""").append('\n')
                append(xadesObjectXml).append('\n')
                append("""  </ds:Signature>""").append('\n')
                append("""</document-signatures>""")
            }
        }

        // Pass 1: parse draft XML to canonicalize <xades:SignedProperties> in its exact ancestor namespace context.
        val draft1 = assembleDocument(signedPropsDigestB64 = "", signatureValueB64 = "")
        val dom1 = XmlText.parseDocument(draft1.toByteArray(Charsets.UTF_8), namespaceAware = true)
        val signedPropsEl = dom1.getElementsByTagNameNS(XADES_NS, "SignedProperties").item(0) as Element
        val signedPropsC14n = XmlDsigCanonicalizer.canonicalize(signedPropsEl, XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0)
        val signedPropsDigestB64 = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(signedPropsC14n),
        )

        // Pass 2: parse XML with final SignedProperties digest to canonicalize <ds:SignedInfo> and sign it.
        val draft2 = assembleDocument(signedPropsDigestB64 = signedPropsDigestB64, signatureValueB64 = "")
        val dom2 = XmlText.parseDocument(draft2.toByteArray(Charsets.UTF_8), namespaceAware = true)
        val signedInfoEl = dom2.getElementsByTagNameNS(XMLDSIG_NS, "SignedInfo").item(0) as Element
        val signedInfoC14n = XmlDsigCanonicalizer.canonicalize(signedInfoEl, XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0)

        val signer = Signature.getInstance(jcaSigAlgorithm)
        signer.initSign(credentials.privateKey)
        signer.update(signedInfoC14n)
        val rawSig = signer.sign()
        val xmlSigBytes = if (isEcdsa) {
            val fieldByteLen = ((leaf.publicKey as? ECPublicKey)?.params?.order?.bitLength()?.let { (it + 7) / 8 }) ?: 32
            ecdsaDerToXmlDsig(rawSig, fieldByteLen)
        } else {
            rawSig
        }
        val sigValueB64 = Base64.getEncoder().encodeToString(xmlSigBytes)

        return assembleDocument(signedPropsDigestB64 = signedPropsDigestB64, signatureValueB64 = sigValueB64)
            .toByteArray(Charsets.UTF_8)
    }

    private fun resolveSigningAlgorithms(key: PrivateKey): Triple<String, String, Boolean> = when (key.algorithm.uppercase()) {
        "RSA" -> Triple("http://www.w3.org/2001/04/xmldsig-more#rsa-sha256", "SHA256withRSA", false)
        "EC", "ECDSA" -> Triple("http://www.w3.org/2001/04/xmldsig-more#ecdsa-sha256", "SHA256withECDSA", true)
        else -> throw IllegalArgumentException("Unsupported signing key algorithm: ${key.algorithm}")
    }

    /** Converts JCA ASN.1 DER ECDSA signature into XMLDSig fixed-width `r || s` concatenation. */
    private fun ecdsaDerToXmlDsig(der: ByteArray, componentLength: Int): ByteArray {
        require(der.size >= 8 && der[0] == 0x30.toByte()) { "Invalid DER ECDSA signature" }
        var offset = 1
        val seqLenByte = der[offset++].toInt() and 0xFF
        if ((seqLenByte and 0x80) != 0) {
            offset += (seqLenByte and 0x7F)
        }
        fun readInt(): ByteArray {
            require(der[offset++] == 0x02.toByte()) { "Expected ASN.1 INTEGER in ECDSA signature" }
            val len = der[offset++].toInt() and 0xFF
            val raw = der.copyOfRange(offset, offset + len)
            offset += len
            val positive = BigInteger(1, raw).toByteArray()
            val out = ByteArray(componentLength)
            val srcStart = maxOf(0, positive.size - componentLength)
            val copyLen = minOf(positive.size, componentLength)
            System.arraycopy(positive, srcStart, out, componentLength - copyLen, copyLen)
            return out
        }
        val r = readInt()
        val s = readInt()
        return r + s
    }
}
