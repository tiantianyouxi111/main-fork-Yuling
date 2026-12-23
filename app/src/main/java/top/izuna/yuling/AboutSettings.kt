// Settings -> About: version card, manual update check, update source and project credits.
package top.izuna.yuling

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.izuna.yuling.spatial.sceneInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AboutSettingsSection(dark: Boolean, interactive: Boolean) {
    val context = LocalContext.current
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val version = BuildConfig.VERSION_NAME
    val updateSource = remember(context) { YulingUpdater.source(context) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WindowGroup(null, dark) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText("屿灵 v$version", style = TextStyle(
                    color = ink, fontFamily = FontFamily.Default, fontSize = 24.sp,
                    lineHeight = 30.sp, fontWeight = FontWeight.SemiBold))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("android-arm64", if (version.contains("beta")) "内测版" else "正式版").forEach { chip ->
                        Box(Modifier.background(accent.copy(alpha = .10f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)) {
                            WindowText(chip, accent, 11, lineHeight = 16)
                        }
                    }
                }
            }
        }
        WindowGroup("更新", dark) {
            AboutAction("检查更新",
                when {
                    busy -> status.ifBlank { "正在检查…" }
                    status.isNotBlank() -> status
                    else -> "点击联网检查，发现新版本会自动下载并调起安装"
                },
                ink, accent, enabled = interactive && !busy,
            ) {
                if (updateSource.isBlank()) {
                    status = "未配置更新源：构建时用 YULING_UPDATE_SOURCE 指定清单地址"
                } else {
                busy = true
                status = "正在检查…"
                scope.launch {
                    val info = withContext(Dispatchers.IO) { YulingUpdater.check(context) }
                    if (info == null) {
                        status = "检查失败：更新源不可达"; busy = false
                    } else if (!YulingUpdater.isNewer(info.version, version)) {
                        status = "已是最新版本 $version"; busy = false
                    } else {
                        status = "发现新版本 ${info.version}，开始下载"
                        val progress: (Int) -> Unit = { percent ->
                            status = if (percent >= 0) "正在下载 $percent%" else "正在下载…"
                        }
                        val file = withContext(Dispatchers.IO) {
                            YulingUpdater.download(context, info.url, info.version, progress)
                                ?: run { kotlinx.coroutines.delay(2_000); YulingUpdater.download(context, info.url, info.version, progress) }
                        }
                        busy = false
                        status = if (file == null) "下载失败：网络中断或安装包校验未通过，请稍后重试"
                        else if (!YulingUpdater.install(context, file)) "请先允许 屿灵 安装未知来源应用，再点一次检查更新"
                        else "下载完成，正在调起安装器"
                    }
                }
                }
            }
            AboutInfo("更新源", updateSource.ifBlank { "未配置（构建时用 YULING_UPDATE_SOURCE 指定）" }, ink)
        }
        WindowGroup("诊断", dark) {
            var perfRunning by remember { mutableStateOf(PerfLog.isRunning()) }
            var perfLive by remember { mutableStateOf(PerfLog.live()) }
            LaunchedEffect(perfRunning) {
                while (perfRunning) {
                    perfLive = PerfLog.live()
                    delay(900)
                }
            }
            var compat by remember { mutableStateOf(RenderCompat.enabled) }
            AboutAction("兼容渲染",
                if (compat) "已开启：顶栏与卡片不再做实时模糊，低配机更稳" else "低配机卡顿或掉帧时可开启，牺牲毛玻璃换流畅",
                ink, accent, enabled = interactive,
            ) {
                compat = RenderCompat.toggle(context)
            }
            AboutAction("性能日志",
                when {
                    !perfRunning -> "开启后逐秒采样帧率、掉帧率与最长单帧，仅用于排查卡顿"
                    perfLive.isNotBlank() -> perfLive
                    else -> "正在采样…"
                },
                ink, accent, enabled = interactive,
            ) {
                perfRunning = PerfLog.toggle(context)
                perfLive = PerfLog.live()
            }
            if (perfRunning || PerfLog.isRunning()) {
                AboutAction("分享日志", "把机型、刷新率与帧率统计发出来，便于定位问题", ink, accent,
                    enabled = interactive,
                ) { PerfLog.share(context) }
            }
        }
        WindowGroup("关于", dark) {
            AboutInfo("屿灵", "版本 $version", ink)
            AboutInfo("本项目基于 Folia-rust 二次开发", null, ink)
            AboutInfo("包名", context.packageName, ink)
            var copiedGroup by remember { mutableStateOf(false) }
            var copiedChannel by remember { mutableStateOf(false) }
            LaunchedEffect(copiedGroup) { if (copiedGroup) { delay(1600); copiedGroup = false } }
            LaunchedEffect(copiedChannel) { if (copiedChannel) { delay(1600); copiedChannel = false } }
            AboutAction(
                "用户交流群",
                if (copiedGroup) "群号 1130479879 · 已复制" else "群号 1130479879 · 点按复制",
                ink, accent, enabled = interactive,
            ) {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("屿灵用户交流群", "1130479879"))
                copiedGroup = true
            }
            AboutAction(
                "QQ 屿灵官方频道",
                if (copiedChannel) "频道号 pd35160550 · 已复制" else "频道号 pd35160550 · 点按复制",
                ink, accent, enabled = interactive,
            ) {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("屿灵 QQ 官方频道", "pd35160550"))
                copiedChannel = true
            }
        }
    }
}

@Composable
private fun AboutAction(title: String, detail: String, ink: Color, accent: Color,
                        enabled: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth()
        .springPress().clickable(interactionSource = source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = "$title：$detail" }
        .padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            WindowText(title, if (enabled) ink else ink.copy(alpha = .4f), 15,
                FontWeight.Medium, lineHeight = 22, modifier = Modifier.weight(1f))
            WindowText("›", if (enabled) ink.copy(alpha = .45f) else ink.copy(alpha = .2f), 16, lineHeight = 22)
        }
        WindowText(detail, if (enabled) ink.copy(alpha = .55f) else ink.copy(alpha = .3f), 12, lineHeight = 18)
    }
}

@Composable
private fun AboutInfo(title: String, detail: String?, ink: Color) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)) {
        WindowText(title, ink, 15, FontWeight.Medium, lineHeight = 22)
        if (detail != null) WindowText(detail, ink.copy(alpha = .55f), 12, lineHeight = 18)
    }
}
