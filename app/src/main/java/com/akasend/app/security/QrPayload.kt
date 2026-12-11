package com.akasend.app.security

import com.akasend.app.protocol.Limits
import java.util.Base64

enum class TransportKind(val code: String) { WIFI("w"), BLUETOOTH("b") }

/**
 * Versioned, strictly parsed QR payload. It is a temporary secret: it carries the invitation
 * token, so it is never logged or stored in history.
 *
 *   Wi-Fi:     akasend1;w;<ipv4>;<port>;<token b64url>;<fingerprint b64url>
 *   Bluetooth: akasend1;b;<token b64url>;<fingerprint b64url>
 *
 * Only what is needed to connect and verify is included: no names, no MAC addresses.
 */
sealed class QrPayload(val token: ByteArray, val fingerprint: ByteArray) {
    abstract val transport: TransportKind

    class Wifi(val host: String, val port: Int, token: ByteArray, fingerprint: ByteArray) : QrPayload(token, fingerprint) {
        override val transport = TransportKind.WIFI
        override fun toString() = "QrPayload.Wifi(port=$port, <secret fields redacted>)"
    }

    class Bluetooth(token: ByteArray, fingerprint: ByteArray) : QrPayload(token, fingerprint) {
        override val transport = TransportKind.BLUETOOTH
        override fun toString() = "QrPayload.Bluetooth(<secret fields redacted>)"
    }

    fun encode(): String {
        val t = b64(token)
        val f = b64(fingerprint)
        return when (this) {
            is Wifi -> "$PREFIX;w;$host;$port;$t;$f"
            is Bluetooth -> "$PREFIX;b;$t;$f"
        }
    }

    companion object {
        const val PREFIX = "akasend1"
        private const val MAX_LENGTH = 200
        private val IPV4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")
        private val B64URL = Regex("^[A-Za-z0-9_-]+$")
        private val PORT = Regex("^[1-9]\\d{3,4}$")

        private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

        private fun unb64(s: String, expectedBytes: Int): ByteArray? {
            if (!B64URL.matches(s)) return null
            val bytes = try { Base64.getUrlDecoder().decode(s) } catch (_: IllegalArgumentException) { return null }
            if (bytes.size != expectedBytes || b64(bytes) != s) return null // canonical encoding only
            return bytes
        }

        /** Returns null for anything that is not an exact, well-formed AKAsend v1 payload. */
        fun parse(raw: String): QrPayload? {
            if (raw.length > MAX_LENGTH) return null
            val parts = raw.split(';')
            if (parts.size < 2 || parts[0] != PREFIX) return null
            return when (parts[1]) {
                "w" -> {
                    if (parts.size != 6) return null
                    val host = parts[2]
                    if (!IPV4.matches(host)) return null
                    if (!PORT.matches(parts[3])) return null
                    val port = parts[3].toInt()
                    if (port !in 1024..65535) return null
                    val token = unb64(parts[4], Limits.TOKEN_BYTES) ?: return null
                    val fp = unb64(parts[5], Limits.FINGERPRINT_BYTES) ?: return null
                    Wifi(host, port, token, fp)
                }
                "b" -> {
                    if (parts.size != 4) return null
                    val token = unb64(parts[2], Limits.TOKEN_BYTES) ?: return null
                    val fp = unb64(parts[3], Limits.FINGERPRINT_BYTES) ?: return null
                    Bluetooth(token, fp)
                }
                else -> null
            }
        }

        /** True if [raw] looks like an AKAsend code of a different (future) version. */
        fun isOtherVersion(raw: String): Boolean = raw.startsWith("akasend") && !raw.startsWith("$PREFIX;")
    }
}
