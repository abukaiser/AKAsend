package com.akasend.app.transport

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket

/** TLS over TCP (Wi-Fi). The handshake must already have completed. */
class TlsSocketChannel(private val socket: SSLSocket) : SecureChannel {
    override val input: InputStream = socket.inputStream
    override val output: OutputStream = socket.outputStream

    override fun abort() {
        runCatching { socket.setSoLinger(true, 0) }
        runCatching { socket.close() }
    }

    override fun close() {
        // SSLSocket.close() sends close_notify; bound the time it may block.
        val t = Thread({ runCatching { socket.close() } }, "akasend-close").apply { isDaemon = true; start() }
        t.join(TimeUnit.SECONDS.toMillis(1))
        if (t.isAlive) abort()
    }
}
