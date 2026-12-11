package com.akasend.app.security

import java.security.MessageDigest
import java.security.cert.X509Certificate

object Fingerprint {
    fun of(certificate: X509Certificate): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded)

    /** Constant-time comparison. */
    fun matches(expected: ByteArray, actual: ByteArray): Boolean =
        expected.size == actual.size && MessageDigest.isEqual(expected, actual)

    /**
     * Short human-comparable code shown on both phones, e.g. "7F3A 91C2". It is a convenience
     * check only; the full 256-bit fingerprint from the QR code is what is enforced.
     */
    fun shortCode(fingerprint: ByteArray): String {
        val hex = fingerprint.take(4).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        return hex.substring(0, 4) + " " + hex.substring(4, 8)
    }
}
