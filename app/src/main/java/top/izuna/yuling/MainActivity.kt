// Library and player. Playback position is read from Rust on a timer.
package top.izuna.yuling

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.LocalIndication
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.RepeatMode
import top.izuna.yuling.bridge.ScanPhase
import top.izuna.yuling.bridge.ScanSnapshot
import top.izuna.yuling.bridge.TransportState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

data class Shell(
    val playback: PlaybackSnapshot,
    val scan: ScanSnapshot,
    val tracks: List<LibraryTrack>,
)

class MainActivity : ComponentActivity() {
    private val resumed = mutableIntStateOf(0)
    private var controllerFuture: ListenableFuture<MediaController>? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        val prefs = newBase.getSharedPreferences("display", android.content.Context.MODE_PRIVATE)
        val pct = prefs.getInt("ui-scale-percent", 100).coerceIn(75, 160)
        if (pct == 100) {
            super.attachBaseContext(newBase)
            return
        }
        val config = android.content.res.Configuration(newBase.resources.configuration)
        val baseDpi = config.densityDpi.takeIf { it > 0 } ?: newBase.resources.displayMetrics.densityDpi
        config.densityDpi = kotlin.math.round(baseDpi * (pct / 100f)).toInt().coerceAtLeast(120)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bridge = FoliaApp.from(this).bridge
        RenderCompat.init(this)
        configureSystemBars(FoliaApp.from(this).displaySettings.dark(resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES))
        setContent {
            // 屏幕常亮跟着设置走。两个坑都要避开：
            // 一、只设 view.keepScreenOn 不稳，那个标记要沿视图树传给窗口，中途被刷新率
            //     和沉浸式全屏重设窗口属性时会被冲掉 —— 所以直接落在窗口 flag 上。
            // 二、开关的值必须在这里读一次再交给 SideEffect。Compose 只追踪组合体里的
            //     状态读取，写在 SideEffect 里读的值不建立依赖，开关怎么切都不会重新执行，
            //     表现就是「开着不生效、关掉也不熄」。
            val display = FoliaApp.from(this).displaySettings
            val keepScreenOn = display.keepScreenOn
            val windowView = LocalView.current
            SideEffect {
                windowView.keepScreenOn = keepScreenOn
                applyKeepScreenOn(keepScreenOn)
            }
            // Grey Material ripple is replaced app-wide by spring press feedback on each control.
            val noRipple = androidx.compose.material3.ripple(color = androidx.compose.ui.graphics.Color.Transparent)
            CompositionLocalProvider(LocalIndication provides noRipple) {
                FoliaScreen(bridge, resumed.intValue)
            }
        }
        applyPeakRefreshRate()
        // 首帧出来、你已经能动界面之后再偷偷把糖果/烟花的舞台搭好：真正建 WebView 只发生这一次，
        // 之后进播放页、切歌、退出再进来都直接用现成的画面，不会再等「加载」。
        // 错峰到 6 秒：创建 WebView 本身在主线程要一百多毫秒，1.6 秒时正好撞上首屏封面解码，
        // 换新设备（缓存全空）时那一下就卡在开机动画刚散的时候。晚一点，等首屏稳了再搭。
        window.decorView.postDelayed({
            if (isFinishing || isDestroyed || !FoliaApp.from(this).inForeground) return@postDelayed
            when (LyricsStyleStore.ensureLoaded(this)) {
                "candy" -> LyricStagePool.prewarm(this, LyricStagePool.CANDY) { CandyLyricsView(this, bridge) }
                "hanabi" -> LyricStagePool.prewarm(this, LyricStagePool.HANABI) { HanabiLyricsView(this, bridge) }
            }
        }, 6_000L)
    }

    override fun onDestroy() {
        LyricStagePool.releaseAll(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        if (controllerFuture == null) {
            val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
            controllerFuture = MediaController.Builder(this, token).buildAsync()
        }
    }

    override fun onResume() {
        super.onResume()
        val app = FoliaApp.from(this)
        app.inForeground = true
        app.floatingLyrics?.sync()
        // 从“允许安装未知应用”设置页返回时，自动继续调起更新安装器。
        YulingUpdater.onHostResume(this)
        applyPeakRefreshRate()
        // 回到前台把常亮重新按上：窗口在后台被回收重建后，flag 不一定还在。
        applyKeepScreenOn(app.displaySettings.keepScreenOn)
        resumed.intValue += 1
    }

    override fun onPause() {
        super.onPause()
        val app = FoliaApp.from(this)
        app.inForeground = false
        app.floatingLyrics?.sync()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }
}

/** Pins the window to the panel's highest refresh mode so 120/144Hz devices stop floating between modes. */
/**
 * Locks the window to the highest refresh mode the panel reports, and asks the system for a
 * variable-rate hint so animations stay at that rate instead of dropping to 60 Hz.
 */
/**
 * 屏幕常亮。直接落在窗口上，而不是只依赖 view 的 keepScreenOn：
 * 后者要沿 view 树把标记传给 ViewRootImpl，中途任何一次窗口属性重设都可能把它冲掉。
 */
private fun ComponentActivity.applyKeepScreenOn(on: Boolean) {
    runCatching {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

private fun ComponentActivity.applyPeakRefreshRate() {
    runCatching {
        val modes = display?.supportedModes ?: return
        val peak = modes.maxByOrNull { it.refreshRate } ?: return
        if (window.attributes.preferredDisplayModeId != peak.modeId || window.attributes.preferredRefreshRate != peak.refreshRate) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = peak.modeId
                preferredRefreshRate = peak.refreshRate
            }
        }
    }
}

private fun ComponentActivity.configureSystemBars(dark: Boolean,
    landscape: Boolean = resources.configuration.screenWidthDp > resources.configuration.screenHeightDp) {
    enableEdgeToEdge(
        statusBarStyle=SystemBarStyle.auto(android.graphics.Color.TRANSPARENT,android.graphics.Color.TRANSPARENT) {dark},
        navigationBarStyle=SystemBarStyle.auto(0xE6FFFFFF.toInt(),0xCC101014.toInt()) {dark},
    )
    val bars = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
    bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    if (landscape) bars.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    else bars.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
}

@Composable
private fun FoliaScreen(bridge: FoliaBridge, resumeEpoch: Int) {
    val context = LocalContext.current
    FoliaApp.from(context).appearanceVersion
    val dark=FoliaApp.from(context).displaySettings.dark(androidx.compose.foundation.isSystemInDarkTheme())
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val landscape = configuration.screenWidthDp > configuration.screenHeightDp
    DisposableEffect(dark, landscape, resumeEpoch) {
        (context as? ComponentActivity)?.configureSystemBars(dark, landscape)
        onDispose { }
    }
    var notificationsGranted by remember { mutableStateOf(notificationsGranted(context)) }
    LaunchedEffect(resumeEpoch) {
        notificationsGranted = notificationsGranted(context)
    }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        notificationsGranted = notificationsGranted(context)
    }
    val app = FoliaApp.from(context)
    val introStore = remember { context.getSharedPreferences("yuling.intro", android.content.Context.MODE_PRIVATE) }
    val installedVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).let {
                @Suppress("DEPRECATION") it.versionCode
            }
        }.getOrDefault(0)
    }
    // show on first install, and again after every update.
    var introSeen by remember { mutableStateOf(introStore.getInt("seenVersion", -1) == installedVersion) }
    if (!introSeen) {
        FoliaTheme(bridge, dark) {
            IntroScreen(onDone = {
                introStore.edit().putInt("seenVersion", installedVersion).apply()
                introSeen = true
            })
        }
        return
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val initialShell = remember(bridge) { idleShell(bridge) }
    val shell by produceState(initialValue = initialShell, bridge, lifecycle) {
        var tracks = withContext(Dispatchers.IO) { runCatching { bridge.tracks() }.getOrDefault(emptyList()) }
        var sawDone = false
        var lastLibRev = app.libraryRevision
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val curLibRev = app.libraryRevision
                val next = withContext(Dispatchers.IO) {
                    runCatching {
                        val scan = bridge.scanSnapshot()
                        var loaded = tracks
                        if (curLibRev != lastLibRev) {
                            loaded = runCatching { bridge.tracks() }.getOrDefault(tracks)
                            lastLibRev = curLibRev
                        } else if (scan.phase == ScanPhase.RUNNING) {
                            sawDone = false
                        } else if (scan.phase == ScanPhase.DONE && !sawDone) {
                            loaded = runCatching { bridge.tracks() }.getOrDefault(tracks)
                            sawDone = true
                        }
                        Triple(bridge.status(), scan, loaded)
                    }.getOrNull()
                }
                if (next != null) {
                    tracks = next.third
                    value = Shell(next.first, next.second, tracks)
                }
                delay(250)
            }
        }
    }
    var route by rememberSaveable { mutableStateOf("home") }
    val dockLeft = rememberSaveable { mutableStateOf(false) }
    var playerExpanded by rememberSaveable { mutableStateOf(!fullscreenMusicBarEnabled) }
    val commandScope=rememberCoroutineScope()
    val commandLock=remember {Mutex()}
    var message by remember { mutableStateOf<String?>(null) }
    val action: (() -> Unit) -> Unit = { block ->
        commandScope.launch {
            try {
                commandLock.withLock {withContext(Dispatchers.IO) {block()}}
                message=null;PlaybackService.requestRefresh()
            } catch(error: Exception) {
                if(error is kotlinx.coroutines.CancellationException) throw error
                Log.e("Folia","playback action failed",error);message=error.message?:error.javaClass.simpleName
            }
        }
    }
    val playAt: (Int) -> Unit = { index ->
        if (!AudioFocus.acquire(context, bridge)) {
            message = context.getString(R.string.focus_denied)
        } else {
            PlaybackIntent.userPlaying()
            action { bridge.playLibrary(index) }
        }
    }
    val toggle = {
        val current = shell.playback
        if (current.state == TransportState.PLAYING || (current.loading && current.state != TransportState.PAUSED)) {
            action {
                PlaybackIntent.userPaused()
                AudioFocus.clearResume()
                bridge.pause()
                AudioFocus.abandon()
            }
        } else if (!AudioFocus.acquire(context, bridge)) {
            message = context.getString(R.string.focus_denied)
        } else {
            PlaybackIntent.userPlaying()
            action { bridge.play() }
        }
    }
    FoliaTheme(bridge,dark,shell.playback) {
    // 尚未选择过设备布局：进入 App 后弹出「手机 / 平板」选择；选定即持久化，可在设置里改。
    val profileSettings = app.displaySettings
    if (profileSettings.deviceProfile.isBlank()) {
        DeviceProfileDialog(dark) { mode ->
            profileSettings.updateDeviceProfile(mode)
            app.appearanceVersion++
        }
    }
    val playerFrost=rememberFrostBackdrop()
    val bubbleLyrics = rememberBubbleLyrics()
    val playerProgress=remember(route) { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val playerFootprint = if (fullscreenMusicBarEnabled) 88.dp else MusicBarDockBottom + CORNER_BUTTON_DIAMETER.dp
    val clearance = remember { PlayerClearance() }
    val screenCorner=playerDisplayRadius()
    // 邮票样式不要全局播放卡（右侧那张带折叠箭头/齿轮/封面/控件/进度条的大卡），整块框架都不挂。
    // ensureLoaded 必须在这里调：启动时 style 默认是 "monet"，不主动加载就永远是 false，
    // 之前 0.5.131 就是因为读到默认值把首页播放条一起删了。
    val stampMode = LyricsStyleStore.ensureLoaded(context) == "stamp"
    val wideNow = androidx.compose.ui.platform.LocalConfiguration.current
        .let { it.screenWidthDp > it.screenHeightDp }
    val playerInFront by remember(playerProgress,playerExpanded) {
        androidx.compose.runtime.derivedStateOf { playerExpanded || playerProgress.floatValue>0f }
    }
    val gripGate = remember { GripGate() }
    val dockTouch = if (!fullscreenMusicBarEnabled && route == "home") {
        val grip = remember { GripContact() }
        ObserveGripSensors(grip)
        Modifier.observeMusicBarSide(dockLeft, grip, gripGate)
    } else Modifier
    androidx.compose.runtime.CompositionLocalProvider(LocalGripGate provides gripGate,
        LocalPlayerClearance provides clearance) {
    LyricsViewportHost(bridge) {
    AppCornerWindows(bridge,modifier=dockTouch,playerInFront=fullscreenMusicBarEnabled && route=="home" && playerInFront,player={
        // 只在「邮票样式的歌词展开态」里不挂播放卡；列表页底部播放条保持原样。
        // 只在「横屏 + 邮票样式 + 歌词展开态」里不挂那张播放卡；首页列表/竖屏一律保持原样。
        if (route == "home" && !(stampMode && playerExpanded && wideNow)) {
            if (fullscreenMusicBarEnabled) MusicBar(bridge,shell.playback,playerFrost,playerExpanded,{playerExpanded=it},
                toggle,action,playerProgress,screenCorner)
            else MusicBarBubble(bridge,shell.playback,playerFrost,playerExpanded,{playerExpanded=it},toggle,action,
                dockLeft=dockLeft.value, lyrics=bubbleLyrics)
        }
    }) {
    BubbleLyricsHost(bubbleLyrics, bridge, shell.playback, playerFrost,
        preload = !fullscreenMusicBarEnabled && route == "home" && playerExpanded && !shell.playback.currentLyric.isNullOrBlank()) {
    when (route) {
        "search" -> SearchPage(bridge = bridge, onBack = { route = "home" }, onPlay = { tracks, index ->
            if (!AudioFocus.acquire(context, bridge)) {
                message = context.getString(R.string.focus_denied)
            } else {
                action { bridge.playTracks(tracks, index) }
                route = "home";playerExpanded=true
            }
        })
        else -> HomePage(
            bridge = bridge,
            shell = shell,
            message = message,
            notificationsGranted = notificationsGranted,
            onRequestNotifications = {
                if (Build.VERSION.SDK_INT >= 33) {
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onOpenPlayer = { playerExpanded=true },
            playerProgress=playerProgress,playerFootprint=playerFootprint,frost=playerFrost,screenCorner=screenCorner,
            onOpenSearch = { route = "search" },
            onPlay = { tracks, index ->
                if (!AudioFocus.acquire(context, bridge)) {
                    message = context.getString(R.string.focus_denied)
                } else {
                    action { bridge.playTracks(tracks, index) }
                }
            },
            onToggle = toggle,
            action = action,
        )
    }
    }
}
}
}

}
}

// The original immersive player and its transition remain available behind this switch.
private val fullscreenMusicBarEnabled = false

private fun idleShell(bridge: FoliaBridge): Shell {
    val playback = runCatching { bridge.status() }.getOrElse {
        PlaybackSnapshot(TransportState.IDLE, 0.0, 0.0, 1f, 0L, "", "", "", "", -1, 0, false, false, RepeatMode.OFF, 0L, false, "", "", "", null, null)
    }
    return Shell(playback, ScanSnapshot(ScanPhase.IDLE, 0, 0, 0, 0, 0, 0, "", "", 0, 0, ""), emptyList())
}

private fun notificationsGranted(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < 33) {
        return true
    }
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}

internal fun openAllFilesAccess(context: android.content.Context) {
    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).setData(Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(intent)
    } catch (_: android.content.ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
    }
}
