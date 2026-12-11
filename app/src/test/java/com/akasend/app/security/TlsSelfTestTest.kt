package com.akasend.app.security

import com.akasend.app.TestSupport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TlsSelfTestTest {
    @Test fun validIdentityPasses() = assertTrue(TlsSelfTest.run(TestSupport.identity))

    @Test fun keyNotMatchingCertificateFails() {
        val other = TestSupport.otherIdentity()
        // Certificate of one key, private key of another: CertificateVerify cannot validate.
        val broken = TlsIdentity(other.privateKey, TestSupport.identity.certificate, "test")
        assertFalse(TlsSelfTest.run(broken))
    }
}
