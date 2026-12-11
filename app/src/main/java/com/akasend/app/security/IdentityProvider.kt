package com.akasend.app.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.security.auth.x500.X500Principal

/**
 * Creates and loads the receiver's long-lived TLS identity.
 *
 * Preferred: an EC P-256 key generated inside Android Keystore (non-exportable, hardware-backed
 * where the device supports it). The platform TLS provider (Conscrypt) signs the TLS 1.3
 * CertificateVerify through the Keystore. A loopback handshake self-test confirms this works.
 *
 * Fallback (only if the self-test fails on a particular device): a software EC key whose PKCS#8
 * encoding is encrypted with an AES-256-GCM key that itself lives in Android Keystore, stored in
 * no-backup storage. If even that is impossible, an ephemeral per-process identity is used —
 * still secure, because every QR code carries the current fingerprint.
 */
class IdentityProvider(private val context: Context) {
    @Volatile private var cached: TlsIdentity? = null

    fun get(): TlsIdentity = cached ?: synchronized(this) { cached ?: load().also { cached = it } }

    private fun load(): TlsIdentity {
        try {
            val id = keystoreIdentity()
            if (TlsSelfTest.run(id)) return id
            Log.w(TAG, "Keystore TLS self-test failed; using wrapped software key")
        } catch (e: Exception) {
            Log.w(TAG, "Keystore identity unavailable: ${e.javaClass.simpleName}")
        }
        return try {
            wrappedSoftwareIdentity()
        } catch (e: Exception) {
            Log.w(TAG, "Using ephemeral identity: ${e.javaClass.simpleName}")
            val kp = SelfSignedCertificate.generateKeyPair()
            TlsIdentity(kp.private, SelfSignedCertificate.create(kp), "Ephemeral (memory only)")
        }
    }

    private fun androidKeyStore() = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun keystoreIdentity(): TlsIdentity {
        val ks = androidKeyStore()
        if (!ks.containsAlias(TLS_ALIAS)) generateKeystoreKey()
        val entry = ks.getEntry(TLS_ALIAS, null) as KeyStore.PrivateKeyEntry
        return TlsIdentity(entry.privateKey, entry.certificate as X509Certificate, "Android Keystore")
    }

    private fun generateKeystoreKey() {
        val now = System.currentTimeMillis()
        val spec = KeyGenParameterSpec.Builder(TLS_ALIAS, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setCertificateSubject(X500Principal("CN=AKAsend"))
            .setCertificateSerialNumber(BigInteger(63, SecureRandom()).add(BigInteger.ONE))
            .setCertificateNotBefore(Date(now - DAY_MS))
            .setCertificateNotAfter(Date(now + 20 * 365 * DAY_MS))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEYSTORE).apply { initialize(spec) }.generateKeyPair()
    }

    private fun wrappingKey(): SecretKey {
        val ks = androidKeyStore()
        (ks.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    private fun wrappedSoftwareIdentity(): TlsIdentity {
        val file = File(context.noBackupFilesDir, "tls_identity.bin")
        val key = wrappingKey()
        if (file.exists()) {
            runCatching {
                val bytes = file.readBytes()
                val ivLen = bytes[0].toInt()
                val iv = bytes.copyOfRange(1, 1 + ivLen)
                val certLen = ((bytes[1 + ivLen].toInt() and 0xFF) shl 8) or (bytes[2 + ivLen].toInt() and 0xFF)
                val certStart = 3 + ivLen
                val cert = CertificateFactory.getInstance("X.509")
                    .generateCertificate(bytes.copyOfRange(certStart, certStart + certLen).inputStream()) as X509Certificate
                val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv)) }
                cipher.updateAAD(cert.encoded)
                val pkcs8 = cipher.doFinal(bytes.copyOfRange(certStart + certLen, bytes.size))
                val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
                pkcs8.fill(0)
                return TlsIdentity(priv, cert, "Software key wrapped by Android Keystore")
            }
            file.delete()
        }
        val kp = SelfSignedCertificate.generateKeyPair()
        val cert = SelfSignedCertificate.create(kp)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        cipher.updateAAD(cert.encoded)
        val pkcs8 = kp.private.encoded
        val sealed = cipher.doFinal(pkcs8)
        pkcs8.fill(0)
        val iv = cipher.iv
        val certDer = cert.encoded
        val out = byteArrayOf(iv.size.toByte()) + iv + byteArrayOf((certDer.size shr 8).toByte(), certDer.size.toByte()) + certDer + sealed
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(file)) throw java.io.IOException("persist failed")
        return TlsIdentity(kp.private, cert, "Software key wrapped by Android Keystore")
    }

    companion object {
        private const val TAG = "AKAsend"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TLS_ALIAS = "akasend_tls_identity_v1"
        private const val WRAP_ALIAS = "akasend_identity_wrap_v1"
        private const val DAY_MS = 24L * 3600 * 1000
    }
}
