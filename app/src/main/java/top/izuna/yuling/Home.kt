// Edge-to-edge world. Insets belong to controls, not to the scene viewport.
package top.izuna.yuling

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Color
import top.izuna.yuling.spatial.SceneLabel
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.izuna.yuling.bridge.CollectionCard
import top.izuna.yuling.bridge.ExploreCard
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.HomeSnapshot
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.bridge.SessionPhase
import top.izuna.yuling.bridge.ScanPhase
import top.izuna.yuling.bridge.SessionSnapshot
import kotlinx.coroutines.Dispatchers
import android.os.SystemClock
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext


internal data class WallItem(
    val key: String,
    val title: String,
    val subtitle: String,
    val path: String,
    val url: String,
    val kind: String,
    val index: Int,
    val section: String,
)

internal val LocalPlayerCoversPage = staticCompositionLocalOf { false }

@Composable
internal fun HomePage(
    bridge: FoliaBridge,
    shell: Shell,
    message: String?,
    notificationsGranted: Boolean,
    onRequestNotifications: () -> Unit,
    onOpenPlayer: () -> Unit,
    playerProgress: androidx.compose.runtime.FloatState,
    playerFootprint: androidx.compose.ui.unit.Dp,
    frost: FrostBackdrop,
    screenCorner: Float,
    onOpenSearch: () -> Unit,
    onPlay: (List<LibraryTrack>, Int) -> Unit,
    onToggle: () -> Unit,
    action: (() -> Unit) -> Unit,
) {
    val app = FoliaApp.from(androidx.compose.ui.platform.LocalContext.current)
    app.appearanceVersion
    val tab = app.homeTab
    val homeLayout = app.displaySettings.homeLayout
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val session by produceState(initialValue = SessionSnapshot(SessionPhase.RESOLVING, "", "", "", ""), bridge, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (isActive) {
                value = withContext(Dispatchers.IO) { runCatching { bridge.sessionSnapshot() }.getOrDefault(value) }
                delay(1_200)
            }
        }
    }
    val home by produceState(initialValue = HomeSnapshot(session, false, "", emptyList(), emptyList()), bridge, tab, session.provider, session.phase, lifecycle) {
        var lastKick = 0L
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (isActive) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        // Kick a refresh only when the feed is empty or stale; polling a warm
                        // feed every second re-fetched the whole catalogue and stuttered scrolling.
                        val now = SystemClock.uptimeMillis()
                        val empty = if (tab == "explore") value.explore.isEmpty() else value.cards.isEmpty()
                        // 出错后不要每秒重试：否则 loading 会反复清空 error，界面永远停在「加载中」。
                        val freshKick = empty && value.error.isEmpty()
                        if (tab != "local" && tab != "custom" && (freshKick || now - lastKick >= 60_000L)) {
                            lastKick = now
                            bridge.beginHome(tab)
                        }
                        bridge.homeSnapshot(tab)
                    }.getOrDefault(value)
                }
                delay(1_000)
            }
        }
    }
    val online = tab != "local"
    val signedIn = session.phase == SessionPhase.SIGNED_IN
    val items = remember(tab, shell.tracks, home.cards, home.explore, signedIn) {
        wallItems(tab, shell.tracks, home, signedIn)
    }
    // 主页没有卡片墙时（未连接平台、本地库为空等）也要有搜索入口：注册一个空列表的首页
    // 搜索会话，顶部胶囊就能出来，打开后默认落在「全网搜索」。
    val navigation = LocalCornerNavigation.current
    val playRef = rememberUpdatedState(onPlay)
    val emptyWall = items.isEmpty()
    val guestSearch = remember(emptyWall, signedIn) {
        if (emptyWall) SearchSession(
            items = emptyList(),
            playingKey = null,
            scopeTitle = "当前主页",
            onJumpToIndex = {},
            onActivateItem = {},
            onPlayOnline = { tracks, index -> playRef.value(tracks, index) },
        ) else null
    }
    DisposableEffect(navigation, guestSearch) {
        if (guestSearch != null) navigation?.homeSearchSession = guestSearch
        onDispose {
            if (guestSearch != null && navigation?.homeSearchSession === guestSearch) {
                navigation?.homeSearchSession = null
            }
        }
    }
    val overlayCovered = LocalPlayerCoversPage.current
    val pageCovered by remember { derivedStateOf { playerProgress.floatValue > .001f } }
    val bottomSafe=WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    val playerInset = playerFootprint + bottomSafe
    val density = androidx.compose.ui.platform.LocalDensity.current
    var controlsInset by remember { mutableStateOf(0.dp) }
    var savedCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var savedCollectionStyle by rememberSaveable { mutableIntStateOf(2) }
    androidx.compose.runtime.LaunchedEffect(tab, session.provider) {
        savedCollectionKey = null
    }
    val openTile = rememberUpdatedState<(WallItem) -> Unit> { item ->
        when (item.kind) {
            "song" -> onPlay(shell.tracks, item.index)
            "fm" -> onPlay(bridge.personalFm(), 0)
            "explore-song" -> onPlay(bridge.exploreTracks(item.section), item.index)
            else -> Unit // Collections stay inside the spatial scene.
        }
    }
    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().then(if (overlayCovered) Modifier.clearAndSetSemantics {} else Modifier).graphicsLayer {
                    val p = playerProgress.floatValue
                    scaleX = playerMix(1f,.85f,playerSmooth(0f,1f,p))
                    scaleY = scaleX
                    alpha = 1f-playerSmooth(.1f,.9f,p)
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(screenCorner.dp)
                    clip = p > 0f
                }) {
                    CompositionLocalProvider(LocalPlayerCoversPage provides (pageCovered || overlayCovered)) {
                        if (tab == "custom") {
                            CustomSourcesPage(bridge, bottomInset = playerInset + controlsInset)
                        } else if (online && session.phase != SessionPhase.SIGNED_IN) {
                            Guest(bridge, session.phase == SessionPhase.RESOLVING)
                        } else if (homeLayout == "grid") {
                            // 网格页签始终留在屏幕上：推荐/专辑/本地为空时在舞台里显示提示，不再整页变成「暂无内容」。
                            FoliaSpatialWall(
                                bridge, items, shell, { openTile.value(it) }, onPlay, onToggle, action,
                                playerInset + controlsInset, frost::sourceFramePresented,
                                layoutMode = "grid",
                                homeLoading = home.loading,
                                homeError = home.error,
                                scanRunning = shell.scan.phase == ScanPhase.RUNNING,
                            )
                        } else if (items.isEmpty()) {
                            if (tab == "local") {
                                LocalEmptyState(
                                    bridge = bridge,
                                    shell = shell,
                                    bottomInset = playerInset + controlsInset,
                                    onOpenScan = { app.localScanSheetOpen = true },
                                )
                            } else {
                                Text(bridge.t("home.loadingLibrary"), modifier = Modifier.align(Alignment.Center).padding(24.dp))
                            }
                        } else {
                            FoliaSpatialWall(
                                bridge, items, shell, { openTile.value(it) }, onPlay, onToggle, action,
                                playerInset + controlsInset, frost::sourceFramePresented,
                                savedCollectionKey = savedCollectionKey,
                                savedCollectionStyle = savedCollectionStyle,
                                onCollectionStateChanged = { key, style ->
                                    savedCollectionKey = key
                                    savedCollectionStyle = style
                                },
                                layoutMode = homeLayout,
                            )
                        }
                        if (LocalCornerNavigation.current?.insideAlbum != true && message != null) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).padding(bottom = playerInset).avoidPlayer().onSizeChanged { controlsInset = with(density) { it.height.toDp() } }) {
                            Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }

        }
    }
}

private fun wallItems(tab: String, tracks: List<LibraryTrack>, home: HomeSnapshot, signedIn: Boolean): List<WallItem> {
    if (tab == "custom") {
        return emptyList()
    }
    if (tab == "local") {
        return tracks.mapIndexed { index, track ->
            WallItem(track.id.toString(), track.title, track.artist, track.path, "", "song", index, "")
        }
    }
    if (!signedIn) {
        return emptyList()
    }
    if (tab == "explore") {
        return home.explore.map { card -> exploreItem(card) }
    }
    return home.cards.map { card -> collectionItem(card) }
}

private fun collectionItem(card: CollectionCard): WallItem {
    return WallItem(card.key, card.title, card.subtitle, "", card.coverUrl, card.kind, 0, "")
}

private fun exploreItem(card: ExploreCard): WallItem {
    val kind = if (card.playable) "explore-song" else "playlist"
    return WallItem(card.key, card.title, card.subtitle, "", card.coverUrl, kind, card.trackIndex, card.section)
}

@Composable
private fun Guest(bridge: FoliaBridge, resolving: Boolean) {
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 320.dp).avoidPlayer(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(bridge.t(if (resolving) "home.loading" else "libraryBravaisHome.wallHint.guestTitle"),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
            if (!resolving) {
                Text(bridge.t("home.connectFromAvatar"), modifier = Modifier.widthIn(max = 280.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center, lineHeight = 22.sp)
                val app = FoliaApp.from(androidx.compose.ui.platform.LocalContext.current)
                Box(
                    Modifier.padding(top = 4.dp)
                        .background(MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape)
                        .springPress().clickable { app.sourceSheetOpen = true }
                        .padding(horizontal = 22.dp, vertical = 11.dp),
                ) {
                    Text("导入音源", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun LocalEmptyState(bridge: FoliaBridge, shell: Shell, bottomInset: androidx.compose.ui.unit.Dp, onOpenScan: () -> Unit) {
    val accent = MaterialTheme.colorScheme.primary
    val running = shell.scan.phase == top.izuna.yuling.bridge.ScanPhase.RUNNING
    val navigation = LocalCornerNavigation.current
    val app = FoliaApp.from(androidx.compose.ui.platform.LocalContext.current)
    // While a track is loaded, the empty local page doubles as the now-playing lyrics page.
    // The full-screen player page takes over while it is open, so only one lyric renderer
    // owns the stage at a time.
    val showLyrics = shell.playback.artSource() != null && navigation?.insideAlbum != true
    if (showLyrics) {
        androidx.compose.runtime.DisposableEffect(navigation) {
            navigation?.homeLyricsActive = true
            onDispose {
                if (navigation?.homeLyricsActive == true) navigation.homeLyricsActive = false
                if (app.lyricsSettingsOpen) app.lyricsSettingsOpen = false
            }
        }
        Box(Modifier.fillMaxSize()) {
            MonetLyrics(bridge, shell.playback, LocalFoliaDark.current, selected = true, active = true, controlsVisible = false)
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = bottomInset + 6.dp)
                    .avoidPlayer()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f), androidx.compose.foundation.shape.CircleShape)
                    .springPress().clickable(onClick = onOpenScan)
                    .padding(horizontal = 18.dp, vertical = 9.dp),
            ) {
                Text(
                    if (running) "正在扫描本地音乐…" else "扫描本地音乐",
                    color = accent,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
        return
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 32.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 320.dp).avoidPlayer(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (running) "正在扫描本地音乐…" else bridge.t("localMusic.noLocalMusic"),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
            Text(
                if (running) "已扫描 ${shell.scan.dirsScanned} 个目录 · 匹配 ${shell.scan.seen} 个音频"
                else "支持全盘或指定目录扫描，自动识别音频文件头并过滤过短提示音",
                modifier = Modifier.widthIn(max = 280.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                lineHeight = 22.sp,
            )
            Box(
                Modifier.padding(top = 4.dp)
                    .background(accent, androidx.compose.foundation.shape.CircleShape)
                    .springPress().clickable(onClick = onOpenScan)
                    .padding(horizontal = 22.dp, vertical = 11.dp),
            ) {
                Text(
                    if (running) "查看扫描进度" else "扫描本地音乐",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

