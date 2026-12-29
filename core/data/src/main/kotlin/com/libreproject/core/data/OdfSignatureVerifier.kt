package com.libreproject.core.data

import com.libreproject.core.common.BoundedInputStream
import com.libreproject.core.common.BoundedZipReader
import com.libreproject.core.common.OdfPackage
import com.libreproject.core.common.XmlText
import com.libreproject.core.common.ZipLimitExceededException
import com.libreproject.core.model.SignatureState
import com.libreproject.core.model.X509CertificateSummary
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.SAXException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.math.BigInteger
import java.security.DigestOutputStream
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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * Verifies the XMLDSig / XAdES signatures of an ODF package (`META-INF/documentsignatures.xml`),
 * each on its own: reference digests, the signature value, the XAdES certificate binding, the
 * certificate chain, and whether that signature covers the whole document.
 *
 * Package entries are hashed as a stream, so their size does not matter for memory.
 */
internal object OdfSignatureVerifier {

    const val SIGNATURES_ENTRY = "META-INF/documentsignatures.xml"

    /** Decompressed bytes hashed for one document; beyond it the signature stays unverified. */
    const val MAX_DIGESTED_BYTES = 1024L * 1024L * 1024L

    /** From the best result to the worst: a document is as good as its worst signature. */
    private val SEVERITY = listOf(
        SignatureState.VALID,
        SignatureState.PARTIAL,
        SignatureState.UNTRUSTED_CERT,
        SignatureState.UNVERIFIABLE,
        SignatureState.INVALID,
    )

    class Verdict(val state: SignatureState, val signers: List<X509CertificateSummary> = emptyList())

    fun verify(
        archive: File,
        signaturesXml: ByteArray,
        trustAnchorsProvider: () -> Set<TrustAnchor>,
        maxDigestedBytes: Long = MAX_DIGESTED_BYTES,
    ): Verdict {
        val doc = runCatching { XmlText.parseDocument(trimLeadingXmlPrologWhitespace(signaturesXml)) }.getOrNull()
            ?: return Verdict(SignatureState.INVALID)
        val signatures = directChildren(doc.documentElement, "Signature")
        if (signatures.isEmpty()) return Verdict(SignatureState.INVALID)
        return ZipFile(archive).use { zip ->
            val entries = BoundedZipReader.listEntries(zip)
            // With two entries of one name, the one hashed here may not be the one that gets opened.
            if (entries.distinctBy { it.name }.size != entries.size) return Verdict(SignatureState.INVALID)
            val context = Context(
                digests = EntryDigests(zip, entries, maxDigestedBytes),
                requiredEntries = entries.map { it.name }.filter(::isRequiredSignedEntry),
                elementsById = buildElementIdIndex(doc.documentElement),
                trustAnchors = runCatching { trustAnchorsProvider() }.getOrDefault(emptySet()),
            )
            val verdicts = signatures.map { verifySignature(it, context) }
            Verdict(
                state = verdicts.map { it.state }.maxBy(SEVERITY::indexOf),
                signers = verdicts.flatMap { it.signers },
            )
        }
    }

    private class Context(
        val digests: EntryDigests,
        val requiredEntries: List<String>,
        val elementsById: Map<String, Element>,
        val trustAnchors: Set<TrustAnchor>,
    )

    private class ParsedTransform(
        val algorithm: String,
        val inclusivePrefixes: Set<String>,
    )

    private class ParsedReference(
        val rawUri: String,
        val digestMethodAlgorithm: String?,
        val digestValue: String,
        val transforms: List<ParsedTransform>,
    ) {
        val isPackageEntry: Boolean get() = !rawUri.startsWith("#")
    }

    private enum class ReferenceCheck { MATCH, MISMATCH, UNVERIFIABLE }

    private fun verifySignature(sigEl: Element, context: Context): Verdict {
        val signedInfoEl = firstDirectChild(sigEl, "SignedInfo")
        val references = signedInfoEl?.let(::parseDomReferences).orEmpty()
        val checks = references.map { checkReference(it, context) }
        val usesWeakDigest = references.any { resolveDigestAlgorithm(it.digestMethodAlgorithm) == "SHA-1" }
        val covered = references.zip(checks)
            .filter { (reference, check) -> reference.isPackageEntry && check == ReferenceCheck.MATCH }
            .mapTo(HashSet()) { (reference, _) -> decodeUriPath(reference.rawUri) }
        val isPartial = !covered.containsAll(context.requiredEntries)
        val certs = readCertificates(sigEl)
        if (certs.isEmpty()) {
            // This app's own integrity record, or a kind of signature (OpenPGP) not supported here.
            val localSigners = parseLibreSummaries(sigEl)
            val state = when {
                references.isEmpty() || ReferenceCheck.MISMATCH in checks -> SignatureState.INVALID
                ReferenceCheck.UNVERIFIABLE in checks -> SignatureState.UNVERIFIABLE
                localSigners.isNotEmpty() -> SignatureState.UNTRUSTED_CERT
                findElementsByLocalName(sigEl, "PGPData").isNotEmpty() -> SignatureState.UNVERIFIABLE
                else -> SignatureState.INVALID
            }
            return Verdict(
                state = state,
                signers = localSigners.map {
                    it.copy(
                        isPartialCoverage = isPartial,
                        isWeakAlgorithm = usesWeakDigest,
                        verdictState = state,
                    )
                },
            )
        }

        val value = checkSignatureValue(sigEl, signedInfoEl, certs)
        val signer = value.signer ?: findLeaf(certs)
        val usesWeakAlgorithm = value.usesSha1 || usesWeakDigest
        val signingPurposeValid = isValidSigningCertificate(signer)
        val trusted = value.check == ReferenceCheck.MATCH &&
            !usesWeakAlgorithm &&
            signingPurposeValid &&
            verifyCertificateChain(orderChain(signer, certs), context.trustAnchors)
        val state = when {
            references.isEmpty() || ReferenceCheck.MISMATCH in checks || value.check == ReferenceCheck.MISMATCH ->
                SignatureState.INVALID
            ReferenceCheck.UNVERIFIABLE in checks || value.check == ReferenceCheck.UNVERIFIABLE ->
                SignatureState.UNVERIFIABLE
            // Before the signer: "the content is unchanged" must not be said of parts nobody signed.
            isPartial -> SignatureState.PARTIAL
            !trusted -> SignatureState.UNTRUSTED_CERT
            else -> SignatureState.VALID
        }
        return Verdict(
            state = state,
            signers = listOf(
                summaryOf(
                    cert = signer,
                    trusted = trusted,
                    isPartialCoverage = isPartial,
                    isWeakAlgorithm = usesWeakAlgorithm,
                    isSigningPurposeValid = signingPurposeValid,
                    verdictState = state,
                ),
            ),
        )
    }

    /**
     * Only algorithms and transforms known here count as checked: skipping an unknown transform
     * would hash other bytes than the signer did and report an intact document as altered.
     */
    private fun checkReference(reference: ParsedReference, context: Context): ReferenceCheck {
        val digestAlgorithm = resolveDigestAlgorithm(reference.digestMethodAlgorithm) ?: return ReferenceCheck.UNVERIFIABLE
        if (reference.transforms.any { !XmlDsigCanonicalizer.isSupported(it.algorithm) } || reference.transforms.size > 1) {
            return ReferenceCheck.UNVERIFIABLE
        }
        val c14n = reference.transforms.singleOrNull()
        val actual = if (reference.isPackageEntry) {
            when (val outcome = context.digests.of(decodeUriPath(reference.rawUri), digestAlgorithm, c14n)) {
                is DigestOutcome.Digest -> outcome.base64
                DigestOutcome.Unreadable -> return ReferenceCheck.MISMATCH
                DigestOutcome.TooLarge -> return ReferenceCheck.UNVERIFIABLE
            }
        } else {
            val target = context.elementsById[reference.rawUri.removePrefix("#")] ?: return ReferenceCheck.MISMATCH
            val canonical = XmlDsigCanonicalizer.canonicalize(
                element = target,
                algorithmUri = c14n?.algorithm ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0,
                inclusivePrefixes = c14n?.inclusivePrefixes.orEmpty(),
            )
            Base64.getEncoder().encodeToString(digest(canonical, digestAlgorithm))
        }
        return if (actual == reference.digestValue) ReferenceCheck.MATCH else ReferenceCheck.MISMATCH
    }

    private sealed interface DigestOutcome {
        class Digest(val base64: String) : DigestOutcome

        /** Missing, damaged, or not the XML its transform expects. */
        data object Unreadable : DigestOutcome
        data object TooLarge : DigestOutcome
    }

    /** Hashes package entries, each (entry, algorithm, transform) once, within one byte budget. */
    private class EntryDigests(private val zip: ZipFile, entries: List<ZipEntry>, private var remainingBytes: Long) {
        private val byName = entries.associateBy { it.name }
        private val cache = HashMap<List<Any?>, DigestOutcome>()

        fun of(path: String, algorithm: String, c14n: ParsedTransform?): DigestOutcome {
            val entry = byName[path] ?: return DigestOutcome.Unreadable
            return cache.getOrPut(listOf(path, algorithm, c14n?.algorithm, c14n?.inclusivePrefixes)) {
                val sink = MessageDigest.getInstance(algorithm)
                try {
                    BoundedInputStream(zip.getInputStream(entry), remainingBytes, path).use { input ->
                        try {
                            val output = DigestOutputStream(DiscardingOutputStream, sink)
                            if (c14n == null) {
                                input.copyTo(output)
                            } else {
                                XmlDsigCanonicalizer.canonicalizeDocument(input, output, c14n.algorithm, c14n.inclusivePrefixes)
                            }
                        } finally {
                            remainingBytes -= input.readBytes
                        }
                    }
                    DigestOutcome.Digest(Base64.getEncoder().encodeToString(sink.digest()))
                } catch (_: ZipLimitExceededException) {
                    DigestOutcome.TooLarge
                } catch (_: IOException) {
                    DigestOutcome.Unreadable
                } catch (_: SAXException) {
                    DigestOutcome.Unreadable
                }
            }
        }
    }

    private object DiscardingOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    /** Base64 SHA-256 of [entry] as it is, for signing. */
    fun sha256Of(zip: ZipFile, entry: ZipEntry): String {
        val sink = MessageDigest.getInstance("SHA-256")
        BoundedInputStream(zip.getInputStream(entry), MAX_DIGESTED_BYTES, entry.name).use {
            it.copyTo(DigestOutputStream(DiscardingOutputStream, sink))
        }
        return Base64.getEncoder().encodeToString(sink.digest())
    }

    private fun readCertificates(sigEl: Element): List<X509Certificate> {
        val factory = CertificateFactory.getInstance("X.509")
        return findElementsByLocalName(sigEl, "X509Certificate").take(MAX_CERTIFICATES).mapNotNull { el ->
            runCatching {
                val der = Base64.getMimeDecoder().decode(el.textContent.trim())
                factory.generateCertificate(ByteArrayInputStream(der)) as X509Certificate
            }.getOrNull()
        }
    }

    /** [signer]: the certificate whose key made the signature, once one was found. */
    private class ValueCheck(val check: ReferenceCheck, val signer: X509Certificate? = null, val usesSha1: Boolean = false)

    /**
     * Only the SignedInfo element whose references are digest-checked may carry the signature.
     * (Verifying some other SignedInfo text found in the file, e.g. one hidden in a comment, would
     * let a re-pointed SignedInfo pass as signed.)
     */
    private fun checkSignatureValue(sigEl: Element, signedInfoEl: Element?, certs: List<X509Certificate>): ValueCheck {
        val value = firstDirectChild(sigEl, "SignatureValue")?.textContent?.trim()
        if (signedInfoEl == null || value.isNullOrEmpty()) return ValueCheck(ReferenceCheck.MISMATCH)
        val method = algorithmOf(firstDirectChild(signedInfoEl, "SignatureMethod"))
        val c14nEl = firstDirectChild(signedInfoEl, "CanonicalizationMethod")
        val c14n = algorithmOf(c14nEl) ?: XmlDsigCanonicalizer.INCLUSIVE_C14N_1_0
        val candidates = certs.mapNotNull { cert ->
            resolveSignatureAlgorithm(method, cert.publicKey.algorithm)?.let { cert to it }
        }
        if (candidates.isEmpty() || !XmlDsigCanonicalizer.isSupported(c14n)) return ValueCheck(ReferenceCheck.UNVERIFIABLE)

        val signedBytes = XmlDsigCanonicalizer.canonicalize(signedInfoEl, c14n, c14nEl?.let(::extractInclusivePrefixes).orEmpty())
        // KeyInfo may list the chain in any order: the signer is the one whose key fits.
        val (signer, algorithm) = candidates.firstOrNull { (cert, algorithm) ->
            verifyCryptographicSignature(cert, signedBytes, value, algorithm)
        } ?: return ValueCheck(ReferenceCheck.MISMATCH)
        if (!verifyXadesSigningCertificate(sigEl, signer)) return ValueCheck(ReferenceCheck.MISMATCH, signer)
        return ValueCheck(ReferenceCheck.MATCH, signer, usesSha1 = algorithm.startsWith("SHA1"))
    }

    private fun summaryOf(
        cert: X509Certificate,
        trusted: Boolean,
        isPartialCoverage: Boolean,
        isWeakAlgorithm: Boolean,
        isSigningPurposeValid: Boolean,
        verdictState: SignatureState,
    ): X509CertificateSummary {
        val iso = DateTimeFormatter.ISO_INSTANT
        return X509CertificateSummary(
            subjectDn = cert.subjectX500Principal.name,
            issuerDn = cert.issuerX500Principal.name,
            serialHex = cert.serialNumber.toString(16).uppercase(),
            validFromIso = iso.format(cert.notBefore.toInstant().atOffset(ZoneOffset.UTC)),
            validUntilIso = iso.format(cert.notAfter.toInstant().atOffset(ZoneOffset.UTC)),
            sha256Fingerprint = digest(cert.encoded, "SHA-256").joinToString(":") { "%02X".format(it) },
            isTrusted = trusted,
            isPartialCoverage = isPartialCoverage,
            isWeakAlgorithm = isWeakAlgorithm,
            isLocalIntegrityRecord = false,
            isSigningPurposeValid = isSigningPurposeValid,
            verdictState = verdictState,
        )
    }

    /**
     * Checks that [cert]'s KeyUsage / ExtendedKeyUsage extensions (when present) actually authorize
     * digital/document signing instead of restricting the certificate to TLS server authentication.
     */
    private fun isValidSigningCertificate(cert: X509Certificate): Boolean {
        val keyUsage = runCatching { cert.keyUsage }.getOrNull()
        if (keyUsage != null) {
            val digitalSignature = keyUsage.getOrNull(0) == true
            val nonRepudiation = keyUsage.getOrNull(1) == true
            if (!digitalSignature && !nonRepudiation) return false
        }
        val eku = runCatching { cert.extendedKeyUsage }.getOrNull()
        if (!eku.isNullOrEmpty()) {
            if (eku.none { it in ALLOWED_SIGNING_EKU_OIDS }) return false
        }
        return true
    }

    /** The certificate that issued none of the others. */
    private fun findLeaf(certs: List<X509Certificate>): X509Certificate =
        certs.firstOrNull { cert -> certs.none { it !== cert && it.issuerX500Principal == cert.subjectX500Principal } }
            ?: certs.first()

    /** [leaf] followed by its issuers among [certs]; a root ending a chain is left to the trust anchors. */
    private fun orderChain(leaf: X509Certificate, certs: List<X509Certificate>): List<X509Certificate> {
        val chain = arrayListOf(leaf)
        while (true) {
            val issuer = certs.firstOrNull { it.subjectX500Principal == chain.last().issuerX500Principal && it !in chain } ?: break
            if (issuer.subjectX500Principal == issuer.issuerX500Principal) break
            chain += issuer
        }
        return chain
    }

    private fun verifyCertificateChain(chain: List<X509Certificate>, anchors: Set<TrustAnchor>): Boolean {
        if (anchors.isEmpty()) return false
        return runCatching {
            chain.forEach { it.checkValidity() }
            val certPath = CertificateFactory.getInstance("X.509").generateCertPath(chain)
            val params = PKIXParameters(anchors).apply {
                isRevocationEnabled = false
            }
            CertPathValidator.getInstance("PKIX").validate(certPath, params)
            true
        }.getOrDefault(false)
    }

    private fun verifyCryptographicSignature(
        cert: X509Certificate,
        signedInfoBytes: ByteArray,
        signatureValueB64: String,
        jcaAlgorithm: String,
    ): Boolean = runCatching {
        val raw = Base64.getMimeDecoder().decode(signatureValueB64)
        val verifier = Signature.getInstance(jcaAlgorithm)
        verifier.initVerify(cert.publicKey)
        verifier.update(signedInfoBytes)
        verifier.verify(if (jcaAlgorithm.endsWith("withECDSA")) ecdsaValueToDer(raw) else raw)
    }.getOrDefault(false)

    /** XMLDSig writes an ECDSA signature as `r` and `s` side by side; Java expects them as an ASN.1 sequence. */
    private fun ecdsaValueToDer(raw: ByteArray): ByteArray {
        require(raw.isNotEmpty() && raw.size % 2 == 0) { "Not an XMLDSig ECDSA value" }
        fun derInteger(bytes: ByteArray): ByteArray {
            val value = BigInteger(1, bytes).toByteArray()
            return byteArrayOf(0x02, value.size.toByte()) + value
        }
        val half = raw.size / 2
        val body = derInteger(raw.copyOfRange(0, half)) + derInteger(raw.copyOfRange(half, raw.size))
        // P-521 values pass 127 bytes, where the length takes a second byte.
        val length = if (body.size < 0x80) byteArrayOf(body.size.toByte()) else byteArrayOf(0x81.toByte(), body.size.toByte())
        return byteArrayOf(0x30) + length + body
    }

    private fun parseDomReferences(signedInfoEl: Element): List<ParsedReference> {
        val result = ArrayList<ParsedReference>()
        val children = signedInfoEl.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i) as? Element ?: continue
            if (localNameOf(child) != "Reference") continue
            val uri = child.getAttribute("URI").trim()
            val digestMethodEl = firstDirectChild(child, "DigestMethod")
            val digestValueEl = firstDirectChild(child, "DigestValue")
            val digestValue = digestValueEl?.textContent?.replace(Regex("\\s+"), "").orEmpty()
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
                isLocalIntegrityRecord = true,
                verdictState = SignatureState.UNTRUSTED_CERT,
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

    private fun algorithmOf(el: Element?): String? = el?.getAttribute("Algorithm")?.trim()?.takeIf { it.isNotEmpty() }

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

    /** The Java algorithm for a signature method made with a [keyAlgorithm] key; `null` if unknown or not that key's. */
    private fun resolveSignatureAlgorithm(algorithmUri: String?, keyAlgorithm: String): String? {
        val suffix = when (keyAlgorithm.uppercase()) {
            "RSA" -> "RSA"
            "EC" -> "ECDSA"
            else -> return null
        }
        if (algorithmUri == null) return "SHA256with$suffix"
        val hash = SIGNATURE_METHOD_REGEX.find(algorithmUri)
            ?.takeIf { it.groupValues[1].equals(suffix, ignoreCase = true) }
            ?.groupValues?.get(2) ?: return null
        return "SHA${hash}with$suffix"
    }

    private val SIGNATURE_METHOD_REGEX = Regex("#(rsa|ecdsa)-sha(1|256|384|512)$", RegexOption.IGNORE_CASE)
    private const val MAX_CERTIFICATES = 32
    private val ALLOWED_SIGNING_EKU_OIDS = setOf(
        "1.3.6.1.5.5.7.3.4", // emailProtection (S/MIME)
        "1.3.6.1.5.5.7.3.3", // codeSigning
        "1.3.6.1.5.5.7.3.36", // id-kp-documentSigning (RFC 9336)
        "1.3.6.1.4.1.311.10.3.12", // Microsoft Document Signing
        "1.2.840.113583.1.1.5", // Adobe Authentic Documents Trust
        "2.5.29.37.0", // anyExtendedKeyUsage
    )

    private fun trimLeadingXmlPrologWhitespace(bytes: ByteArray): ByteArray {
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
