package com.akasend.app.transport

import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.akasend.app.security.QrPayload
import com.akasend.app.security.Tls
import com.akasend.app.security.TlsIdentity
import java.io.Closeable
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory
import javax.net.ssl.SSLSocket

/** The local Wi-Fi network (or this phone's hotspot) AKAsend binds to. */
data class LocalWifi(val network: Network?, val address: Inet4Address, val isHotspot: Boolean)

object WifiNetworks {
    /**
     * Finds this phone's IPv4 address on Wi-Fi. Internet access is not required, so networks
     * without NET_CAPABILITY_INTERNET/VALIDATED are accepted. If no Wi-Fi client network exists,
     * a hotspot (tethering) interface is used so one phone can host the network for the other.
     */
    @Suppress("DEPRECATION") // allNetworks is the simplest correct API on API 29-36 for a one-shot lookup.
    fun find(cm: ConnectivityManager): LocalWifi? {
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val lp: LinkProperties = cm.getLinkProperties(net) ?: continue
            val v4 = lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress || it.isLinkLocalAddress || !it.isLoopbackAddress }
            if (v4 != null) return LocalWifi(net, v4, isHotspot = false)
        }
        return hotspotAddress()?.let { LocalWifi(null, it, isHotspot = true) }
    }

    private fun hotspotAddress(): Inet4Address? = try {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("ap") || it.name.startsWith("swlan") || it.name.startsWith("wlan") || it.name.startsWith("softap")) }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress }
    } catch (_: Exception) {
        null
    }

    fun ipv4Bytes(host: String): ByteArray = host.split('.').map { it.toInt().toByte() }.toByteArray()
}

/** Temporary TCP listener bound only to the Wi-Fi address, closed when receive mode ends. */
class WifiListener(private val identity: TlsIdentity, val local: LocalWifi) : Closeable {
    private val server = ServerSocket().apply {
        reuseAddress = false
        bind(InetSocketAddress(local.address, 0), 2)
    }

    val host: String get() = local.address.hostAddress ?: ""
    val port: Int get() = server.localPort

    /** Waits up to [timeoutMs] for a sender; returns a TLS channel after a completed handshake, or null. */
    @Throws(IOException::class)
    fun accept(timeoutMs: Int, onConnected: () -> Unit = {}): SecureChannel? {
        server.soTimeout = timeoutMs
        val raw: Socket = try { server.accept() } catch (_: SocketTimeoutException) { return null }
        onConnected()
        try {
            raw.tcpNoDelay = true
            raw.soTimeout = HANDSHAKE_TIMEOUT_MS
            val ssl = Tls.serverContext(identity).socketFactory.createSocket(raw, null, raw.port, true) as SSLSocket
            Tls.configure(ssl, client = false)
            ssl.startHandshake()
            ssl.soTimeout = 0 // protocol-level timeouts apply from here on
            return TlsSocketChannel(ssl)
        } catch (e: IOException) {
            runCatching { raw.close() }
            throw e
        }
    }

    override fun close() { runCatching { server.close() } }

    companion object { const val HANDSHAKE_TIMEOUT_MS = 15_000 }
}

object WifiConnector {
    /**
     * Connects to the receiver over the local Wi-Fi network and completes a TLS 1.3 handshake in
     * which the receiver's certificate must match the fingerprint scanned from its QR code.
     * The socket is bound to the Wi-Fi network so it is not routed over mobile data.
     */
    @Throws(IOException::class)
    fun connect(payload: QrPayload.Wifi, local: LocalWifi?, onTcpConnected: () -> Unit): SecureChannel {
        val factory: SocketFactory = local?.network?.socketFactory ?: SocketFactory.getDefault()
        val raw = factory.createSocket()
        try {
            val address = InetAddress.getByAddress(WifiNetworks.ipv4Bytes(payload.host)) // literal; no DNS
            raw.connect(InetSocketAddress(address, payload.port), CONNECT_TIMEOUT_MS)
            onTcpConnected()
            raw.tcpNoDelay = true
            raw.soTimeout = WifiListener.HANDSHAKE_TIMEOUT_MS
            val ssl = Tls.clientContext(payload.fingerprint).socketFactory.createSocket(raw, payload.host, payload.port, true) as SSLSocket
            Tls.configure(ssl, client = true)
            ssl.startHandshake() // PinnedTrustManager runs here
            ssl.soTimeout = 0
            return TlsSocketChannel(ssl)
        } catch (e: IOException) {
            runCatching { raw.close() }
            throw e
        }
    }

    const val CONNECT_TIMEOUT_MS = 10_000
}
