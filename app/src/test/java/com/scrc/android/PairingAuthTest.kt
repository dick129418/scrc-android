package com.scrc.android

import org.junit.Assert.assertTrue
import org.junit.Test

class PairingAuthTest {
    @Test
    fun aliceAndBobAgree() {
        val password = "123456".toByteArray()
        val alice = PairingAuth.alice(password)
        val bob = PairingAuth.bob(password)
        alice.initCipher(bob.message)
        bob.initCipher(alice.message)
        val plain = ByteArray(8192) { it.toByte() }
        assertTrue(plain.contentEquals(bob.decrypt(alice.encrypt(plain))))
        alice.destroy()
        bob.destroy()
    }

    @Test
    fun wrongPasswordDoesNotOpen() {
        val alice = PairingAuth.alice("123456".toByteArray())
        val bob = PairingAuth.bob("654321".toByteArray())
        var rejected = false
        try {
            alice.initCipher(bob.message)
            bob.initCipher(alice.message)
            bob.decrypt(alice.encrypt(ByteArray(32)))
        } catch (_: Exception) {
            rejected = true
        }
        assertTrue(rejected)
        alice.destroy()
        bob.destroy()
    }
}
