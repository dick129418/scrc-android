package com.scrc.android

import android.content.Context
import dadb.Dadb

/** 已经连通的被控机。无线连接保持一条 ADB；USB 用时再打开，避免占住投屏的那条通道。 */
class DeviceLink(
    val usb: Boolean,
    val host: String,
    val port: Int,
    val name: String,
    private val held: Dadb?,
) {
    val title: String
        get() {
            val where = if (usb) "USB" else "$host:$port"
            return if (name.isBlank()) where else "$name · $where"
        }

    fun <T> use(context: Context, block: (Dadb) -> T): T {
        synchronized(gate) {
            held?.let { return block(it) }
            return openFresh(context).use(block)
        }
    }

    fun <T> useFresh(context: Context, block: (Dadb) -> T): T {
        synchronized(gate) {
            val dadb = openFresh(context)
            transfer = dadb
            try {
                return block(dadb)
            } finally {
                if (transfer === dadb) transfer = null
                runCatching { dadb.close() }
            }
        }
    }

    fun cancelTransfer() {
        runCatching { transfer?.close() }
    }

    fun close() {
        runCatching { held?.close() }
    }

    private fun openFresh(context: Context): Dadb {
        val key = AdbKeyStore.getOrCreate(context)
        return if (usb) {
            UsbAdb.connectReady(context, key)
        } else {
            Dadb.create(host, port, key, connectTimeout = 10_000, socketTimeout = 0)
        }
    }

    companion object {
        private val gate = Any()

        @Volatile var current: DeviceLink? = null
        var selectedTab: Int = 0

        @Volatile private var transfer: Dadb? = null

        fun hold(link: DeviceLink) {
            val prev = current
            current = link
            if (prev != null && prev !== link) prev.close()
        }

        fun clear() {
            val prev = current
            current = null
            prev?.close()
        }

        fun openWifi(context: Context, host: String, port: Int): DeviceLink {
            val dadb = Dadb.create(
                host,
                port,
                AdbKeyStore.getOrCreate(context),
                connectTimeout = 10_000,
                socketTimeout = 0,
            )
            val opened = runCatching { read(dadb, usb = false, host = host, port = port, keep = true) }
            if (opened.isFailure) dadb.close()
            return opened.getOrThrow()
        }

        fun openUsb(context: Context): DeviceLink {
            val dadb = UsbAdb.connectReady(context, AdbKeyStore.getOrCreate(context))
            return dadb.use { read(it, usb = true, host = "", port = 0, keep = false) }
        }

        private fun read(dadb: Dadb, usb: Boolean, host: String, port: Int, keep: Boolean): DeviceLink {
            val ping = dadb.shell("echo ok").allOutput
            check(ping.contains("ok")) { "连接没有应答" }
            val name = dadb.shell("getprop ro.product.model").allOutput
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
            return DeviceLink(usb, host, port, name, if (keep) dadb else null)
        }
    }
}

internal fun shellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"
