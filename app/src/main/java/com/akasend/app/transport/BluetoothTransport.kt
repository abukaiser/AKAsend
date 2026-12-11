package com.akasend.app.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.akasend.app.security.QrPayload
import com.akasend.app.security.Tls
import com.akasend.app.security.TlsIdentity
import java.io.Closeable
import java.io.IOException
import java.util.UUID

object BluetoothSupport {
    /** Dedicated AKAsend RFCOMM service UUID. */
    val SERVICE_UUID: UUID = UUID.fromString("8844a371-08dd-4140-a6fc-45ff4105647e")
    const val SERVICE_NAME = "AKAsend"

    fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    /** BLUETOOTH_CONNECT on Android 12+; the install-time BLUETOOTH permission before that. */
    fun requiredPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_CONNECT) else emptyArray()

    fun hasPermission(context: Context): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("MissingPermission") // callers check hasPermission() first
    fun isEnabled(context: Context): Boolean = hasPermission(context) && adapter(context)?.isEnabled == true

    data class PairedDevice(val address: String, val name: String)

    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<PairedDevice> {
        if (!hasPermission(context)) return emptyList()
        val adapter = adapter(context) ?: return emptyList()
        return try {
            adapter.bondedDevices.orEmpty()
                .filter { it.bondState == BluetoothDevice.BOND_BONDED }
                .map { PairedDevice(it.address, it.name ?: it.address) }
                .sortedBy { it.name.lowercase() }
        } catch (_: SecurityException) {
            emptyList()
        }
    }
}

/** Secure RFCOMM listener for one receive session. Only paired (bonded) devices can connect. */
@SuppressLint("MissingPermission")
class BluetoothListener(private val identity: TlsIdentity, private val adapter: BluetoothAdapter) : Closeable {
    @Volatile private var closed = false

    private val server: BluetoothServerSocket =
        adapter.listenUsingRfcommWithServiceRecord(BluetoothSupport.SERVICE_NAME, BluetoothSupport.SERVICE_UUID)

    @Throws(IOException::class)
    fun accept(timeoutMs: Int, onConnected: () -> Unit = {}): SecureChannel? {
        val socket: BluetoothSocket = try {
            server.accept(timeoutMs)
        } catch (e: IOException) {
            // accept(timeout) reports a timeout as a generic IOException. If we are still open and
            // Bluetooth is still on, treat it as a timeout; otherwise it is a real failure.
            if (!closed && adapter.isEnabled) return null
            throw e
        }
        onConnected()
        return try {
            val engine = Tls.configure(Tls.serverContext(identity).createSSLEngine(), client = false)
            withDeadline(HANDSHAKE_TIMEOUT_MS, { runCatching { socket.close() } }) {
                SslEngineStreams.open(engine, socket.inputStream, socket.outputStream) { socket.close() }
            }
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

    override fun close() { closed = true; runCatching { server.close() } }

    companion object { const val HANDSHAKE_TIMEOUT_MS = 30_000L }
}

object BluetoothConnector {
    /** Connects with a secure (authenticated, encrypted) RFCOMM socket, then runs pinned TLS over it. */
    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    fun connect(context: Context, address: String, payload: QrPayload.Bluetooth, onConnected: () -> Unit): SecureChannel {
        val adapter = BluetoothSupport.adapter(context) ?: throw IOException("Bluetooth unavailable")
        val device = adapter.getRemoteDevice(address)
        // Discovery slows down connections. Cancelling it needs BLUETOOTH_SCAN on Android 12+,
        // which AKAsend does not request (it never scans), so only do it on older versions.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) runCatching { adapter.cancelDiscovery() }
        val socket = device.createRfcommSocketToServiceRecord(BluetoothSupport.SERVICE_UUID)
        try {
            withDeadline(CONNECT_TIMEOUT_MS, { runCatching { socket.close() } }) { socket.connect() }
            onConnected()
            val engine = Tls.configure(Tls.clientContext(payload.fingerprint).createSSLEngine(), client = true)
            return withDeadline(BluetoothListener.HANDSHAKE_TIMEOUT_MS, { runCatching { socket.close() } }) {
                SslEngineStreams.open(engine, socket.inputStream, socket.outputStream) { socket.close() }
            }
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
    }

    const val CONNECT_TIMEOUT_MS = 20_000L
}
