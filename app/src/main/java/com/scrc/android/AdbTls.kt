package com.scrc.android

import dadb.AdbKeyPair
import dadb.AdbStream
import dadb.Dadb
import org.conscrypt.OpenSSLProvider
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

internal object AdbTls {
    private val provider by lazy { OpenSSLProvider() }
    private val gate = Any()
    private var context: javax.net.ssl.SSLContext? = null

    fun connect(host: String, port: Int, key: AdbKeyPair, readTimeoutMs: Int = 0): Dadb {
        val ssl = handshake(host, port, key)
        ssl.soTimeout = readTimeoutMs
        return try {
            SocketDadb(openAdb(ssl, key))
        } catch (e: Exception) {
            ssl.close()
            throw e
        }
    }

    fun handshake(host: String, port: Int, key: AdbKeyPair): SSLSocket {
        val tcp = Socket()
        tcp.tcpNoDelay = true
        tcp.keepAlive = true
        try {
            tcp.connect(InetSocketAddress(host, port), 10_000)
        } catch (e: Exception) {
            tcp.close()
            throw java.io.IOException("无线调试握手失败", e)
        }
        tcp.soTimeout = 10_000
        val ssl = try {
            sslContext(key).socketFactory.createSocket(tcp, host, port, true) as SSLSocket
        } catch (e: Exception) {
            tcp.close()
            throw java.io.IOException("无线调试握手失败", e)
        }
        ssl.useClientMode = true
        ssl.enabledProtocols = arrayOf("TLSv1.3")
        val params = ssl.sslParameters
        params.endpointIdentificationAlgorithm = null
        ssl.sslParameters = params
        ssl.soTimeout = 10_000
        try {
            ssl.startHandshake()
        } catch (e: Exception) {
            ssl.close()
            throw java.io.IOException("无线调试握手失败", e)
        }
        return ssl
    }

    private fun sslContext(key: AdbKeyPair): javax.net.ssl.SSLContext {
        synchronized(gate) {
            context?.let { return it }
            val privateKey = AdbKeys.privateKey(key)
            val cert = AdbCert.generate(privateKey, AdbKeys.rsaPublic(privateKey))
            val ctx = javax.net.ssl.SSLContext.getInstance("TLS", provider)
            ctx.init(arrayOf(keyManager(privateKey, cert)), arrayOf(trustAll), SecureRandom())
            context = ctx
            return ctx
        }
    }

    private fun keyManager(privateKey: PrivateKey, cert: X509Certificate) = object : X509ExtendedKeyManager() {
        private val alias = "adb"

        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)

        override fun chooseClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            socket: Socket?,
        ) = if (keyType == null || keyType.any { it.equals("RSA", true) }) alias else null

        override fun chooseEngineClientAlias(
            keyType: Array<out String>?,
            issuers: Array<out Principal>?,
            engine: SSLEngine?,
        ) = chooseClientAlias(keyType, issuers, null)

        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null

        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = null

        override fun getCertificateChain(alias: String?) =
            if (alias == this.alias) arrayOf(cert) else null

        override fun getPrivateKey(alias: String?) = if (alias == this.alias) privateKey else null
    }

    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    private fun openAdb(socket: Socket, key: AdbKeyPair): Any {
        val companion = Class.forName("dadb.AdbConnection").getDeclaredField("Companion").get(null)
        val method = companion.javaClass.getDeclaredMethod(
            "connect",
            Socket::class.java,
            AdbKeyPair::class.java,
        )
        method.isAccessible = true
        try {
            return method.invoke(companion, socket, key) ?: error("ADB 握手失败")
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw (e.cause as? Exception) ?: java.io.IOException("ADB 握手失败", e)
        }
    }

    private class SocketDadb(private val connection: Any) : Dadb {
        private val openMethod = connection.javaClass.getMethod("open", String::class.java)
        private val featureMethod = connection.javaClass.getMethod("supportsFeature", String::class.java)

        override fun open(destination: String): AdbStream = invoke {
            openMethod.invoke(connection, destination) as AdbStream
        }

        override fun supportsFeature(feature: String): Boolean = invoke {
            featureMethod.invoke(connection, feature) as Boolean
        }

        override fun close() {
            runCatching { (connection as AutoCloseable).close() }
        }

        private inline fun <T> invoke(block: () -> T): T {
            try {
                return block()
            } catch (e: java.lang.reflect.InvocationTargetException) {
                throw (e.cause as? Exception) ?: e
            }
        }
    }
}
