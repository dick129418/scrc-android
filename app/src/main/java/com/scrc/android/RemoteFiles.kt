package com.scrc.android

import android.content.Context
import dadb.Dadb
import okio.buffer
import okio.source
import java.io.File

data class SendResult(
    val remotePath: String,
    val installedPkg: String?,
    val installError: String?,
)

object RemoteFiles {
    private const val DOWNLOAD = "/sdcard/Download"
    private const val MODE = 420

    fun send(context: Context, link: DeviceLink, file: File, displayName: String): SendResult {
        val apk = displayName.endsWith(".apk", true)
        val pkg = if (apk) archivePackage(context, file) else null
        return link.useFresh(context) { dadb ->
            dadb.shell("mkdir -p $DOWNLOAD")
            val remote = "$DOWNLOAD/${uniqueName(dadb, displayName)}"
            file.source().buffer().use { dadb.push(it, remote, MODE, file.lastModified()) }
            if (!apk) return@useFresh SendResult(remote, null, null)
            val out = dadb.shell("pm install -r -t ${shellQuote(remote)}").allOutput
            if (out.contains("Success")) SendResult(remote, pkg, null)
            else SendResult(remote, null, lastLine(out) ?: "安装失败")
        }
    }

    fun installLocal(context: Context, link: DeviceLink, label: String, pkg: String, apks: List<String>, withData: Boolean) {
        check(apks.isNotEmpty()) { "没有安装包" }
        link.useFresh(context) { dadb ->
            if (apks.size <= 1) {
                val file = File(apks.first())
                dadb.shell("mkdir -p $DOWNLOAD")
                val remote = "$DOWNLOAD/${uniqueName(dadb, "$label.apk")}"
                file.source().buffer().use { dadb.push(it, remote, MODE, file.lastModified()) }
                val out = dadb.shell("pm install -r -t ${shellQuote(remote)}").allOutput
                check(out.contains("Success")) { lastLine(out) ?: "安装失败" }
            } else {
                installSplits(dadb, apks)
            }
            if (withData) pushExternalData(dadb, pkg)
        }
    }

    fun openApp(context: Context, link: DeviceLink, pkg: String) {
        link.use(context) { dadb ->
            dadb.shell("monkey -p ${shellQuote(pkg)} -c android.intent.category.LAUNCHER 1")
        }
    }

    fun hasReadableData(pkg: String): Boolean {
        fun ok(path: String): Boolean {
            val dir = File(path)
            return dir.isDirectory && dir.canRead() && !dir.list().isNullOrEmpty()
        }
        return ok("/storage/emulated/0/Android/data/$pkg") || ok("/storage/emulated/0/Android/obb/$pkg")
    }

    private fun installSplits(dadb: Dadb, paths: List<String>) {
        val created = dadb.shell("pm install-create -r -t").allOutput
        val id = Regex("""\[(\d+)]""").find(created)?.groupValues?.get(1)
            ?: error(lastLine(created) ?: "无法创建安装")
        paths.forEachIndexed { index, path ->
            val remote = "/data/local/tmp/scrc-part-$index.apk"
            File(path).source().buffer().use { dadb.push(it, remote, MODE, System.currentTimeMillis()) }
            val wrote = dadb.shell("pm install-write $id $index.apk ${shellQuote(remote)}").allOutput
            check(wrote.contains("Success")) { lastLine(wrote) ?: "写入安装包失败" }
        }
        val committed = dadb.shell("pm install-commit $id").allOutput
        check(committed.contains("Success")) { lastLine(committed) ?: "安装失败" }
    }

    private fun pushExternalData(dadb: Dadb, pkg: String) {
        val roots = listOf(
            File("/storage/emulated/0/Android/data/$pkg") to "/sdcard/Android/data/$pkg",
            File("/storage/emulated/0/Android/obb/$pkg") to "/sdcard/Android/obb/$pkg",
        )
        for ((local, remoteRoot) in roots) {
            if (!local.isDirectory || !local.canRead()) continue
            local.walkTopDown().filter { it.isFile }.forEach { file ->
                val dest = "$remoteRoot/${file.relativeTo(local).invariantSeparatorsPath}"
                dadb.shell("mkdir -p ${shellQuote(dest.substringBeforeLast('/'))}")
                file.source().buffer().use { dadb.push(it, dest, MODE, file.lastModified()) }
            }
        }
    }

    private fun uniqueName(dadb: Dadb, fileName: String): String {
        val safe = fileName.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { "file" }
        if (!exists(dadb, "$DOWNLOAD/$safe")) return safe
        val dot = safe.lastIndexOf('.').takeIf { it > 0 } ?: safe.length
        val base = safe.substring(0, dot)
        val ext = safe.substring(dot)
        var index = 2
        while (exists(dadb, "$DOWNLOAD/$base ($index)$ext") && index < 100) index++
        return "$base ($index)$ext"
    }

    private fun exists(dadb: Dadb, path: String) = dadb.shell("ls ${shellQuote(path)}").exitCode == 0

    @Suppress("DEPRECATION")
    private fun archivePackage(context: Context, file: File): String? =
        context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.packageName

    private fun lastLine(text: String) = text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
}
