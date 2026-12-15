package com.scrc.android

import dadb.AdbKeyPair
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.RSAPublicKeySpec

internal object AdbKeys {
    fun privateKey(key: AdbKeyPair): PrivateKey = field(key, "privateKey") as PrivateKey

    fun publicLine(key: AdbKeyPair): ByteArray {
        val raw = field(key, "publicKeyBytes") as ByteArray
        return raw.toString(Charsets.UTF_8).trim().toByteArray(Charsets.UTF_8)
    }

    fun rsaPublic(privateKey: PrivateKey): RSAPublicKey {
        val crt = privateKey as RSAPrivateCrtKey
        return KeyFactory.getInstance("RSA").generatePublic(
            RSAPublicKeySpec(crt.modulus, crt.publicExponent),
        ) as RSAPublicKey
    }

    private fun field(key: AdbKeyPair, name: String): Any {
        val f = AdbKeyPair::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(key)
    }
}
