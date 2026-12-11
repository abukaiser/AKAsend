package com.akasend.app.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class QrPayloadTest {
    private val token = ByteArray(24) { it.toByte() }
    private val fp = ByteArray(32) { (it * 7).toByte() }
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

    @Test fun wifiRoundTrip() {
        val raw = QrPayload.Wifi("192.168.1.20", 40123, token, fp).encode()
        val p = QrPayload.parse(raw) as QrPayload.Wifi
        assertEquals("192.168.1.20", p.host)
        assertEquals(40123, p.port)
        assertArrayEquals(token, p.token)
        assertArrayEquals(fp, p.fingerprint)
    }

    @Test fun bluetoothRoundTrip() {
        val p = QrPayload.parse(QrPayload.Bluetooth(token, fp).encode()) as QrPayload.Bluetooth
        assertArrayEquals(token, p.token)
        assertEquals(TransportKind.BLUETOOTH, p.transport)
    }

    @Test fun rejectsMalformed() {
        val t = b64(token); val f = b64(fp)
        val bad = listOf(
            "", "akasend1", "akasend2;w;10.0.0.1;4000;$t;$f", "akasend1;x;$t;$f",
            "akasend1;w;10.0.0.1;4000;$t", // missing field
            "akasend1;w;10.0.0.1;4000;$t;$f;extra",
            "akasend1;w;example.com;4000;$t;$f", // hostnames are never resolved
            "akasend1;w;10.0.0.256;4000;$t;$f",
            "akasend1;w;010.0.0.1;4000;$t;$f",
            "akasend1;w;10.0.0.1;80;$t;$f", // privileged port
            "akasend1;w;10.0.0.1;70000;$t;$f",
            "akasend1;w;10.0.0.1;04000;$t;$f",
            "akasend1;w;10.0.0.1;4000;${b64(ByteArray(15))};$f", // short token
            "akasend1;w;10.0.0.1;4000;$t;${b64(ByteArray(31))}",
            "akasend1;w;10.0.0.1;4000;$t=;$f",
            "akasend1;w;10.0.0.1;4000;${t.replace('A', '+')}x;$f",
            "akasend1;b;$t;$f;",
            "akasend1;b;$f;$t", // swapped
            "AKASEND1;b;$t;$f",
            "akasend1;b;$t;$f" + "x".repeat(300),
        )
        bad.forEach { assertNull("should reject: $it", QrPayload.parse(it)) }
    }

    @Test fun toStringRedactsSecrets() {
        val p = QrPayload.Wifi("192.168.1.20", 40123, token, fp)
        val s = p.toString()
        assertTrue(!s.contains(b64(token)) && !s.contains("192.168"))
    }

    @Test fun detectsOtherVersion() {
        assertTrue(QrPayload.isOtherVersion("akasend2;w;..."))
    }
}
