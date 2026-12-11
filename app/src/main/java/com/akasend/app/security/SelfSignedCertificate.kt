package com.akasend.app.security

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Minimal DER encoder for a self-signed ECDSA P-256 X.509 certificate.
 *
 * Used for the software identity fallback (and in JVM tests). On devices where Android Keystore
 * works with the platform TLS stack, the Keystore generates the certificate itself and this
 * class is not used. Validity dates are informational: peers authenticate the certificate
 * exclusively by its pinned SHA-256 fingerprint.
 */
object SelfSignedCertificate {
    private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)

    fun generateKeyPair(random: SecureRandom = SecureRandom()): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()

    fun create(keyPair: KeyPair, commonName: String = "AKAsend", now: Date = Date(), random: SecureRandom = SecureRandom()): X509Certificate {
        val serial = BigInteger(1, ByteArray(16).also(random::nextBytes)).setBit(126) // positive, non-zero
        val sigAlg = seq(oid(OID_ECDSA_SHA256))
        val name = seq(set(seq(oid(OID_COMMON_NAME), utf8(commonName))))
        val notBefore = Date(now.time - 24L * 3600 * 1000)
        val notAfter = Date(now.time + 20L * 365 * 24 * 3600 * 1000)
        val tbs = seq(
            tag(0xA0, integer(BigInteger.valueOf(2))), // v3
            integer(serial),
            sigAlg,
            name,
            seq(time(notBefore), time(notAfter)),
            name,
            keyPair.public.encoded, // SubjectPublicKeyInfo, already DER
        )
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private, random); update(tbs); sign()
        }
        val der = seq(tbs, sigAlg, bitString(signature))
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    // --- DER helpers ---------------------------------------------------------------------

    private fun tag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> { out.write(0x81); out.write(len) }
            len < 0x10000 -> { out.write(0x82); out.write(len ushr 8); out.write(len and 0xFF) }
            else -> { out.write(0x83); out.write(len ushr 16); out.write((len ushr 8) and 0xFF); out.write(len and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun concat(parts: Array<out ByteArray>) = ByteArrayOutputStream().apply { parts.forEach { write(it) } }.toByteArray()
    private fun seq(vararg parts: ByteArray) = tag(0x30, concat(parts))
    private fun set(vararg parts: ByteArray) = tag(0x31, concat(parts))
    private fun oid(encoded: ByteArray) = tag(0x06, encoded)
    private fun integer(v: BigInteger) = tag(0x02, v.toByteArray())
    private fun utf8(s: String) = tag(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun bitString(b: ByteArray) = tag(0x03, byteArrayOf(0) + b)

    private fun time(d: Date): ByteArray {
        val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toInt()
        return if (year < 2050) {
            tag(0x17, SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        } else {
            tag(0x18, SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d).toByteArray())
        }
    }
}
