package com.libreproject.core.data.testing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Minimal RFC 5280 DER X.509 v3 certificate generator for pure-JVM PKIX verification tests. */
object TestCertificates {
    fun generate(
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
