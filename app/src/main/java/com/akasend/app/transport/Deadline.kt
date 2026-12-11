package com.akasend.app.transport

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class HandshakeTimeoutException : IOException("Timed out while verifying")

/**
 * Runs a blocking [block] and calls [onExpire] (which must unblock it, e.g. by closing a socket)
 * if it has not finished within [timeoutMs]. Used for RFCOMM, which has no read timeouts.
 */
internal fun <T> withDeadline(timeoutMs: Long, onExpire: () -> Unit, block: () -> T): T {
    val finished = AtomicBoolean(false)
    val expired = AtomicBoolean(false)
    val timer = Thread({
        try {
            Thread.sleep(timeoutMs)
            if (!finished.get()) { expired.set(true); onExpire() }
        } catch (_: InterruptedException) {
        }
    }, "akasend-deadline").apply { isDaemon = true; start() }
    try {
        return block()
    } catch (e: IOException) {
        if (expired.get()) throw HandshakeTimeoutException()
        throw e
    } finally {
        finished.set(true)
        timer.interrupt()
    }
}
