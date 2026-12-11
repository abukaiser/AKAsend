package com.akasend.app.security

import com.akasend.app.TestSupport
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException

class TlsPinningTest {
    private val server = TestSupport.identity

    private fun exchange(engine: Boolean) {
        val (s, c) = TestSupport.tlsPair(server, server.fingerprint, engine)
        val payload = ByteArray(200_000) { (it % 251).toByte() }
        val reader = TestSupport.async { s.input.readNBytes(payload.size) }
        c.output.write(payload); c.output.flush()
        assertArrayEquals(payload, reader.get())
        // and the other direction
        val back = TestSupport.async { c.input.readNBytes(5) }
        s.output.write("hello".toByteArray()); s.output.flush()
        assertEquals("hello", String(back.get()))
        c.close(); s.close()
    }

    @Test fun matchingFingerprintSslSocket() = exchange(engine = false)
    @Test fun matchingFingerprintSslEngine() = exchange(engine = true)

    private fun mismatch(engine: Boolean) {
        val wrongPin = TestSupport.otherIdentity().fingerprint
        try {
            TestSupport.tlsPair(server, wrongPin, engine)
            fail("handshake must fail")
        } catch (e: Exception) {
            var cause: Throwable? = e
            var found = false
            while (cause != null) {
                if (cause is FingerprintMismatchException || cause is SSLException) found = true
                cause = cause.cause
            }
            assertTrue("expected TLS failure, got $e", found)
        }
    }

    @Test fun mismatchedFingerprintRejectedSslSocket() = mismatch(engine = false)
    @Test fun mismatchedFingerprintRejectedSslEngine() = mismatch(engine = true)

    @Test fun trustManagerRejectsOtherCertificate() {
        val tm = PinnedTrustManager(server.fingerprint)
        tm.checkServerTrusted(arrayOf(server.certificate), "EC")
        try {
            tm.checkServerTrusted(arrayOf(TestSupport.otherIdentity().certificate), "EC")
            fail()
        } catch (_: FingerprintMismatchException) {
        }
        try {
            tm.checkServerTrusted(emptyArray<X509Certificate>(), "EC"); fail()
        } catch (_: java.security.cert.CertificateException) {
        }
    }

    @Test fun onlyTls13Negotiated() {
        val (s, c) = TestSupport.tlsPair(server, server.fingerprint, engine = false)
        val sock = c.javaClass.getDeclaredField("socket").apply { isAccessible = true }.get(c) as javax.net.ssl.SSLSocket
        assertEquals("TLSv1.3", sock.session.protocol)
        c.close(); s.close()
    }

    @Test fun selfSignedCertificateIsValid() {
        val cert = server.certificate
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertEquals(32, server.fingerprint.size)
        assertEquals(9, Fingerprint.shortCode(server.fingerprint).length)
    }
}
