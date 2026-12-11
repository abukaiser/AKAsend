package com.akasend.app.security

import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager

/** The receiver's TLS identity: a private key (ideally in Android Keystore) and its self-signed certificate. */
class TlsIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
    /** Human readable description of where the key lives, for the README/diagnostics (never secret). */
    val storage: String,
) {
    val fingerprint: ByteArray = Fingerprint.of(certificate)

    fun keyManager(): X509ExtendedKeyManager = SingleKeyManager(this)
}

private class SingleKeyManager(private val identity: TlsIdentity) : X509ExtendedKeyManager() {
    private val alias = "akasend"
    private val keyType = identity.privateKey.algorithm // "EC"

    private fun matches(types: Array<out String>?) = types == null || types.any { it.equals(keyType, true) || it.startsWith(keyType, true) }

    override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?): String? =
        if (keyType == null || keyType.startsWith(this.keyType, ignoreCase = true)) alias else null

    override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?): String? =
        chooseServerAlias(keyType, issuers, null)

    override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?): Array<String> =
        if (matches(keyType?.let { arrayOf(it) })) arrayOf(alias) else emptyArray()

    override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?): Array<String>? = null
    override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?): String? = null

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == this.alias) arrayOf(identity.certificate) else null

    override fun getPrivateKey(alias: String?): PrivateKey? =
        if (alias == this.alias) identity.privateKey else null
}
