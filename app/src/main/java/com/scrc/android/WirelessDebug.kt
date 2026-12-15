package com.scrc.android

import android.content.Context
import java.io.IOException

internal object WirelessDebug {
    fun connect(
        context: Context,
        peer: WirelessPeer,
        code: String,
        peers: () -> List<WirelessPeer>,
    ): DeviceLink {
        val digits = code.trim()
        if (digits.isNotEmpty() && (digits.length != 6 || digits.any { !it.isDigit() })) {
            error("配对码是 6 位数字")
        }
        val key = AdbKeyStore.getOrCreate(context)
        if (digits.isNotEmpty()) {
            if (peer.pairPort <= 0) error("没找到配对端口。请打开「使用配对码配对设备」")
            WirelessPairing.pair(peer.host, peer.pairPort, digits, key)
        }
        val port = awaitConnectPort(peer, peers)
        try {
            return DeviceLink.openTls(context, peer.host, port)
        } catch (e: Exception) {
            val handshake = e is javax.net.ssl.SSLException ||
                (e is IOException && e.message.orEmpty().contains("握手"))
            if (digits.isEmpty() && handshake) error("还没配对。请填写对方屏幕上的 6 位配对码")
            if (digits.isNotEmpty()) error("配对已完成，但连接失败。请确认无线调试仍开着")
            throw e
        }
    }

    private fun awaitConnectPort(peer: WirelessPeer, peers: () -> List<WirelessPeer>): Int {
        if (peer.connectPort > 0) return peer.connectPort
        repeat(20) {
            val list = peers()
            val port = list.firstOrNull { it.instance == peer.instance && it.connectPort > 0 }?.connectPort
                ?: list.firstOrNull { it.host == peer.host && it.connectPort > 0 }?.connectPort
            if (port != null && port > 0) return port
            Thread.sleep(300)
        }
        error("没找到连接端口。请确认无线调试仍开着")
    }
}

internal fun pickWirelessPeer(peers: List<WirelessPeer>, code: String): WirelessPeer {
    val digits = code.trim()
    if (digits.isNotEmpty()) {
        if (digits.length != 6 || digits.any { !it.isDigit() }) error("配对码是 6 位数字")
        val pairing = peers.filter { it.pairPort > 0 }
        if (pairing.isEmpty()) error("没找到正在配对的手机。请打开「使用配对码配对设备」")
        if (pairing.size > 1) error("同时有多台在配对，请只留一台的配对窗口")
        return pairing.first()
    }
    val ready = peers.filter { it.connectPort > 0 }
    if (ready.isEmpty()) {
        if (peers.any { it.pairPort > 0 }) error("请填写对方屏幕上的 6 位配对码")
        error("还没找到打开无线调试的手机")
    }
    if (ready.size > 1) error("发现多台手机，请只打开要连接的那一台的无线调试")
    return ready.first()
}
