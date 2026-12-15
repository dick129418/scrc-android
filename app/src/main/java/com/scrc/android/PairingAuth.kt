package com.scrc.android

import io.github.muntashirakon.crypto.spake2.Spake2Context
import io.github.muntashirakon.crypto.spake2.Spake2Role
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 无线调试配对的 SPAKE2 + AES-128-GCM。
 * 常量对齐 AOSP pairing_auth.cpp / aes_128_gcm.cpp。
 */
internal class PairingAuth private constructor(
    private val spake: Spake2Context,
    val message: ByteArray,
) {
    private val key = ByteArray(16)
    private var encIv = 0L
    private var decIv = 0L

    fun initCipher(theirMsg: ByteArray) {
        hkdf(spake.processMessage(theirMsg)).copyInto(key)
    }

    fun encrypt(plain: ByteArray): ByteArray = aes(true, plain, iv(encIv++))

    fun decrypt(boxed: ByteArray): ByteArray = aes(false, boxed, iv(decIv++))

    fun destroy() {
        key.fill(0)
        spake.destroy()
    }

    private fun aes(encrypt: Boolean, input: ByteArray, iv: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE,
            SecretKeySpec(key, "AES"),
            GCMParameterSpec(128, iv),
        )
        return cipher.doFinal(input)
    }

    private fun iv(counter: Long): ByteArray {
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(counter)
        return buf.array()
    }

    companion object {
        private val CLIENT = "adb pair client\u0000".toByteArray(Charsets.UTF_8)
        private val SERVER = "adb pair server\u0000".toByteArray(Charsets.UTF_8)
        private val INFO = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8)

        fun alice(password: ByteArray) = create(Spake2Role.Alice, CLIENT, SERVER, password)

        fun bob(password: ByteArray) = create(Spake2Role.Bob, SERVER, CLIENT, password)

        private fun create(role: Spake2Role, mine: ByteArray, theirs: ByteArray, password: ByteArray): PairingAuth {
            val spake = Spake2Context(role, mine, theirs)
            return PairingAuth(spake, spake.generateMessage(password))
        }

        private fun hkdf(ikm: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(32), "HmacSHA256"))
            val prk = mac.doFinal(ikm)
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(INFO)
            mac.update(1)
            return mac.doFinal().copyOf(16)
        }
    }
}
