package com.scrc.android

import dadb.AdbKeyPair
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal object WirelessPairing {
    private const val PEER_INFO_SIZE = 8192
    private const val MAX_PAYLOAD = PEER_INFO_SIZE * 2

    fun pair(host: String, port: Int, code: String, key: AdbKeyPair) {
        val ssl = try {
            AdbTls.handshake(host, port, key)
        } catch (_: Exception) {
            throw IOException("连不上配对端口。请保持对方的配对窗口开着")
        }
        ssl.use { socket ->
            val auth = try {
                val material = Conscrypt.exportKeyingMaterial(socket, "adb-label\u0000", null, 64)
                val password = code.toByteArray(Charsets.UTF_8) + material
                val created = PairingAuth.alice(password)
                password.fill(0)
                created
            } catch (e: Exception) {
                throw IOException("配对握手失败", e)
            }
            try {
                exchange(DataInputStream(socket.inputStream), DataOutputStream(socket.outputStream), auth, key)
            } catch (e: IOException) {
                throw e
            } catch (_: Exception) {
                throw IOException("配对码不正确")
            } finally {
                auth.destroy()
            }
        }
    }

    private fun exchange(
        input: DataInputStream,
        output: DataOutputStream,
        auth: PairingAuth,
        key: AdbKeyPair,
    ) {
        writePacket(output, 0, auth.message)
        val theirMsg = readPacket(input, 0)
        auth.initCipher(theirMsg)
        val info = ByteArray(PEER_INFO_SIZE)
        val line = AdbKeys.publicLine(key)
        line.copyInto(info, destinationOffset = 1, endIndex = minOf(line.size, PEER_INFO_SIZE - 1))
        writePacket(output, 1, auth.encrypt(info))
        val peer = auth.decrypt(readPacket(input, 1))
        if (peer.size != PEER_INFO_SIZE) throw IOException("配对没有完成")
    }

    private fun writePacket(output: DataOutputStream, type: Int, payload: ByteArray) {
        val header = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN)
        header.put(1)
        header.put(type.toByte())
        header.putInt(payload.size)
        output.write(header.array())
        output.write(payload)
        output.flush()
    }

    private fun readPacket(input: DataInputStream, expected: Int): ByteArray {
        val raw = ByteArray(6)
        input.readFully(raw)
        val header = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val version = header.get().toInt()
        val type = header.get().toInt() and 0xff
        val size = header.int
        if (version != 1 || type != expected || size !in 1..MAX_PAYLOAD) {
            throw IOException("配对协议异常")
        }
        val payload = ByteArray(size)
        input.readFully(payload)
        return payload
    }
}
