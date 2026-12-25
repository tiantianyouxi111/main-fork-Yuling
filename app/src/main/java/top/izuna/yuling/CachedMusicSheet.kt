// Online audio cache manager: list fully cached songs for offline playback and clear the cache.
package top.izuna.yuling

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.izuna.yuling.bridge.CachedMusicSnapshot
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.spatial.SceneGlyph
import top.izuna.yuling.spatial.drawSceneGlyph
import top.izuna.yuling.spatial.sceneInk

internal fun formatCacheSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (index == 0) "${bytes} B" else String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}

@Composable
internal fun CachedMusicSheet(
    bridge: FoliaBridge,
    frost: FrostBackdrop?,
    dark: Boolean,
    onPlayed: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = FoliaApp.from(context)
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<CachedMusicSnapshot?>(null) }
    var confirmingClear by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val cacheEnabled = remember { runCatching { bridge.cacheOnlineAudio() }.getOrDefault(true) }
    val tracks = snapshot?.tracks.orEmpty()

    suspend fun refresh() {
        val next = withContext(Dispatchers.IO) { runCatching { bridge.cachedMusic() }.getOrNull() }
        if (next != null) snapshot = next
    }

    LaunchedEffect(app.cacheVersion) {
        while (isActive) {
            refresh()
            delay(1200L)
        }
    }
    LaunchedEffect(confirmingClear) {
        if (confirmingClear) {
            delay(3000L)
            confirmingClear = false
        }
    }
    BackHandler(onBack = onDismiss)

    fun playAt(index: Int) {
        if (index !in tracks.indices) return
        if (!AudioFocus.acquire(context, bridge)) {
            Toast.makeText(context, "无法开始播放", Toast.LENGTH_SHORT).show()
            return
        }
        PlaybackIntent.userPlaying()
        val list = tracks
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { bridge.playTracks(list, index) }.isSuccess
            }
            PlaybackService.requestRefresh()
            if (ok) {
                onPlayed()
                onDismiss()
            } else {
                Toast.makeText(context, "播放失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun clearCache() {
        if (clearing) return
        clearing = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { bridge.clearCachedMusic() }.isSuccess
            }
            clearing = false
            confirmingClear = false
            if (ok) {
                snapshot = CachedMusicSnapshot(emptyList(), 0L)
                app.cacheVersion++
                onPlayed()
                Toast.makeText(context, "缓存已清空", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "清空缓存失败", Toast.LENGTH_SHORT).show()
            }
            refresh()
        }
    }

    val surfaceBg = if (frost != null) {
        Modifier.frostedBackdrop(frost, dark)
    } else {
        Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
    }
    val borderStroke = if (dark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.34f))
            .pointerInput(Unit) { detectTapGestures { onDismiss() } }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 16.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 480.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(28.dp))
                .then(surfaceBg)
                .border(1.dp, borderStroke, RoundedCornerShape(28.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(horizontal = 20.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    WindowText("已缓存歌曲", ink, 22, FontWeight.SemiBold, lineHeight = 28)
                    WindowText(
                        if (tracks.isEmpty()) "暂无缓存" else "${tracks.size} 首 · ${formatCacheSize(snapshot?.totalBytes ?: 0L)} · 没网也能听",
                        ink.copy(alpha = 0.55f),
                        12,
                        lineHeight = 18,
                    )
                }
                Box(
                    Modifier.size(36.dp)
                        .clip(CircleShape)
                        .background(ink.copy(alpha = 0.07f))
                        .semantics { contentDescription = "关闭已缓存歌曲面板" }
                        .springPress().clickable(role = Role.Button, onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(16.dp)) {
                        scale(size.width / 24f, size.height / 24f, Offset.Zero) {
                            drawSceneGlyph(SceneGlyph.Close, ink.copy(alpha = 0.78f))
                        }
                    }
                }
            }

            WindowText(
                "播过的在线歌曲会自动保存到本机；断网后在这里仍能直接播放。",
                ink.copy(alpha = 0.62f),
                13,
                lineHeight = 19,
            )
            if (!cacheEnabled) {
                Box(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(accent.copy(alpha = 0.12f))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    WindowText(
                        "联网缓存已关闭，仅保留之前已缓存的歌曲。可在「设置 → 播放」重新开启。",
                        ink.copy(alpha = 0.78f),
                        12,
                        lineHeight = 18,
                    )
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val playInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier.weight(1f).height(42.dp)
                        .clip(RoundedCornerShape(21.dp))
                        .background(if (tracks.isEmpty()) ink.copy(alpha = 0.08f) else accent)
                        .semantics { contentDescription = "播放全部缓存歌曲" }
                        .springPress().clickable(
                            interactionSource = playInteraction,
                            indication = null,
                            enabled = tracks.isNotEmpty(),
                            role = Role.Button,
                        ) { playAt(0) },
                    contentAlignment = Alignment.Center,
                ) {
                    WindowText(
                        "播放全部",
                        if (tracks.isEmpty()) ink.copy(alpha = 0.4f) else Color.White,
                        14,
                        FontWeight.SemiBold,
                        lineHeight = 20,
                    )
                }
                val clearInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier.height(42.dp)
                        .clip(RoundedCornerShape(21.dp))
                        .background(ink.copy(alpha = 0.07f))
                        .semantics { contentDescription = "清空缓存" }
                        .springPress().clickable(
                            interactionSource = clearInteraction,
                            indication = null,
                            enabled = tracks.isNotEmpty() && !clearing,
                            role = Role.Button,
                        ) {
                            if (confirmingClear) clearCache() else confirmingClear = true
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WindowText(
                        when {
                            clearing -> "清空中…"
                            confirmingClear -> "再点一次清空"
                            else -> "清空缓存"
                        },
                        if (tracks.isEmpty()) ink.copy(alpha = 0.35f) else if (confirmingClear) Color(0xFFE5484D) else ink.copy(alpha = 0.78f),
                        13,
                        FontWeight.Medium,
                        lineHeight = 19,
                    )
                }
            }

            val current = snapshot
            when {
                current == null -> Box(
                    Modifier.fillMaxWidth().height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WindowText("正在读取缓存…", ink.copy(alpha = 0.55f), 13, lineHeight = 19)
                }
                tracks.isEmpty() -> Box(
                    Modifier.fillMaxWidth().height(120.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    WindowText("还没有缓存歌曲，先联网随便播一首吧", ink.copy(alpha = 0.55f), 13, lineHeight = 19)
                }
                else -> LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(tracks, key = { index, track -> "${track.provider}-${track.onlineId}-${track.path}-$index" }) { index, track ->
                        CachedMusicRow(track, dark, accent) { playAt(index) }
                    }
                }
            }
        }
    }
}

@Composable
private fun CachedMusicRow(
    track: LibraryTrack,
    dark: Boolean,
    accent: Color,
    onPlay: () -> Unit,
) {
    val ink = sceneInk(dark)
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ink.copy(alpha = 0.045f))
            .semantics(mergeDescendants = true) { contentDescription = "播放 ${track.title}" }
            .springPress().clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onPlay,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(38.dp).clip(CircleShape).background(accent.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.size(14.dp)) {
                scale(size.width / 24f, size.height / 24f, Offset.Zero) {
                    drawSceneGlyph(SceneGlyph.Play, accent)
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            WindowText(
                track.title.ifBlank { "未知歌曲" },
                ink,
                14,
                FontWeight.Medium,
                lineHeight = 20,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val subtitle = listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · ")
            WindowText(
                subtitle.ifBlank { "本地缓存" },
                ink.copy(alpha = 0.55f),
                12,
                lineHeight = 17,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (track.durationSeconds > 0.0) {
            WindowText(formatTime(track.durationSeconds), ink.copy(alpha = 0.5f), 12, lineHeight = 17)
        }
    }
}