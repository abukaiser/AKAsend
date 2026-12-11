package com.akasend.app.transport

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/**
 * An authenticated, encrypted, bidirectional byte stream between two AKAsend peers.
 * Wi-Fi uses TLS over TCP (SSLSocket); Bluetooth uses TLS over RFCOMM ([SslEngineStreams]).
 * The application protocol runs identically over both.
 */
interface SecureChannel : Closeable {
    val input: InputStream
    val output: OutputStream

    /** Immediately tears down the underlying transport, unblocking any pending read or write. */
    fun abort()

    /** Sends a TLS close_notify if possible (bounded wait), then closes the transport. */
    override fun close()
}
