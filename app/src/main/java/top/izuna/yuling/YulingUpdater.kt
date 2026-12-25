// In-app update channel: checks our own GitHub Releases, downloads the APK and hands it to the installer.
package top.izuna.yuling

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

internal object YulingUpdater {
    enum class Phase { IDLE, CHECKING, DOWNLOADING, READY, INSTALLING, UP_TO_DATE, ERROR }

    /** UI state for Settings -> About -> Update; held here so downloads survive page switches. */
    data class UiState(
        val phase: Phase = Phase.IDLE,
        val message: String = "",
        val progress: Int = -1,
        val newVersion: String = "",
        val apkPath: String = "",
    )

    private val _ui = MutableStateFlow(UiState())
    val ui: StateFlow<UiState> = _ui.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var activeJob: Job? = null
    private var awaitingPermission = false

    /** folia-xinxin自己的发布仓库，只从这里检查更新，不跟随上游。 */
    const val RELEASES_URL = "https://github.com/tiantianyouxi111/main-fork-Yuling/releases"
    private const val REPO = "tiantianyouxi111/main-fork-Yuling"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"

    /**
     * 国内 GitHub Releases 加速线路；按顺序尝试，全部失败后回退 GitHub 直连。
     * 下载完成后会校验包名、版本号和签名证书，镜像内容不对不会被安装。
     */
    private val MIRROR_PREFIXES = listOf(
        "https://gh-proxy.com/",
        "https://ghproxy.net/",
        "https://ghfast.top/",
    )

    /** 更新源固定为folia-xinxin自己的 GitHub Releases 页面，不再读取构建环境的旧清单地址。 */
    @Suppress("UNUSED_PARAMETER")
    fun source(context: Context): String = RELEASES_URL

    data class Info(val version: String, val url: String, val notes: String)

    /**
     * One tap from Settings -> About -> Update: check the latest release, download it through
     * mirrors, validate package/signature, then open the system installer. If a newer build was
     * already downloaded (for example the install-permission prompt interrupted it), reuse it.
     */
    fun checkForUpdates(context: Context, currentVersion: String) {
        if (activeJob?.isActive == true) return
        val app = context.applicationContext
        activeJob = scope.launch {
            val state = _ui.value
            val cached = state.apkPath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
            if (cached != null && state.newVersion.isNotBlank() &&
                state.phase in setOf(Phase.READY, Phase.INSTALLING) &&
                isNewer(state.newVersion, currentVersion)
            ) {
                launchInstaller(app, cached, state.newVersion)
                return@launch
            }
            _ui.value = UiState(Phase.CHECKING, message = "正在检查 GitHub Releases…")
            val info = withContext(Dispatchers.IO) { check(app) }
            if (info == null) {
                _ui.value = UiState(Phase.ERROR, message = "检查失败：无法连接 GitHub Releases，请检查网络后重试")
                return@launch
            }
            if (!isNewer(info.version, currentVersion)) {
                _ui.value = UiState(Phase.UP_TO_DATE, message = "已是最新版本 v$currentVersion")
                return@launch
            }
            _ui.value = UiState(
                Phase.DOWNLOADING,
                message = "发现新版本 v${info.version}，准备下载…",
                progress = -1,
                newVersion = info.version,
            )
            var route = ""
            val onProgress: (Int) -> Unit = { percent ->
                val via = if (route.isNotBlank()) "（$route）" else ""
                _ui.value = _ui.value.copy(
                    phase = Phase.DOWNLOADING,
                    progress = percent,
                    message = if (percent >= 0) "正在下载 v${info.version}$via $percent%" else "正在下载 v${info.version}$via…",
                )
            }
            val onRoute: (String) -> Unit = { label ->
                route = label
                _ui.value = _ui.value.copy(
                    phase = Phase.DOWNLOADING,
                    progress = -1,
                    message = "正在通过${label}下载 v${info.version}…",
                )
            }
            val file = withContext(Dispatchers.IO) {
                download(app, info.url, info.version, onProgress, onRoute) ?: run {
                    delay(1_200)
                    _ui.value = _ui.value.copy(progress = -1, message = "当前线路下载失败，正在重试其他线路…")
                    download(app, info.url, info.version, onProgress, onRoute)
                }
            }
            if (file == null) {
                _ui.value = UiState(
                    Phase.ERROR,
                    message = "下载失败：国内镜像与 GitHub 直连均不可用，或安装包校验未通过",
                )
                return@launch
            }
            _ui.value = UiState(
                Phase.READY,
                message = "v${info.version} 下载完成，准备调起系统安装器…",
                progress = 100,
                newVersion = info.version,
                apkPath = file.absolutePath,
            )
            launchInstaller(app, file, info.version)
        }
    }

    /** Opens the installer; asks for "install unknown apps" permission first when needed. */
    private fun launchInstaller(context: Context, apk: File, version: String) {
        if (!apk.isFile || apk.length() <= 1_000_000L) {
            _ui.value = UiState(Phase.ERROR, message = "安装包已失效，请重新点“检查更新”")
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            awaitingPermission = true
            _ui.value = _ui.value.copy(
                phase = Phase.READY,
                progress = 100,
                message = "v$version 已下载，请允许“folia-xinxin”安装未知应用；返回后会自动调起安装",
            )
            val opened = runCatching {
                context.startActivity(Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (!opened) {
                awaitingPermission = false
                _ui.value = _ui.value.copy(
                    phase = Phase.ERROR,
                    message = "无法打开安装权限设置，请在系统设置中允许folia-xinxin安装未知应用",
                )
            }
            return
        }
        awaitingPermission = false
        val launched = install(context, apk)
        _ui.value = _ui.value.copy(
            phase = if (launched) Phase.INSTALLING else Phase.READY,
            message = if (launched) "已调起系统安装器，请确认安装 v$version" else "无法调起系统安装器，请再点一次“检查更新”重试",
        )
    }

    /** Call from Activity.onResume: after the user grants install permission, continue immediately. */
    @Suppress("UNUSED_PARAMETER")
    fun onHostResume(context: Context) {
        if (!awaitingPermission) return
        val app = context.applicationContext
        val state = _ui.value
        val apk = state.apkPath.takeIf { it.isNotBlank() }?.let(::File)
        awaitingPermission = false
        if (apk == null || !apk.isFile) {
            _ui.value = UiState(Phase.ERROR, message = "安装包已失效，请重新点“检查更新”")
            return
        }
        val allowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || app.packageManager.canRequestPackageInstalls()
        if (!allowed) {
            _ui.value = state.copy(
                phase = Phase.READY,
                message = "尚未允许安装未知应用，点“检查更新”可重新打开授权页",
            )
            return
        }
        val launched = install(app, apk)
        _ui.value = state.copy(
            phase = if (launched) Phase.INSTALLING else Phase.READY,
            message = if (launched) "安装权限已开启，已调起系统安装器，请确认安装 v${state.newVersion}"
            else "安装权限已开启，请再点一次“检查更新”调起安装",
        )
    }

    /**
     * 先解析 GitHub Releases 网页（不受 API 匿名限流影响），失败后再走 GitHub API。
     */
    @Suppress("UNUSED_PARAMETER")
    fun check(context: Context, source: String = source(context)): Info? {
        return checkFromReleasesPage() ?: checkFromApi()
    }

    private fun checkFromReleasesPage(): Info? = runCatching {
        val page = fetchResolved("$RELEASES_URL/latest", 20_000) ?: return null
        val finalUrl = page.second
        val tag = finalUrl.substringAfter("/releases/tag/", "")
            .substringBefore('?')
            .substringBefore('#')
            .trim()
        if (tag.isEmpty()) return null
        val version = versionFromTag(tag)
        val assetsHtml = fetch("$RELEASES_URL/expanded_assets/$tag", 20_000)
        val links = APK_HREF.findAll(assetsHtml)
            .map { it.groupValues[1] }
            .filterNot { it.contains("sha256", ignoreCase = true) || it.contains(".sha", ignoreCase = true) }
            .toList()
        if (links.isEmpty()) return null
        val selected = links.firstOrNull { it.contains(version, ignoreCase = true) } ?: links.first()
        val url = if (selected.startsWith("http://") || selected.startsWith("https://")) selected
        else "https://github.com$selected"
        Info(version, url, "")
    }.getOrNull()

    private fun checkFromApi(): Info? = runCatching {
        val text = fetch(API_LATEST, 16_000)
        val json = JSONObject(text)
        if (json.optBoolean("draft")) return null
        val tag = json.optString("tag_name").ifBlank { return null }
        val version = versionFromTag(tag)
        val assets = json.optJSONArray("assets") ?: return null
        var fallbackUrl: String? = null
        var preferredUrl: String? = null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            val name = asset.optString("name")
            val url = asset.optString("browser_download_url")
            if (!name.endsWith(".apk", ignoreCase = true) || url.isBlank()) continue
            if (fallbackUrl == null) fallbackUrl = url
            if (preferredUrl == null &&
                (name.contains(version, ignoreCase = true) || name.contains(tag, ignoreCase = true))
            ) {
                preferredUrl = url
            }
        }
        val url = preferredUrl ?: fallbackUrl ?: return null
        Info(version, url, json.optString("body"))
    }.getOrNull()

    private fun versionFromTag(tag: String): String {
        return Regex("""\d+(?:\.\d+)+""").find(tag)?.value
            ?: tag.trim().removePrefix("v").removePrefix("V")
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

    fun download(
        context: Context,
        url: String,
        expectedVersion: String? = null,
        onProgress: (Int) -> Unit = {},
        onRoute: (String) -> Unit = {},
    ): File? {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "Yuling-update.apk")
        // A previous attempt may already have fetched the very same build (for example the
        // install-permission prompt interrupted it); reuse it instead of pulling 40 MB again.
        if (target.length() > 1_000_000L && isValidApk(context, target, expectedVersion)) {
            return target
        }
        dir.listFiles()?.forEach { it.delete() }

        val routes = buildList {
            MIRROR_PREFIXES.forEachIndexed { index, prefix ->
                add((if (index == 0) "国内镜像" else "国内镜像 ${index + 1}") to (prefix + url))
            }
            add("GitHub 直连" to url)
        }
        for ((label, address) in routes) {
            onRoute(label)
            onProgress(0)
            val ok = runCatching {
                downloadOnce(address, target, onProgress)
                if (!isValidApk(context, target, expectedVersion)) {
                    throw IllegalStateException("downloaded apk failed validation")
                }
            }.onFailure { android.util.Log.w("YulingUpdater", "download failed via $label: $address", it) }.isSuccess
            if (ok) return target
            target.delete()
        }
        return null
    }

    private fun isValidApk(context: Context, file: File, expectedVersion: String?): Boolean {
        if (file.length() <= 1_000_000L) return false
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
        if (archive.packageName != context.packageName) return false
        if (expectedVersion != null &&
            normalizeVersionName(archive.versionName) != normalizeVersionName(expectedVersion)
        ) {
            return false
        }
        val installed = runCatching { pm.getPackageInfo(context.packageName, flags) }.getOrNull()
        var installedSigners = signerBytes(installed)
        var archiveSigners = signerBytes(archive)
        if (installedSigners.isEmpty() || archiveSigners.isEmpty()) {
            @Suppress("DEPRECATION")
            val legacyFlags = PackageManager.GET_SIGNATURES
            installedSigners = signerBytes(runCatching { pm.getPackageInfo(context.packageName, legacyFlags) }.getOrNull())
            archiveSigners = signerBytes(pm.getPackageArchiveInfo(file.absolutePath, legacyFlags))
        }
        return installedSigners.isNotEmpty() && installedSigners == archiveSigners
    }

    private fun normalizeVersionName(value: String?): String =
        value.orEmpty().trim().removePrefix("v").removePrefix("V").split('-', '+').first()

    private fun signerBytes(info: PackageInfo?): Set<List<Byte>> {
        if (info == null) return emptySet()
        if (Build.VERSION.SDK_INT >= 28) {
            val signatures = info.signingInfo?.apkContentsSigners
            if (signatures != null && signatures.isNotEmpty()) {
                return signatures.map { it.toByteArray().toList() }.toSet()
            }
        }
        @Suppress("DEPRECATION")
        val legacy = info.signatures ?: return emptySet()
        return legacy.map { it.toByteArray().toList() }.toSet()
    }

    private fun downloadOnce(address: String, target: File, onProgress: (Int) -> Unit) {
        val connection = open(address)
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
    }

    /** One manual hop loop: HttpURLConnection skips some cross-host redirects on older devices. */
    private fun open(
        address: String,
        connectTimeoutMs: Int = 30_000,
        readTimeoutMs: Int = 60_000,
    ): HttpURLConnection {
        var current = address
        repeat(6) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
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
        val connection = open(address, timeout, timeout)
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code from ${connection.url}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun fetchResolved(address: String, timeout: Int): Pair<String, String>? {
        val connection = open(address, timeout, timeout)
        try {
            val code = connection.responseCode
            if (code !in 200..299) return null
            val text = connection.inputStream.bufferedReader().use { it.readText() }
            return text to connection.url.toString()
        } finally {
            connection.disconnect()
        }
    }

    private val APK_HREF = Regex("""href="([^"]*/releases/download/[^"]+\.apk)(?:\?[^"]*)?""", RegexOption.IGNORE_CASE)
}
