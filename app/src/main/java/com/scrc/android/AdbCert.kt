package com.scrc.android

import java.math.BigInteger
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.text.SimpleDateFormat

/** 用本机 ADB 私钥签一张自签证书，供无线调试 TLS 使用。 */
internal object AdbCert {
    fun generate(privateKey: PrivateKey, publicKey: RSAPublicKey): X509Certificate {
        val now = System.currentTimeMillis()
        val tbs = tbs(
            serial(),
            Date(now - 86_400_000L),
            Date(now + 10L * 365 * 86_400_000L),
            publicKey,
        )
        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(privateKey)
        signer.update(tbs)
        val encoded = seq(tbs, sigAlg(), bitString(signer.sign()))
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(encoded.inputStream()) as X509Certificate
        cert.verify(publicKey)
        return cert
    }

    private fun serial(): BigInteger {
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        bytes[0] = (bytes[0].toInt() and 0x7f).toByte()
        val value = BigInteger(1, bytes)
        return if (value.signum() == 0) BigInteger.ONE else value
    }

    private fun tbs(serial: BigInteger, notBefore: Date, notAfter: Date, key: RSAPublicKey): ByteArray {
        val name = name("ADB")
        val spki = seq(
            seq(oid(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01), nullDer()),
            bitString(seq(integer(key.modulus), integer(key.publicExponent))),
        )
        return seq(
            tlv(0xa0, integer(BigInteger.valueOf(2))),
            integer(serial),
            sigAlg(),
            name,
            seq(utc(notBefore), utc(notAfter)),
            name,
            spki,
        )
    }

    private fun sigAlg() = seq(oid(0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x0b), nullDer())

    private fun name(cn: String) = seq(tlv(0x31, seq(oid(0x55, 0x04, 0x03), tlv(0x13, cn.toByteArray(Charsets.US_ASCII)))))

    private fun utc(date: Date): ByteArray {
        val format = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return tlv(0x17, format.format(date).toByteArray(Charsets.US_ASCII))
    }

    private fun integer(value: BigInteger) = tlv(0x02, value.toByteArray())

    private fun oid(vararg bytes: Int) = tlv(0x06, ByteArray(bytes.size) { bytes[it].toByte() })

    private fun bitString(data: ByteArray) = tlv(0x03, byteArrayOf(0) + data)

    private fun nullDer() = byteArrayOf(0x05, 0x00)

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.concat())

    private fun tlv(tag: Int, body: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + derLen(body.size) + body

    private fun derLen(n: Int): ByteArray = when {
        n < 0x80 -> byteArrayOf(n.toByte())
        n <= 0xff -> byteArrayOf(0x81.toByte(), n.toByte())
        else -> byteArrayOf(0x82.toByte(), (n shr 8).toByte(), n.toByte())
    }

    private fun Array<out ByteArray>.concat(): ByteArray {
        val out = ByteArray(sumOf { it.size })
        var offset = 0
        for (part in this) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }
}
