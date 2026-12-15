package com.scrc.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.Inet4Address
import java.net.InetAddress
import java.util.ArrayDeque

data class WirelessPeer(
    val instance: String,
    val host: String,
    val pairPort: Int = 0,
    val connectPort: Int = 0,
)

internal class WirelessDiscovery(context: Context) : Closeable {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createMulticastLock("scrc-wireless")
        .apply { setReferenceCounted(false) }
    private val peers = LinkedHashMap<String, WirelessPeer>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var resolving = false
    private var closed = false
    private var onUpdate: ((List<WirelessPeer>) -> Unit)? = null

    fun start(onUpdate: (List<WirelessPeer>) -> Unit) {
        this.onUpdate = onUpdate
        if (!lock.isHeld) lock.acquire()
        listen("_adb-tls-pairing._tcp")
        listen("_adb-tls-connect._tcp")
    }

    fun snapshot(): List<WirelessPeer> = synchronized(peers) { peers.values.toList() }

    override fun close() {
        closed = true
        onUpdate = null
        for (listener in listeners) {
            runCatching { nsd.stopServiceDiscovery(listener) }
        }
        listeners.clear()
        if (lock.isHeld) lock.release()
    }

    private fun listen(type: String) {
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (closed) return
                enqueue(serviceInfo)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (closed) return
                synchronized(peers) {
                    val old = peers[serviceInfo.serviceName] ?: return
                    val pairing = serviceInfo.serviceType.contains("pairing")
                    val updated = if (pairing) old.copy(pairPort = 0) else old.copy(connectPort = 0)
                    if (updated.pairPort == 0 && updated.connectPort == 0) peers.remove(serviceInfo.serviceName)
                    else peers[serviceInfo.serviceName] = updated
                }
                publish()
            }
        }
        listeners += listener
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    private fun enqueue(info: NsdServiceInfo) {
        synchronized(queue) {
            queue.add(info)
            if (resolving) return
            resolving = true
        }
        resolveNext()
    }

    private fun resolveNext() {
        val next = synchronized(queue) { if (queue.isEmpty()) null else queue.removeFirst() }
        if (next == null || closed) {
            synchronized(queue) { resolving = false }
            return
        }
        @Suppress("DEPRECATION")
        nsd.resolveService(next, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = resolveNext()

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                if (!closed) merge(serviceInfo)
                resolveNext()
            }
        })
    }

    private fun merge(info: NsdServiceInfo) {
        val host = hostOf(info) ?: return
        if (info.port !in 1..65535) return
        val pairing = info.serviceType.contains("pairing")
        synchronized(peers) {
            val old = peers[info.serviceName]
            peers[info.serviceName] = WirelessPeer(
                instance = info.serviceName,
                host = host,
                pairPort = if (pairing) info.port else old?.pairPort ?: 0,
                connectPort = if (pairing) old?.connectPort ?: 0 else info.port,
            )
        }
        publish()
    }

    private fun publish() {
        onUpdate?.invoke(snapshot())
    }

    private fun hostOf(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= 34) {
            val addresses = info.hostAddresses
            val v4 = addresses.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            if (v4 != null) return text(v4)
            addresses.firstOrNull { !it.isLoopbackAddress }?.let { return text(it) }
        }
        @Suppress("DEPRECATION")
        val host = info.host
        return host?.takeUnless { it.isLoopbackAddress }?.let { text(it) }
    }

    private fun text(addr: InetAddress) = addr.hostAddress?.substringBefore('%')

    companion object {
        suspend fun findConnectPort(context: Context, host: String, timeoutMs: Long = 8_000): Int {
            val discovery = WirelessDiscovery(context)
            try {
                discovery.start { }
                return withContext(Dispatchers.IO) {
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        val port = discovery.snapshot()
                            .firstOrNull { it.host == host && it.connectPort > 0 }
                            ?.connectPort
                        if (port != null) return@withContext port
                        delay(250)
                    }
                    error("没找到这台手机的无线调试。请确认它已打开，并且和本机在同一网络")
                }
            } finally {
                discovery.close()
            }
        }
    }
}
