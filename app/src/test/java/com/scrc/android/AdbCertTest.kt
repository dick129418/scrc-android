package com.scrc.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey

class AdbCertTest {
    @Test
    fun selfSignedCertVerifies() {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cert = AdbCert.generate(keys.private, keys.public as RSAPublicKey)
        cert.verify(keys.public)
        assertEquals(keys.public, cert.publicKey)
        assertTrue(cert.notBefore.time < System.currentTimeMillis())
        assertTrue(cert.notAfter.time > System.currentTimeMillis())
    }
}
