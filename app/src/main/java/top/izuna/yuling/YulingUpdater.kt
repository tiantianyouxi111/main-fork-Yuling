// In-app update channel: reads a manifest page, downloads the APK and hands it to the installer.
package top.izuna.yuling

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal object YulingUpdater {
    /** 兜底通道：资源、BuildConfig 都拿不到时用它，绝不让「未配置」出现在用户眼里。 */
    private const val FALLBACK_SOURCE = "https://4mn06zfjx0bbm.doubao.link/app/app_17k637eefw7"

    /**
     * 更新源要在运行时读，不能直接用 BuildConfig 常量：
     * BuildConfig 的 String 是编译期常量，增量构建里旧的空值会被折进字节码 ——
     * 出现过「包里有地址、界面上写未配置」的情况。资源字符串每次都跟着构建重新合并。
     */
    /** build.gradle.kts 在没传 YULING_UPDATE_SOURCE 时把资源写成 "none" 占位，它不是网址。 */
    private const val UNSET_SOURCE = "none"

    fun source(context: Context): String {
        val fromResource = runCatching { context.getString(R.string.update_source) }.getOrNull().orEmpty()
        val resource = fromResource.trim().takeUnless { it.equals(UNSET_SOURCE, ignoreCase = true) }.orEmpty()
        return resource
            .ifBlank { BuildConfig.UPDATE_SOURCE.trim() }
            .ifBlank { FALLBACK_SOURCE }
    }

    data class Info(val version: String, val url: String, val notes: String)

    fun check(context: Context, source: String = source(context)): Info? {
        if (source.isBlank()) return null
        val text = runCatching { fetch(source, 24_000) }.getOrNull() ?: return null
        val block = Regex("@@MANIFEST@@(.*?)@@/MANIFEST@@", RegexOption.DOT_MATCHES_ALL)
            .find(text)?.groupValues?.getOrNull(1)?.trim() ?: return null
        val json = runCatching { JSONObject(block) }.getOrNull() ?: return null
        val version = json.optString("version").ifBlank { return null }
        val url = json.optString("url").ifBlank { return null }
        return Info(version, url, json.optString("notes"))
    }

    fun isNewer(candidate: String, current: String): Boolean {
        fun numbers(value: String) = value.split('-', '+').first()
            .split('.').mapNotNull { it.trim().toIntOrNull() }
        val a = numbers(candidate)
        val b = numbers(current)
        for (index in 0 until maxOf(a.size, b.size)) {
            val left = a.getOrElse(index) { 0 }
            val right = b.getOrElse(index) { 0 }
            if (left != right) return left > right
        }
        return false
    }

    fun download(context: Context, url: String, expectedVersion: String? = null, onProgress: (Int) -> Unit = {}): File? = runCatching {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "Yuling-update.apk")
        // A previous attempt may already have fetched the very same build (for example the
        // install-permission prompt interrupted it); reuse it instead of pulling 40 MB again.
        if (target.length() > 1_000_000L) {
            val existing = context.packageManager.getPackageArchiveInfo(target.absolutePath, 0)
            if (existing?.packageName == context.packageName &&
                (expectedVersion == null || existing.versionName == expectedVersion)) return@runCatching target
        }
        dir.listFiles()?.forEach { it.delete() }
        val connection = open(url)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code from ${connection.url}")
            val total = connection.contentLengthLong
            val length = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            val known = if (total > 0) total else length
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (known > 0) {
                            val percent = (copied * 100 / known).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) { lastPercent = percent; onProgress(percent) }
                        } else if (copied / (4 * 1024 * 1024) != (copied - read) / (4 * 1024 * 1024)) {
                            onProgress(-1)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (target.length() <= 1_000_000L) throw IllegalStateException("downloaded ${target.length()} bytes")
        val archive = context.packageManager.getPackageArchiveInfo(target.absolutePath, 0)
            ?: throw IllegalStateException("not an apk")
        if (archive.packageName != context.packageName) throw IllegalStateException("package mismatch: ${archive.packageName}")
        target
    }.onFailure { android.util.Log.w("YulingUpdater", "download failed for $url", it) }.getOrNull()

    /** One manual hop loop: HttpURLConnection skips some cross-host redirects on older devices. */
    private fun open(address: String): HttpURLConnection {
        var current = address
        repeat(6) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 30_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Yuling-Updater")
                setRequestProperty("Accept", "*/*")
            }
            if (connection.responseCode in 300..399) {
                val location = connection.getHeaderField("Location") ?: return connection
                connection.disconnect()
                current = URL(URL(current), location).toString()
                return@repeat
            }
            return connection
        }
        throw IllegalStateException("too many redirects")
    }

    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return false
        }
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        }.getOrNull() ?: return false
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = android.content.ClipData.newRawUri("apk", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
        val installer = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(installer) }.isSuccess
    }

    private fun fetch(address: String, timeout: Int): String {
        val connection = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeout
            readTimeout = timeout
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Yuling-Updater")
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    }
}
