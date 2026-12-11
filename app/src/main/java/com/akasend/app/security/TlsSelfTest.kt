package com.akasend.app.security

import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus

/**
 * Performs an in-memory TLS 1.3 handshake between a server using [identity] and a client that
 * pins [TlsIdentity.fingerprint]. Used on-device to confirm the platform TLS stack can sign with
 * the Android Keystore key before advertising it; if this fails, a software key is used instead.
 */
object TlsSelfTest {
    fun run(identity: TlsIdentity): Boolean = try {
        val server = Tls.configure(Tls.serverContext(identity).createSSLEngine(), client = false)
        val client = Tls.configure(Tls.clientContext(identity.fingerprint).createSSLEngine(), client = true)
        handshake(client, server)
    } catch (_: Exception) {
        false
    }

    private fun handshake(client: SSLEngine, server: SSLEngine): Boolean {
        val size = maxOf(client.session.packetBufferSize, server.session.packetBufferSize) * 4
        val c2s = ByteBuffer.allocate(size)
        val s2c = ByteBuffer.allocate(size)
        val app = ByteBuffer.allocate(maxOf(client.session.applicationBufferSize, server.session.applicationBufferSize) * 2)
        val empty = ByteBuffer.allocate(0)
        client.beginHandshake(); server.beginHandshake()
        repeat(200) {
            step(client, empty, c2s, s2c, app)
            step(server, empty, s2c, c2s, app)
            if (done(client) && done(server)) return true
        }
        return false
    }

    private fun done(e: SSLEngine) = e.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING || e.handshakeStatus == HandshakeStatus.FINISHED

    /** One step for engine [e]: wrap outgoing into [out]; unwrap anything waiting in [incoming]. */
    private fun step(e: SSLEngine, empty: ByteBuffer, out: ByteBuffer, incoming: ByteBuffer, app: ByteBuffer) {
        while (e.handshakeStatus == HandshakeStatus.NEED_TASK) e.delegatedTask?.run()
        if (e.handshakeStatus == HandshakeStatus.NEED_WRAP) e.wrap(empty, out)
        while (e.handshakeStatus == HandshakeStatus.NEED_TASK) e.delegatedTask?.run()
        incoming.flip()
        if (incoming.hasRemaining()) {
            app.clear()
            e.unwrap(incoming, app)
            while (e.handshakeStatus == HandshakeStatus.NEED_TASK) e.delegatedTask?.run()
        }
        incoming.compact()
    }
}
