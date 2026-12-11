package com.akasend.app

import com.akasend.app.security.SelfSignedCertificate
import com.akasend.app.security.Tls
import com.akasend.app.security.TlsIdentity
import com.akasend.app.transport.SecureChannel
import com.akasend.app.transport.SslEngineStreams
import com.akasend.app.transport.TlsSocketChannel
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

object TestSupport {
    val identity: TlsIdentity by lazy {
        val kp = SelfSignedCertificate.generateKeyPair()
        TlsIdentity(kp.private, SelfSignedCertificate.create(kp), "test")
    }

    fun otherIdentity(): TlsIdentity {
        val kp = SelfSignedCertificate.generateKeyPair()
        return TlsIdentity(kp.private, SelfSignedCertificate.create(kp), "test")
    }

    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    /** Raw loopback TCP pair: (server side, client side). */
    fun socketPair(): Pair<Socket, Socket> {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { ss ->
            val accepted = pool.submit(Callable { ss.accept() })
            val client = Socket(InetAddress.getLoopbackAddress(), ss.localPort)
            return accepted.get(5, TimeUnit.SECONDS) to client
        }
    }

    /**
     * TLS pair over loopback. [engine] = true uses the SSLEngine stream adapter (Bluetooth path),
     * false uses SSLSocket (Wi-Fi path). Throws if the client rejects the server.
     */
    fun tlsPair(server: TlsIdentity, pin: ByteArray, engine: Boolean): Pair<SecureChannel, SecureChannel> {
        val (s, c) = socketPair()
        return if (engine) {
            val sf = pool.submit(Callable {
                val e = Tls.configure(Tls.serverContext(server).createSSLEngine(), client = false)
                SslEngineStreams.open(e, s.getInputStream(), s.getOutputStream()) { s.close() } as SecureChannel
            })
            val ce = Tls.configure(Tls.clientContext(pin).createSSLEngine(), client = true)
            val client = try {
                SslEngineStreams.open(ce, c.getInputStream(), c.getOutputStream()) { c.close() }
            } catch (e: Exception) {
                s.close(); throw e
            }
            sf.get(10, TimeUnit.SECONDS) to client
        } else {
            val sf = pool.submit(Callable {
                val ss = Tls.serverContext(server).socketFactory.createSocket(s, null, s.port, true) as SSLSocket
                Tls.configure(ss, client = false)
                ss.startHandshake()
                TlsSocketChannel(ss) as SecureChannel
            })
            val cs = Tls.clientContext(pin).socketFactory.createSocket(c, "127.0.0.1", c.port, true) as SSLSocket
            Tls.configure(cs, client = true)
            try {
                cs.startHandshake()
            } catch (e: Exception) {
                s.close(); throw e
            }
            sf.get(10, TimeUnit.SECONDS) to TlsSocketChannel(cs)
        }
    }

    fun <T> async(block: () -> T) = pool.submit(Callable { block() })
}
