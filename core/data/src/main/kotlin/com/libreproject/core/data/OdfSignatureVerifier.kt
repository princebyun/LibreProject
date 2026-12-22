package com.libreproject.core.data

import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.ZipReadLimits
import com.libreproject.core.model.X509CertificateSummary
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.Signature
import java.security.cert.CertPathValidator
import java.security.cert.CertificateFactory
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64

/**
 * Verifies the XMLDSig / XAdES signatures of an ODF package (`META-INF/documentsignatures.xml`):
 * reference digests (Inclusive/Exclusive C14N for same-document `#id` references), the signature
 * value, the XAdES certificate binding, the certificate chain and package coverage.
 */
internal object OdfSignatureVerifier {

    const val SIGNATURES_ENTRY = "META-INF/documentsignatures.xml"

    private data class ParsedTransform(
        val algorithm: String,
        val inclusivePrefixes: Set<String>,
    )

    private data class ParsedReference(
        val rawUri: String,
        val digestMethodAlgorithm: String?,
        val digestValue: String,
        val transforms: List<ParsedTransform>,
    )

    data class SignatureDocumentEvaluation(
        val summaries: List<X509CertificateSummary>,
        val allDigestsValid: Boolean,
        val cryptographicSignatureVerified: Boolean,
        val signatureValueTampered: Boolean,
        val allPayloadEntriesCovered: Boolean,
    )

    fun evaluateDocumentSignatures(
        doc: Document,
        archiveFile: File,
        entryNames: Set<String>,
        trustAnchorsProvider: () -> Set<TrustAnchor>,
    ): SignatureDocumentEvaluation {
        val signatureElements = findElementsByLocalName(doc.documentElement, "Signature")
        if (signatureElements.isEmpty()) {
            return SignatureDocumentEvaluation(
                summaries = emptyList(),
                allDigestsValid = false,
                cryptographicSignatureVerified = false,
                signatureValueTampered = false,
                allPayloadEntriesCovered = false,
            )
        }

        val idIndex = buildElementIdIndex(doc.documentElement)
        val parsedPerSignature = signatureElements.map { sigEl ->
            val signedInfoEl = firstDirectChild(sigEl, "SignedInfo")
            val refs = signedInfoEl?.let(::parseDomReferences).orEmpty()
            Triple(sigEl, signedInfoEl, refs)
        }

        val packageUrisNeeded = parsedPerSignature.flatMap { (_, _, refs) -> refs }
            .filterNot { it.rawUri.startsWith("#") }
            .mapTo(HashSet()) { decodeUriPath(it.rawUri) }

        val referencedEntries = if (packageUrisNeeded.isEmpty()) {
            emptyMap()
        } else {
            runCatching {
                BoundedZipReader.readFilteredEntries(archiveFile, ZipReadLimits.PACKAGE_LIMITS) { name ->
                    name in packageUrisNeeded
                }
            }.getOrDefault(emptyMap())
        }

        var totalReferences = 0
        var allDigestsValid = true
        val coveredPackageEntries = HashSet<String>()

        for ((_, _, refs) in parsedPerSignature) {
            if (refs.isEmpty()) {
                allDigestsValid = false
                continue
            }
            for (ref in refs) {
                totalReferences += 1
                val digestAlgo = resolveDigestAlgorithm(ref.digestMethodAlgorithm)
                if (digestAlgo == null) {
                    allDigestsValid = false
                    continue
                }
                val targetBytes: ByteArray? = if (ref.rawUri.startsWith("#")) {
                    val fragmentId = ref.rawUri.removePrefix("#")
                    val targetEl = idIndex[fragmentId]
                    if (targetEl == null) {
                        null
                    } else {
                        val c14nTransform = ref.transforms.lastOrNull { isC14nAlgorithm(it.algorithm) }
                        XmlDsigCanonicalizer.canonicalize(
                            element = targetEl,
                            algorithmUri = c14nTransform?.algorithm ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
                            inclusivePrefixes = c14nTransform?.inclusivePrefixes ?: emptySet(),
                        )
                    }
                } else {
                    val decodedPath = decodeUriPath(ref.rawUri)
                    referencedEntries[decodedPath]?.also {
                        // Track verified entry after digest check below
                    }
                }
                if (targetBytes == null) {
                    allDigestsValid = false
                    continue
                }
                val actualDigest = Base64.getEncoder().encodeToString(digest(targetBytes, digestAlgo))
                if (actualDigest != ref.digestValue) {
                    allDigestsValid = false
                } else if (!ref.rawUri.startsWith("#")) {
                    coveredPackageEntries += decodeUriPath(ref.rawUri)
                }
            }
        }
        if (totalReferences == 0) allDigestsValid = false

        val factory = runCatching { CertificateFactory.getInstance("X.509") }.getOrNull()
        val iso = DateTimeFormatter.ISO_INSTANT
        val anchors = runCatching { trustAnchorsProvider() }.getOrDefault(emptySet())

        val x509Summaries = mutableListOf<X509CertificateSummary>()
        val fallbackSummaries = mutableListOf<X509CertificateSummary>()
        var allCryptoVerified = true
        var anyCryptoTampered = false

        parsedPerSignature.forEach { (sigEl, signedInfoEl, _) ->
            val certElements = findElementsByLocalName(sigEl, "X509Certificate")
            val certs = if (factory != null) {
                certElements.mapNotNull { el ->
                    runCatching {
                        val der = Base64.getMimeDecoder().decode(el.textContent.trim())
                        factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
                    }.getOrNull()
                }
            } else {
                emptyList()
            }

            if (certs.isEmpty()) {
                fallbackSummaries += parseLibreSummaries(sigEl)
                allCryptoVerified = false
                return@forEach
            }

            val leaf = certs.first()
            val chainTrusted = verifyCertificateChain(certs, anchors)

            val sigValueEl = firstDirectChild(sigEl, "SignatureValue")
            val sigValueRaw = sigValueEl?.textContent?.trim()
            val sigMethodEl = signedInfoEl?.let { firstDirectChild(it, "SignatureMethod") }
            val sigMethodAlg = sigMethodEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val c14nEl = signedInfoEl?.let { firstDirectChild(it, "CanonicalizationMethod") }
            val c14nAlg = c14nEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val c14nPrefixes = c14nEl?.let(::extractInclusivePrefixes).orEmpty()

            val cryptoVerified = if (signedInfoEl != null && !sigValueRaw.isNullOrEmpty()) {
                val c14nBytes = XmlDsigCanonicalizer.canonicalize(
                    element = signedInfoEl,
                    algorithmUri = c14nAlg ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
                    inclusivePrefixes = c14nPrefixes,
                )
                // Only the SignedInfo element whose references were digest-checked above may carry the
                // signature. (Verifying some other SignedInfo text found in the file, e.g. one hidden in
                // a comment, would let a re-pointed SignedInfo pass as signed.)
                val verified = verifyCryptographicSignature(leaf, c14nBytes, sigValueRaw, sigMethodAlg)
                val xadesCertOk = verifyXadesSigningCertificate(sigEl, leaf)
                if (!verified || !xadesCertOk) anyCryptoTampered = true
                verified && xadesCertOk
            } else {
                false
            }
            if (!cryptoVerified) allCryptoVerified = false

            val fingerprint = sha256(leaf.encoded).joinToString(":") { "%02X".format(it) }
            x509Summaries += X509CertificateSummary(
                subjectDn = leaf.subjectX500Principal.name,
                issuerDn = leaf.issuerX500Principal.name,
                serialHex = leaf.serialNumber.toString(16).uppercase(),
                validFromIso = iso.format(leaf.notBefore.toInstant().atOffset(ZoneOffset.UTC)),
                validUntilIso = iso.format(leaf.notAfter.toInstant().atOffset(ZoneOffset.UTC)),
                sha256Fingerprint = fingerprint,
                isTrusted = chainTrusted && cryptoVerified,
            )
        }

        val summaries = if (x509Summaries.isNotEmpty()) x509Summaries else fallbackSummaries
        val requiredPayloadEntries = entryNames.filter { isRequiredSignedEntry(it) }
        val allPayloadCovered = requiredPayloadEntries.all { it in coveredPackageEntries }

        return SignatureDocumentEvaluation(
            summaries = summaries,
            allDigestsValid = allDigestsValid,
            cryptographicSignatureVerified = x509Summaries.isNotEmpty() && allCryptoVerified,
            signatureValueTampered = anyCryptoTampered,
            allPayloadEntriesCovered = allPayloadCovered,
        )
    }

    private fun parseDomReferences(signedInfoEl: Element): List<ParsedReference> {
        val result = ArrayList<ParsedReference>()
        val children = signedInfoEl.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) != "Reference") continue
            val uri = child.getAttribute("URI").trim()
            if (uri.isEmpty()) continue
            val digestMethodEl = firstDirectChild(child, "DigestMethod")
            val digestValueEl = firstDirectChild(child, "DigestValue")
            val digestValue = digestValueEl?.textContent?.replace(Regex("\\s+"), "").orEmpty()
            if (digestValue.isEmpty()) continue
            val digestMethodAlg = digestMethodEl?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }
            val transformsEl = firstDirectChild(child, "Transforms")
            val transforms = if (transformsEl != null) {
                directChildren(transformsEl, "Transform").mapNotNull { tEl ->
                    val alg = tEl.getAttribute("Algorithm").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    ParsedTransform(algorithm = alg, inclusivePrefixes = extractInclusivePrefixes(tEl))
                }
            } else {
                emptyList()
            }
            result += ParsedReference(
                rawUri = uri,
                digestMethodAlgorithm = digestMethodAlg,
                digestValue = digestValue,
                transforms = transforms,
            )
        }
        return result
    }

    /**
     * Verifies XAdES `SigningCertificate` / `SigningCertificateV2` `<CertDigest>` binding against
     * [leafCert] when present in `<Signature>`. Returns `true` when no XAdES cert binding exists.
     */
    private fun verifyXadesSigningCertificate(sigEl: Element, leafCert: X509Certificate): Boolean {
        val containers = findElementsByLocalName(sigEl, "SigningCertificate") +
            findElementsByLocalName(sigEl, "SigningCertificateV2")
        if (containers.isEmpty()) return true
        val certDigests = containers.flatMap { findElementsByLocalName(it, "CertDigest") }
        if (certDigests.isEmpty()) return true
        val leafDer = leafCert.encoded
        return certDigests.any { certDigestEl ->
            val algUri = firstDirectChild(certDigestEl, "DigestMethod")?.getAttribute("Algorithm")?.trim()
            val expectedB64 = firstDirectChild(certDigestEl, "DigestValue")
                ?.textContent?.replace(Regex("\\s+"), "").orEmpty()
            val jcaAlg = resolveDigestAlgorithm(algUri) ?: return@any false
            if (expectedB64.isEmpty()) return@any false
            val actualB64 = Base64.getEncoder().encodeToString(digest(leafDer, jcaAlg))
            actualB64 == expectedB64
        }
    }

    /**
     * Parses local `<libre:X509Summary>` elements for display metadata only.
     * Intentionally ignores any document-supplied `trusted="..."` attribute: trust can NEVER be
     * asserted by untrusted XML inside the document itself.
     */
    private fun parseLibreSummaries(sigEl: Element): List<X509CertificateSummary> =
        findElementsByLocalName(sigEl, "X509Summary").map { el ->
            X509CertificateSummary(
                subjectDn = el.getAttribute("subject"),
                issuerDn = el.getAttribute("issuer"),
                serialHex = el.getAttribute("serial"),
                validFromIso = el.getAttribute("validFrom"),
                validUntilIso = el.getAttribute("validUntil"),
                sha256Fingerprint = el.getAttribute("sha256"),
                isTrusted = false,
            )
        }

    private fun extractInclusivePrefixes(el: Element): Set<String> {
        val nsEl = firstDirectChild(el, "InclusiveNamespaces") ?: return emptySet()
        val list = nsEl.getAttribute("PrefixList").trim()
        if (list.isEmpty()) return emptySet()
        return list.split(Regex("\\s+")).mapNotNull { token ->
            when {
                token == "#default" -> ""
                token.isNotEmpty() -> token
                else -> null
            }
        }.toSet()
    }

    private fun buildElementIdIndex(root: Element?): Map<String, Element> {
        if (root == null) return emptyMap()
        val map = HashMap<String, Element>()
        fun walk(el: Element) {
            val id = el.getAttribute("Id").ifEmpty {
                el.getAttribute("ID").ifEmpty { el.getAttribute("id") }
            }
            if (id.isNotEmpty()) map.putIfAbsent(id, el)
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) walk(child as Element)
            }
        }
        walk(root)
        return map
    }

    private fun findElementsByLocalName(root: Element?, targetLocalName: String): List<Element> {
        if (root == null) return emptyList()
        val out = ArrayList<Element>()
        fun walk(el: Element) {
            if (localNameOf(el) == targetLocalName) out += el
            val children = el.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child.nodeType == Node.ELEMENT_NODE) walk(child as Element)
            }
        }
        walk(root)
        return out
    }

    private fun directChildren(parent: Element, targetLocalName: String): List<Element> {
        val out = ArrayList<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == targetLocalName) out += child
        }
        return out
    }

    private fun firstDirectChild(parent: Element, targetLocalName: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) == targetLocalName) return child
        }
        return null
    }

    private fun localNameOf(el: Element): String =
        el.localName ?: el.nodeName.substringAfter(':')

    private fun isC14nAlgorithm(algorithmUri: String): Boolean =
        algorithmUri.contains("c14n", ignoreCase = true)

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
        signedInfoBytes: ByteArray,
        signatureValueB64: String,
        signatureMethodAlgorithm: String?,
    ): Boolean {
        val jcaAlgorithm = resolveSignatureAlgorithm(signatureMethodAlgorithm, leafCert.publicKey.algorithm)
            ?: return false
        return runCatching {
            val sigBytes = Base64.getMimeDecoder().decode(signatureValueB64)
            val verifier = Signature.getInstance(jcaAlgorithm)
            verifier.initVerify(leafCert.publicKey)
            verifier.update(signedInfoBytes)
            verifier.verify(sigBytes)
        }.getOrDefault(false)
    }

    fun sha256(bytes: ByteArray): ByteArray = digest(bytes, "SHA-256")

    private fun digest(bytes: ByteArray, algorithm: String): ByteArray =
        MessageDigest.getInstance(algorithm).digest(bytes)

    /** Percent-decodes RFC 3986 UTF-8 URI paths without corrupting literal `+` characters. */
    private fun decodeUriPath(uri: String): String {
        val stripped = uri.removePrefix("./").removePrefix("/")
        if ('%' !in stripped) return stripped
        val out = ByteArrayOutputStream(stripped.length)
        var i = 0
        while (i < stripped.length) {
            if (stripped[i] == '%' && i + 2 < stripped.length) {
                val hi = Character.digit(stripped[i + 1], 16)
                val lo = Character.digit(stripped[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            val chBytes = stripped[i].toString().toByteArray(Charsets.UTF_8)
            out.write(chBytes)
            i += 1
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun encodeUriPath(path: String): String {
        val sb = StringBuilder(path.length)
        for (ch in path) {
            if (ch == ' ' || ch == '#' || ch == '%' || ch == '?' || ch.code > 0x7E) {
                for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                    sb.append("%%%02X".format(b.toInt() and 0xFF))
                }
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun isRequiredSignedEntry(name: String): Boolean =
        name != OdfPackage.MIMETYPE_ENTRY && !name.startsWith("META-INF/")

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

    fun trimLeadingXmlPrologWhitespace(bytes: ByteArray): ByteArray {
        var start = 0
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            start = 3
        }
        while (start < bytes.size) {
            val b = bytes[start].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\r'.code || b == '\n'.code) {
                start += 1
            } else {
                break
            }
        }
        return if (start == 0) bytes else bytes.copyOfRange(start, bytes.size)
    }
}
