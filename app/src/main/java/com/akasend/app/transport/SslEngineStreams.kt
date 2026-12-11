package com.akasend.app.transport

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLException
import kotlin.concurrent.withLock

/**
 * Runs a [SSLEngine] (the platform TLS implementation) over a pair of blocking byte streams,
 * such as the streams of a Bluetooth RFCOMM socket.
 *
 * - Reads and writes may run concurrently on different threads (SSLEngine permits concurrent
 *   wrap/unwrap). Lock order is always read -> write.
 * - Post-handshake messages (TLS 1.3 NewSessionTicket / KeyUpdate) are processed transparently.
 * - EOF on the raw stream before a TLS close_notify is reported as an error (truncation).
 * - [abort] closes the raw transport, which unblocks any thread stuck in a read or write.
 */
class SslEngineStreams(
    private val engine: SSLEngine,
    private val rawIn: InputStream,
    private val rawOut: OutputStream,
    private val closeTransport: () -> Unit,
) : SecureChannel {

    private val readLock = ReentrantLock()
    private val writeLock = ReentrantLock()

    private var netIn: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize).also { it.flip() }
    private var appIn: ByteBuffer = ByteBuffer.allocate(engine.session.applicationBufferSize).also { it.flip() }
    private var netOut: ByteBuffer = ByteBuffer.allocate(engine.session.packetBufferSize)

    @Volatile private var inboundClosed = false
    @Volatile private var aborted = false

    /** Performs the full TLS handshake. Peer authentication (pinning) happens inside it. */
    @Throws(IOException::class)
    fun handshake() {
        engine.beginHandshake()
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NEED_WRAP -> writeLock.withLock { wrap(EMPTY) }
                HandshakeStatus.NEED_UNWRAP -> readLock.withLock {
                    if (unwrap() == SSLEngineResult.Status.CLOSED) throw SSLException("Peer closed during handshake")
                }
                HandshakeStatus.NEED_TASK -> runTasks()
                HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING, null -> return
                // NEED_UNWRAP_AGAIN (DTLS only; not in the Android SDK surface).
                else -> readLock.withLock {
                    if (unwrap() == SSLEngineResult.Status.CLOSED) throw SSLException("Peer closed during handshake")
                }
            }
        }
    }

    private fun runTasks() {
        while (true) { (engine.delegatedTask ?: return).run() }
    }

    /** Wraps [src] into one TLS record and writes it. Must hold [writeLock]. */
    private fun wrap(src: ByteBuffer): SSLEngineResult {
        while (true) {
            netOut.clear()
            val result = engine.wrap(src, netOut)
            when (result.status) {
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    netOut = ByteBuffer.allocate(maxOf(netOut.capacity() * 2, engine.session.packetBufferSize))
                    continue
                }
                SSLEngineResult.Status.OK, SSLEngineResult.Status.CLOSED -> {
                    netOut.flip()
                    if (netOut.hasRemaining()) {
                        rawOut.write(netOut.array(), netOut.arrayOffset() + netOut.position(), netOut.remaining())
                        rawOut.flush()
                    }
                    if (result.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
                    if (result.status == SSLEngineResult.Status.CLOSED && src.hasRemaining()) {
                        throw SSLException("TLS session closed")
                    }
                    return result
                }
                SSLEngineResult.Status.BUFFER_UNDERFLOW, null -> throw SSLException("Unexpected wrap state")
            }
        }
    }

    /** Unwraps at most one TLS record into [appIn], reading from the transport as needed. Must hold [readLock]. */
    private fun unwrap(): SSLEngineResult.Status {
        while (true) {
            appIn.compact()
            val result = try { engine.unwrap(netIn, appIn) } finally { appIn.flip() }
            when (result.status) {
                SSLEngineResult.Status.OK -> {
                    if (result.handshakeStatus == HandshakeStatus.NEED_TASK) runTasks()
                    // Post-handshake response required (e.g. TLS 1.3 KeyUpdate).
                    if (handshakeDone && engine.handshakeStatus == HandshakeStatus.NEED_WRAP) {
                        writeLock.withLock { while (engine.handshakeStatus == HandshakeStatus.NEED_WRAP) wrap(EMPTY) }
                    }
                    return SSLEngineResult.Status.OK
                }
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> fillNetIn()
                SSLEngineResult.Status.BUFFER_OVERFLOW -> {
                    val bigger = ByteBuffer.allocate(maxOf(appIn.capacity() * 2, engine.session.applicationBufferSize))
                    bigger.put(appIn); bigger.flip(); appIn = bigger
                }
                SSLEngineResult.Status.CLOSED -> { inboundClosed = true; return SSLEngineResult.Status.CLOSED }
                null -> throw SSLException("Unexpected unwrap state")
            }
        }
    }

    @Volatile private var handshakeDone = false

    private fun fillNetIn() {
        if (netIn.capacity() < engine.session.packetBufferSize || (netIn.position() == 0 && netIn.limit() == netIn.capacity())) {
            val bigger = ByteBuffer.allocate(maxOf(engine.session.packetBufferSize, netIn.capacity() * 2))
            bigger.put(netIn); bigger.flip(); netIn = bigger
        }
        netIn.compact()
        try {
            val n = rawIn.read(netIn.array(), netIn.arrayOffset() + netIn.position(), netIn.remaining())
            if (n < 0) {
                try { engine.closeInbound() } catch (_: SSLException) { /* truncation reported below */ }
                throw EOFException("Connection closed without TLS close_notify")
            }
            netIn.position(netIn.position() + n)
        } finally {
            netIn.flip()
        }
    }

    /** Marks the handshake complete so post-handshake wraps are handled inside [unwrap]. */
    fun markHandshakeComplete() { handshakeDone = true }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            readLock.withLock {
                while (!appIn.hasRemaining()) {
                    if (inboundClosed) return -1
                    if (aborted) throw IOException("Channel aborted")
                    unwrap()
                }
                val n = minOf(len, appIn.remaining())
                appIn.get(b, off, n)
                return n
            }
        }

        override fun available(): Int = appIn.remaining()
        override fun close() = this@SslEngineStreams.close()
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            writeLock.withLock {
                if (aborted) throw IOException("Channel aborted")
                val src = ByteBuffer.wrap(b, off, len)
                while (src.hasRemaining()) wrap(src)
            }
        }

        override fun flush() = rawOut.flush()
        override fun close() = this@SslEngineStreams.close()
    }

    override fun abort() {
        aborted = true
        runCatching { closeTransport() }
    }

    override fun close() {
        if (aborted) return
        try {
            if (writeLock.tryLock(1, TimeUnit.SECONDS)) {
                try {
                    engine.closeOutbound()
                    while (!engine.isOutboundDone) wrap(EMPTY)
                } finally {
                    writeLock.unlock()
                }
            }
        } catch (_: Exception) {
            // Best effort only.
        } finally {
            abort()
        }
    }

    companion object {
        private val EMPTY: ByteBuffer = ByteBuffer.allocate(0)

        /** Builds, configures and handshakes a TLS channel over raw streams. */
        @Throws(IOException::class)
        fun open(engine: SSLEngine, rawIn: InputStream, rawOut: OutputStream, closeTransport: () -> Unit): SslEngineStreams {
            val streams = SslEngineStreams(engine, rawIn, rawOut, closeTransport)
            try {
                streams.handshake()
                streams.markHandshakeComplete()
            } catch (e: IOException) {
                streams.abort()
                throw e
            } catch (e: RuntimeException) {
                streams.abort()
                throw SSLException("TLS handshake failed", e)
            }
            return streams
        }
    }
}
