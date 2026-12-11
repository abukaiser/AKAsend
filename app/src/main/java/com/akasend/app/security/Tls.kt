package com.akasend.app.security

import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket

/**
 * TLS configuration shared by Wi-Fi (SSLSocket) and Bluetooth (SSLEngine).
 *
 * Only TLS 1.3 is enabled. On Android the provider is the platform's Conscrypt (BoringSSL),
 * which has TLS 1.3 enabled by default since Android 10 (API 29) — AKAsend's minimum SDK.
 * In JVM unit tests the JDK's SunJSSE provider is used with the same code.
 */
object Tls {
    const val TLS_1_3 = "TLSv1.3"

    fun serverContext(identity: TlsIdentity): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(arrayOf(identity.keyManager()), arrayOf(NoClientAuthTrustManager()), SecureRandom())
        }

    fun clientContext(expectedFingerprint: ByteArray): SSLContext =
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(PinnedTrustManager(expectedFingerprint)), SecureRandom())
        }

    private fun restrict(supported: Array<String>): Array<String> {
        if (TLS_1_3 !in supported) throw javax.net.ssl.SSLException("TLS 1.3 is not available on this device")
        return arrayOf(TLS_1_3)
    }

    fun configure(socket: SSLSocket, client: Boolean): SSLSocket = socket.apply {
        enabledProtocols = restrict(supportedProtocols)
        useClientMode = client
        if (!client) { needClientAuth = false; wantClientAuth = false }
    }

    fun configure(engine: SSLEngine, client: Boolean): SSLEngine = engine.apply {
        enabledProtocols = restrict(supportedProtocols)
        useClientMode = client
        if (!client) { needClientAuth = false; wantClientAuth = false }
    }
}
