package com.akasend.app.protocol

import com.akasend.app.transport.SecureChannel
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class SessionTimeoutException : IOException("Timed out")
class PeerClosedException(cause: Throwable?) : IOException("Connection lost", cause)

/**
 * Shared plumbing for both session roles:
 * - a reader thread that decodes frames into a small bounded queue (backpressure, bounded memory);
 * - timed reads via [next];
 * - a write watchdog that aborts the channel if a single write blocks too long;
 * - cooperative local cancellation that tries to tell the peer before closing.
 */
internal class SessionIo(private val channel: SecureChannel, private val timeouts: Timeouts, name: String) {
    private sealed interface Item {
        class Msg(val message: Message) : Item
        class Failure(val error: Throwable) : Item
    }

    private val queue = ArrayBlockingQueue<Item>(4)
    private val reader = FrameReader(channel.input)
    private val writer = FrameWriter(channel.output)
    private val stopped = AtomicBoolean(false)
    val canceledLocally = AtomicBoolean(false)
    @Volatile var writeTimedOut = false
        private set

    @Volatile private var writeStartedAt = 0L

    private val readerThread = Thread({
        try {
            while (!stopped.get()) {
                val msg = when (val m = reader.read()) {
                    is Message.Data -> Message.Data(m.buffer.copyOfRange(m.offset, m.offset + m.length), 0, m.length)
                    else -> m
                }
                queue.put(Item.Msg(msg))
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            runCatching { queue.put(Item.Failure(t)) }
        }
    }, "$name-reader").apply { isDaemon = true }

    private val watchdogThread = Thread({
        try {
            while (!stopped.get()) {
                Thread.sleep(250)
                val started = writeStartedAt
                if (started != 0L && System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(timeouts.writeMs)) {
                    writeTimedOut = true
                    channel.abort()
                    return@Thread
                }
            }
        } catch (_: InterruptedException) {
        }
    }, "$name-watchdog").apply { isDaemon = true }

    fun start() { readerThread.start(); watchdogThread.start() }

    /** Waits up to [timeoutMs] for the next message. KeepAlive frames reset the wait. */
    @Throws(IOException::class)
    fun next(timeoutMs: Long, skipKeepAlive: Boolean = true): Message {
        while (true) {
            val item = queue.poll(timeoutMs, TimeUnit.MILLISECONDS) ?: throw SessionTimeoutException()
            when (item) {
                is Item.Failure -> throw translate(item.error)
                is Item.Msg -> if (!(skipKeepAlive && item.message === Message.KeepAlive)) return item.message
            }
        }
    }

    /** Non-blocking variant; returns null if nothing is queued. */
    @Throws(IOException::class)
    fun poll(): Message? {
        while (true) {
            when (val item = queue.poll() ?: return null) {
                is Item.Failure -> throw translate(item.error)
                is Item.Msg -> if (item.message !== Message.KeepAlive) return item.message
            }
        }
    }

    private fun translate(t: Throwable): IOException = when (t) {
        is ProtocolException -> t
        is SocketTimeoutException -> SessionTimeoutException()
        is IOException -> PeerClosedException(t)
        else -> IOException(t)
    }

    @Throws(IOException::class)
    fun send(message: Message) {
        writeStartedAt = System.nanoTime().coerceAtLeast(1)
        try {
            writer.write(message)
        } finally {
            writeStartedAt = 0L
        }
    }

    /** Best-effort control message that never blocks the caller for long. */
    fun sendQuietly(message: Message, waitMs: Long = 1_500) {
        val t = Thread({ runCatching { writer.write(message) } }, "akasend-notify").apply { isDaemon = true }
        t.start()
        t.join(waitMs)
    }

    /** Local user cancellation: notify the peer, then tear the transport down. */
    fun cancelLocally(reason: CancelReason = CancelReason.USER) {
        if (canceledLocally.compareAndSet(false, true)) {
            sendQuietly(Message.Cancel(reason))
            channel.close() // close_notify (bounded), then the transport is closed
        }
    }

    /**
     * After an I/O failure, checks whether the peer had sent CANCEL just before the connection
     * dropped (the frame may still be in flight on the reader thread).
     */
    fun peerSentCancel(waitMs: Long = 500): Message.Cancel? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (true) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return null
            when (val item = queue.poll(left, TimeUnit.NANOSECONDS) ?: return null) {
                is Item.Failure -> return null
                is Item.Msg -> if (item.message is Message.Cancel) return item.message
            }
        }
    }

    fun shutdown(graceful: Boolean) {
        if (!stopped.compareAndSet(false, true)) return
        if (graceful) channel.close() else channel.abort()
        readerThread.interrupt()
        watchdogThread.interrupt()
    }
}
