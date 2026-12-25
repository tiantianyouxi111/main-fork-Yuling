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
import kotlinx.coroutines.delay

@Composable
internal fun AboutSettingsSection(dark: Boolean, interactive: Boolean) {
    val context = LocalContext.current
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val version = BuildConfig.VERSION_NAME
    val updateSource = remember(context) { YulingUpdater.source(context) }
    val updateState by YulingUpdater.ui.collectAsState()
    val updating = updateState.phase == YulingUpdater.Phase.CHECKING || updateState.phase == YulingUpdater.Phase.DOWNLOADING
    var licenseDoc by remember { mutableStateOf<LicenseDoc?>(null) }

    licenseDoc?.let { doc -> LicenseDocumentView(doc, dark) { licenseDoc = null } }
    if (licenseDoc == null) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        WindowGroup(null, dark) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                BasicText("folia-xinxin v$version", style = TextStyle(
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
            AboutAction(
                title = "检查更新",
                detail = updateState.message.ifBlank {
                    "检查folia-xinxin新版本，App 内下载校验并直接调起系统安装器"
                },
                ink = ink,
                accent = accent,
                enabled = interactive && !updating,
                progress = if (updateState.phase == YulingUpdater.Phase.DOWNLOADING) updateState.progress else null,
            ) {
                YulingUpdater.checkForUpdates(context, version)
            }
            AboutInfo("更新源", updateSource, ink)
            AboutInfo("下载线路", "国内镜像优先（gh-proxy.com / ghproxy.net / ghfast.top），失败自动回退 GitHub 直连", ink)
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
            AboutInfo("folia-xinxin", "版本 $version", ink)
            AboutInfo("本项目基于 Folia-rust 二次开发", null, ink)
            AboutInfo("包名", context.packageName, ink)
            AboutInfo("许可", "GNU Affero General Public License v3.0", ink)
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
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("folia-xinxin用户交流群", "1130479879"))
                copiedGroup = true
            }
            AboutAction(
                "QQ folia-xinxin官方频道",
                if (copiedChannel) "频道号 pd35160550 · 已复制" else "频道号 pd35160550 · 点按复制",
                ink, accent, enabled = interactive,
            ) {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("folia-xinxin QQ 官方频道", "pd35160550"))
                copiedChannel = true
            }
        }
        WindowGroup("开源许可", dark) {
            LicenseDoc.entries.forEach { doc ->
                AboutAction(
                    doc.title,
                    when (doc) {
                        LicenseDoc.Notice -> "修改日期与逐条改动，AGPL-3.0 第 5(a) 条要求的显著通知"
                        LicenseDoc.License -> "GNU Affero General Public License v3.0 全文"
                        LicenseDoc.ThirdParty -> "上游项目、内置源码、Rust 与 Android 依赖、预编译库、素材"
                    },
                    ink, accent, enabled = interactive,
                ) { licenseDoc = doc }
            }
            AboutAction(
                "源代码",
                "github.com/tiantianyouxi111/main-fork-Yuling · 与安装包版本对应，AGPL-3.0 要求一并提供",
                ink, accent, enabled = interactive,
            ) {
                runCatching {
                    context.startActivity(android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/tiantianyouxi111/main-fork-Yuling"),
                    ))
                }
            }
        }
    }
}

@Composable
private fun AboutAction(title: String, detail: String, ink: Color, accent: Color,
                        enabled: Boolean, progress: Int? = null, onClick: () -> Unit) {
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
        if (progress != null && progress >= 0) {
            val fraction = (progress.coerceIn(0, 100) / 100f)
            Box(Modifier.fillMaxWidth().padding(top = 2.dp).height(4.dp)
                .clip(RoundedCornerShape(2.dp)).background(ink.copy(alpha = .10f))) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp)).background(accent))
            }
        }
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
