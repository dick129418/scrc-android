package com.scrc.android

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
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

    fun pullApk(context: Context, link: DeviceLink, label: String, pkg: String): Int {
        return link.useFresh(context) { dadb ->
            val paths = parsePmPath(dadb.shell("pm path ${shellQuote(pkg)}").allOutput)
            check(paths.isNotEmpty()) { "没有找到安装包" }
            val safe = label.replace(Regex("""[\\/:*?"<>|]"""), "_").ifBlank { pkg }
            val tmpDir = File(context.cacheDir, "pull-$pkg").apply {
                deleteRecursively()
                mkdirs()
            }
            try {
                paths.forEachIndexed { index, remote ->
                    val name = localApkName(safe, remote, paths.size)
                    val tmp = File(tmpDir, "$index.apk")
                    dadb.pull(tmp, remote)
                    saveDownload(context, name, tmp)
                }
                paths.size
            } finally {
                tmpDir.deleteRecursively()
            }
        }
    }

    internal fun parsePmPath(raw: String): List<String> = raw.lineSequence()
        .map { it.trim().removePrefix("package:") }
        .filter { it.startsWith("/") }
        .toList()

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

    private fun localApkName(label: String, remote: String, count: Int): String {
        if (count == 1) return "$label.apk"
        val part = remote.substringAfterLast('/').removeSuffix(".apk")
        val suffix = if (part.isBlank() || part == "base") "" else "-$part"
        return "$label$suffix.apk"
    }

    private fun saveDownload(context: Context, name: String, file: File) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("无法写入下载目录")
            context.contentResolver.openOutputStream(uri)?.use { out ->
                file.inputStream().use { it.copyTo(out) }
            } ?: error("无法写入下载目录")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            file.copyTo(File(dir, name), overwrite = true)
        }
    }

    private fun lastLine(text: String) = text.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() }
}
