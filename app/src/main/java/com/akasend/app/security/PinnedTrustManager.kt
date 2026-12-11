package com.akasend.app.security

import android.annotation.SuppressLint
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedTrustManager

/** Raised when the receiver presents a certificate other than the one scanned from its QR code. */
class FingerprintMismatchException : CertificateException("Receiver certificate does not match the scanned code")

/**
 * Trust manager used by the sender. It authenticates the receiver *only* by the SHA-256
 * fingerprint of its leaf certificate, which the sender obtained out of band from the QR code.
 * The check runs inside the TLS handshake, so no application data (and no file metadata) is
 * ever exchanged with a peer that fails it. There is no fallback path.
 *
 * Possession of the matching private key is proven by the TLS 1.3 CertificateVerify message,
 * which the TLS implementation validates against the public key in this pinned certificate.
 */
@SuppressLint("CustomX509TrustManager") // Intentional: strict pinning, see class docs; it never trusts more than one exact certificate.
class PinnedTrustManager(expectedFingerprint: ByteArray) : X509ExtendedTrustManager() {
    private val expected = expectedFingerprint.copyOf()

    init {
        require(expected.size == 32) { "SHA-256 fingerprint required" }
    }

    private fun verify(chain: Array<out X509Certificate>?) {
        if (chain.isNullOrEmpty()) throw CertificateException("No certificate presented")
        if (!Fingerprint.matches(expected, Fingerprint.of(chain[0]))) throw FingerprintMismatchException()
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = verify(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = verify(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = verify(chain)

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = reject()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = reject()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = reject()

    private fun reject(): Nothing = throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/** Server-side trust manager: AKAsend does not use client certificates; senders authenticate with the invitation token. */
@SuppressLint("CustomX509TrustManager") // Rejects everything; only satisfies SSLContext.init.
class NoClientAuthTrustManager : X509ExtendedTrustManager() {
    private fun reject(): Nothing = throw CertificateException("Not used")
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = reject()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = reject()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = reject()
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = reject()
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = reject()
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = reject()
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
