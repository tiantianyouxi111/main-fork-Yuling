package top.izuna.yuling

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.HandlerThread
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.ViewConfiguration
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay
import top.izuna.yuling.bridge.MonetTickerLine
import top.izuna.yuling.bridge.MonetOptions
import top.izuna.yuling.bridge.NebbiaOptions
import java.util.concurrent.atomic.AtomicBoolean
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.TransportState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

private val nebbiaStrokesInstalled = AtomicBoolean(false)

/**
 * 舞台互斥：糖果/烟花渲染器是整屏常驻的，但同屏可以同时存在好几个 MonetLyrics 实例
 * （播放页 selected=true 起舞台，空间墙卡片 / 收藏详情 selected=false 仍按选中的样式走原生
 * 莫奈分支画 ticker）。两边一起画，用户看到的就是「莫奈的多行歌词叠在烟花上」。
 * 舞台一旦挂上就登记占用，其余实例整体停渲染，只留舞台这一套。
 * 播放页的覆盖判定要求动画进度精确等于 1f，弹簧动画几乎永远停在 0.99x，
 * 靠 LocalPlayerCoversPage 兜不住这种情况。
 */
private object LyricStageOccupancy {
    var holder: Any? by mutableStateOf(null)
}

@Composable
internal fun MonetLyrics(bridge: FoliaBridge, playback: PlaybackSnapshot, dark: Boolean,
    selected: Boolean, radio: Boolean = false, active: Boolean = true,
    controlsVisible: Boolean = true, onStatus: (Int) -> Unit = {}, stagePlayer: Boolean = false) {
    val identity = playback.artSource()?.owner
    val radioOwner by produceState<ArtworkOwner?>(null, bridge, radio, identity, playback.queueGeneration) {
        value = null
        if (radio && identity != null) {
            val matches = withContext(Dispatchers.IO) {
                runCatching { bridge.personalFm().any { it.artOwner() == identity } }.getOrDefault(false)
            }
            if (matches) value = identity
        }
    }
    var admitted by remember { mutableStateOf(false) }
    val show = admitted || selected || (radio && identity != null && radioOwner == identity)
    LaunchedEffect(show) { if (show) admitted = true }
    val source = identity.takeIf { show }
    // A palette update is not a new lyric request. Keep the prepared page visible
    // while the existing renderer/ticker repaint their colors in place.
    val context = LocalContext.current
    val settings = remember(context) { FoliaApp.from(context).monetPreferences }
    val rainbowPerChar = settings.rainbowPerChar
    val backgroundUri = settings.backgroundUri
    val backgroundKind = settings.backgroundKind
    val isNebbia = settings.style == "nebbia"
    val isCandy = settings.style == "candy"
    val isHanabi = settings.style == "hanabi"
    val isStamp = settings.style == "stamp"
    // 糖果派对的画布是常驻的：换歌时别把「加载中」整屏糊回去，等引擎自己报状态。
    var status by remember(if (isCandy) Unit else source) { mutableIntStateOf(0) }
    val viewport = LocalLyricsViewport.current
    // 卡片里的歌词仍是原生渲染：一页一个 WebView 就够了，小卡片不值得再起一个。
    val candyStage = (isCandy || isHanabi) && selected
    // 舞台占用：只有 candyStage 实例去抢，卡片/背景实例只负责避让，免得抢掉真正该显示的那一套。
    val stageToken = remember { Any() }
    val stageBusy = !candyStage && LyricStageOccupancy.holder != null
    DisposableEffect(candyStage) {
        if (candyStage) LyricStageOccupancy.holder = stageToken
        onDispose { if (LyricStageOccupancy.holder === stageToken) LyricStageOccupancy.holder = null }
    }
    val effectiveDark = isNebbia || (dark && !candyStage)
    val ground = when {
        candyStage -> Color(0xFF0D0A18)
        isNebbia -> Color(0xFF0A0D14)
        isStamp -> Color(0xFFBED4E2)
        dark -> Color(0xFF09090B)
        else -> Color(0xFFF9F7F3)
    }
    var failure by remember(if (isCandy) Unit else source) { mutableStateOf<String?>(null) }
    LaunchedEffect(isNebbia) {
        if (isNebbia && nebbiaStrokesInstalled.compareAndSet(false, true)) {
            withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open("nebbia/nebbia-strokes.bin.gz").use { it.readBytes() }
                }.onSuccess { bytes ->
                    bridge.installNebbiaStrokes(bytes)
                }.onFailure {
                    nebbiaStrokesInstalled.set(false)
                }
            }
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) started = true
            if (event == Lifecycle.Event.ON_STOP) started = false
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val rendering = active && started && !LocalPlayerCoversPage.current && !stageBusy
    val hasCustomBackground = settings.style in setOf("monet", "cadenza", "diorama") &&
        backgroundUri.isNotEmpty() &&
        (backgroundKind == "image" || backgroundKind == "video")
    val showCustomBackground = hasCustomBackground && (backgroundKind == "image" || selected)
    val navigation = LocalCornerNavigation.current
    // Full-stage playback keeps its own corner chrome; the floating lyrics-menu dock is not used there.
    val stagePlayback = stagePlayer && (settings.style == "cadenza" || settings.style == "diorama")
    val displaySettings = remember(context) { FoliaApp.from(context).displaySettings }
    val tapToHideEnabled = displaySettings.lyricsTapToHideEnabled
    val autoHideEnabled = displaySettings.lyricsAutoHideEnabled
    val autoHideSeconds = displaySettings.lyricsAutoHideSeconds
    val playing = playback.state == TransportState.PLAYING && !playback.loading
    val supportsImmersive = isNebbia || candyStage || (!viewport.landscape && !stagePlayback)
    // Auto-hide chrome in Nebbia (all orientations) and portrait Monet; landscape Monet keeps its cover card.
    LaunchedEffect(
        supportsImmersive, autoHideEnabled, autoHideSeconds, controlsVisible, rendering, playing,
        navigation?.nebbiaChromeHidden, navigation?.nebbiaInteraction,
        navigation?.modalOpen, navigation?.queueOpen, navigation?.lyricsMenuOpen,
    ) {
        val nav = navigation ?: return@LaunchedEffect
        if (!supportsImmersive || !controlsVisible || !rendering) {
            nav.nebbiaChromeHidden = false
            return@LaunchedEffect
        }
        if (autoHideEnabled && playing && !nav.nebbiaChromeHidden && !nav.modalOpen && !nav.queueOpen && !nav.lyricsMenuOpen) {
            delay(autoHideSeconds * 1000L)
            nav.nebbiaChromeHidden = true
        }
    }
    DisposableEffect(navigation) { onDispose { navigation?.nebbiaChromeHidden = false } }
    val chromeHidden = supportsImmersive && navigation?.nebbiaChromeHidden == true && navigation.lyricsMenuOpen != true
    val chromeAlpha by animateFloatAsState(
        targetValue = if (chromeHidden) 0f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "nebbiaChromeAlpha",
    )
    var posterView by remember { mutableStateOf<MonetPosterView?>(null) }
    val frost = rememberFrostBackdrop()
    Box(Modifier.fillMaxSize().background(ground)) {
        // The settings surface stays outside its source throughout expansion and reversal.
        // The candy scene is a WebView, which cannot be recorded into the frost layer, so its
        // glass panels fall back to the tinted surface instead of blurring a blank source.
        // Recording the whole page into a GraphicsLayer every frame is far too expensive
        // while a live video texture or full-stage scene is animating; tinted glass is enough.
        val liveFrost = !stagePlayback && !showCustomBackground
        LaunchedEffect(liveFrost) { frost.live = liveFrost }
        Box(if (candyStage) Modifier.fillMaxSize() else Modifier.fillMaxSize().frostSource(frost, enabled = liveFrost)) {
            if (isHanabi && candyStage) {
                HanabiLyrics(
                    bridge = bridge,
                    playback = playback,
                    options = settings.hanabi,
                    active = rendering && source != null,
                    modifier = Modifier.fillMaxSize(),
                    onStatus = { result ->
                        if (result == 1) failure = null
                        status = result
                        onStatus(result)
                    },
                    onFailure = { message -> failure = message },
                )
            } else if (isStamp) {
                StampLyrics(
                    bridge = bridge,
                    playback = playback,
                    options = settings.stamp,
                    onStatus = { result -> status = result; onStatus(result) },
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (candyStage) {
                CandyLyrics(
                    bridge = bridge,
                    playback = playback,
                    options = settings.candy,
                    active = rendering && source != null,
                    modifier = Modifier.fillMaxSize(),
                    onStatus = { result ->
                        // 换歌后重新画起来就把上一次的错误提示撤掉。
                        if (result == 1) failure = null
                        status = result
                        onStatus(result)
                    },
                    onFailure = { message -> failure = message },
                )
            } else {
                Box(Modifier.fillMaxSize()) {
                    if (showCustomBackground) {
                        key(backgroundUri, backgroundKind) {
                            if (backgroundKind == "video") {
                                MonetVideoBackground(
                                    uri = backgroundUri,
                                    playing = rendering,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            } else {
                                MonetImageBackground(uri = backgroundUri, modifier = Modifier.fillMaxSize())
                            }
                        }
                    }
                    AndroidView(factory = { MonetPosterView(it, bridge).also { view -> posterView = view } }, modifier = Modifier.fillMaxSize(),
                        onRelease = { if (posterView === it) posterView = null; it.release() }, update = {
                            it.poster.onFramePresented = frost::sourceFramePresented
                            it.poster.onPortraitOffset = { x -> settings.update(settings.value.copy(portraitOffset = x)) }
                            it.poster.onBackgroundTap = {
                                if (supportsImmersive && controlsVisible) {
                                    navigation?.let { nav ->
                                        if (nav.nebbiaChromeHidden) {
                                            nav.nebbiaChromeHidden = false
                                            nav.bumpNebbiaInteraction()
                                        } else if (tapToHideEnabled) {
                                            nav.nebbiaChromeHidden = true
                                            nav.bumpNebbiaInteraction()
                                        }
                                    }
                                }
                            }
                            it.report = { result -> status = result; onStatus(result) }
                            // 卡片预览始终交给原生渲染：样式选成糖果派对时也让 Rust 按莫奈画，
                            // 否则卡片会因为没有 ticker 而只剩背景。
                            it.update(source, playback, dark, if (isCandy || isHanabi) "monet" else settings.style,
                                settings.value, settings.nebbia, rendering, viewport, rainbowPerChar,
                                customBackground = showCustomBackground, frameRate = settings.performanceFps,
                                drift = settings.particleDrift)
                            it.applyLyricColor(settings.lyricColorActive, settings.lyricColorPending)
                        })
                }
            }
            // Nebbia handles taps across the whole glass; portrait Monet handles blank-area taps inside MonetPosterView so lyrics stay scrollable when chrome is hidden. The candy scene has nothing to scroll, so it toggles the chrome from a full-size catcher.
            if (controlsVisible && (isNebbia || candyStage || isStamp) && (tapToHideEnabled || chromeHidden)) {
                Box(Modifier.fillMaxSize().pointerInput(navigation, isNebbia, candyStage, tapToHideEnabled) {
                    detectTapGestures {
                        navigation?.let { nav ->
                            if (nav.nebbiaChromeHidden) {
                                nav.nebbiaChromeHidden = false
                                nav.bumpNebbiaInteraction()
                            } else if ((isNebbia || candyStage) && tapToHideEnabled) {
                                nav.nebbiaChromeHidden = true
                                nav.bumpNebbiaInteraction()
                            }
                        }
                    }
                })
            }
            // 莫奈不铺全屏点击层：横屏收起后那颗圆形头像是常驻的，铺一层会把它盖住点不开。
            // 空白处唤回控制交给 ticker 的空白点击（onBackgroundTap），它只在歌词区内生效。
            // 糖果派对冷启时页面还在引导：这时候整屏大字「加载中…」看着像卡死，直接留底色。
            val candyBooting = candyStage && source != null && status == 0
            if ((source == null || status != 1) && !candyBooting) {
                val background = if (!candyStage && source != null && status == 2) Color.Transparent else ground
                Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(when {
                            source == null -> bridge.t("ui.noTrack")
                            failure != null -> "糖果派对渲染失败：$failure"
                            status == 2 -> bridge.t("ui.noLyricsAvailable")
                            status == 3 -> bridge.t("playlist.loadFailed").replace("{{error}}", bridge.t("ui.visualizer"))
                            status == 5 -> bridge.t("playlist.loadFailed").replace("{{error}}", bridge.t("localMusic.lyrics"))
                            else -> bridge.t("home.loading")
                        }, color = if (effectiveDark) Color(0xFFB8B8BD) else Color(0xFF8C7F92), fontSize = 15.sp)
                        // 重试按钮只对原生海报有效：糖果舞台的重试走引擎自己的启动重试与上下文重建，
                        // 而 posterView 在糖果模式下从来不会被创建（是 null），点这个按钮什么都不会发生。
                        if (source != null && (status == 3 || status == 5) && !candyStage) {
                            TextButton(onClick = { posterView?.retryLyrics() }) { Text(bridge.t("search.retry")) }
                        }
                    }
                }
            }
        }
        if (controlsVisible && chromeAlpha > 0.01f && !stagePlayback) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = chromeAlpha }) {
                MonetMenu(settings, effectiveDark, frost)
            }
        }
    }
}

/**
 * 认 `#RRGGBB`、`RRGGBB`、`#RGB`、`rgb(r,g,b)` 这几种写法，返回 ARGB；认不出返回 null。
 * 用户在网页上复制到的颜色编号基本都在这个范围里。
 */
internal fun parseLyricColor(text: String): Int? {
    val value = text.trim()
    if (value.isEmpty()) return null
    fun channel(raw: Int): Int? = raw.takeIf { it in 0..255 }
    if (value.startsWith("rgb", ignoreCase = true)) {
        val parts = value.substringAfter('(', "").substringBefore(')')
            .split(',').map { it.trim().toIntOrNull() }
        if (parts.size < 3) return null
        val r = parts[0]?.let(::channel) ?: return null
        val g = parts[1]?.let(::channel) ?: return null
        val b = parts[2]?.let(::channel) ?: return null
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
    val digits = value.removePrefix("#").removePrefix("＃")
    if (!digits.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
    return when (digits.length) {
        3 -> {
            val r = digits[0].digitToIntOrNull(16)?.times(17) ?: return null
            val g = digits[1].digitToIntOrNull(16)?.times(17) ?: return null
            val b = digits[2].digitToIntOrNull(16)?.times(17) ?: return null
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        6 -> {
            val number = digits.toLongOrNull(16) ?: return null
            (0xFF shl 24) or ((number and 0xFFFFFF).toInt())
        }
        else -> null
    }
}

/** Surface lifecycle and input stay ordered on one worker. Compose can interrupt the
 * camera at any time without waiting for GPU creation or a pending present. */
internal class MonetView(context: Context, private val bridge: FoliaBridge) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private data class Scene(val song: ArtworkOwner?, val dark: Boolean, val playing: Boolean, val style: String, val options: MonetOptions, val nebbia: NebbiaOptions, val active: Boolean, val viewport: LyricsViewport, val customBackground: Boolean, val frameRate: Int)
    private var requested: Scene? = null
    private var songGeneration = 0L
    private var serial = 0
    // A surface resize and the Compose viewport arrive independently. A rejected
    // geometry packet must be retried even if Rust's numeric bounds stay unchanged.
    private var layoutSerial = 0
    private var workerLayoutSerial = 0
    private var railDirty = true
    private var disposed = false
    // 这条线程专跑 Choreographer 的 vsync 回调并直接提交 wgpu 画面。默认优先级（0）在
    // 中低端机（如 vivo Y35+）上会被后台任务挤成不均匀的帧间隔，看着就是整页在抖；
    // 提到 DISPLAY 优先级，帧间隔才跟得上 vsync。
    private val thread = HandlerThread("Folia Monet", android.os.Process.THREAD_PRIORITY_DISPLAY)
        .apply { start() }
    private val worker = Handler(thread.looper)
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    var onRail: (List<Float>?, List<MonetTickerLine>?) -> Unit = { _, _ -> }
    var onPortraitOffset: (Float) -> Unit = {}
    var onFramePresented: () -> Unit = {}
    var onBackgroundTap: () -> Unit = {}
    var onPortraitVerticalTouch: ((MotionEvent) -> Boolean)? = null
    var report: (Int) -> Unit = {}

    // Everything below belongs to this surface's Looper, including its vsync registration.
    private val clock by lazy { Choreographer.getInstance() }
    private var ready = false
    private var tickerReady = false
    private var visible = false
    private var scene: Scene? = null
    private var workerSongGeneration = 0L
    private var selected: ArtworkOwner? = null
    private var appliedStyle: String? = null
    private var applied: MonetOptions? = null
    private var appliedNebbia: NebbiaOptions? = null
    private var surfaceId = 0
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var lastStatus = -1
    private var queued = false
    private var delayed = false
    private var interactiveUntil = 0L
    private var lastPresentedVsyncNanos = 0L
    private val vsync = Choreographer.FrameCallback { frameTimeNanos ->
        val fps = resolveEffectiveFps(scene?.frameRate ?: 60)
        val intervalNanos = 1_000_000_000L / fps
        val previous = lastPresentedVsyncNanos
        if (previous != 0L && frameTimeNanos - previous < intervalNanos - 1_000_000L) {
            // Skip this vsync instead of postDelayed (which lands on uneven vsync boundaries).
            queued = false
            schedule(0)
            return@FrameCallback
        }
        lastPresentedVsyncNanos = frameTimeNanos
        render()
    }

    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var scrolling = false
    private var dragging = false
    private var moved = false
    private var forwardingToTicker = false

    private external fun attach(surface: Surface, width: Int, height: Int): Boolean
    private external fun detach()
    private external fun pointer(kind: Int, x: Float, y: Float, delta: Float)

    private external fun drawFrame(width: Int, height: Int, density: Float, dark: Boolean, left: Float, top: Float, right: Float, bottom: Float): Int

    init {
        // 透明表面只在自定义背景开启时清透明底；平时仍由 Rust 清主题纸色。
        isOpaque = false
        surfaceTextureListener = this
    }

    private external fun transparentPaper(transparent: Boolean)

    private external fun setBackdropPixels(width: Int, height: Int, pixels: ByteArray)

    /** 推一帧自定义背景给画布最底层；宽高给 0 表示清掉。 */
    fun backdropFrame(width: Int, height: Int, pixels: ByteArray) {
        if (disposed) return
        worker.post {
            setBackdropPixels(width, height, pixels)
            wake()
        }
    }

    /** 自定义背景垫在画布下面时，把 Rust 的纸色清成全透明（歌词墨迹照旧不透明）。 */
    fun paperTransparent(on: Boolean) {
        if (disposed) return
        worker.post {
            transparentPaper(on)
            wake()
        }
    }

    fun update(owner: ArtworkOwner?, dark: Boolean, playing: Boolean, style: String, options: MonetOptions, nebbia: NebbiaOptions, active: Boolean, viewport: LyricsViewport, customBackground: Boolean = false, frameRate: Int = 60) {
        val next = Scene(owner, dark, playing, style, options, nebbia, active, viewport, customBackground, frameRate.coerceIn(30, 120))
        if (requested == next || disposed) return
        if (requested?.song != owner) songGeneration++
        val generation = songGeneration
        val layoutChanged = requested?.viewport != viewport || requested?.options != options || requested?.song != owner || requested?.style != style
        val revision = if (layoutChanged) ++layoutSerial else layoutSerial
        requested = next
        worker.post {
            workerSongGeneration = generation
            workerLayoutSerial = revision
            railDirty = railDirty || layoutChanged
            if (scene?.song != owner) selected = null
            if (scene?.song != owner || scene?.dark != dark || scene?.style != style) lastStatus = -1
            scene = next
            wake()
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!disposed) worker.post { visible = isVisible; wake() }
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        attachSurface(texture, width, height, false)
    }

    private fun attachSurface(texture: SurfaceTexture, width: Int, height: Int, retryLyrics: Boolean) {
        if (disposed) return
        val id = ++serial
        val revision = ++layoutSerial
        val surface = Surface(texture)
        val shown = isShown && windowVisibility == VISIBLE
        worker.post {
            surfaceId = id
            workerLayoutSerial = revision
            railDirty = true
            selected = null
            appliedStyle = null
            applied = null
            appliedNebbia = null
            lastStatus = -1
            surfaceWidth = width
            surfaceHeight = height
            visible = shown
            ready = try {
                stopSurface()
                if (retryLyrics) {
                    scene?.song?.let { bridge.retryMonetLyrics(it.id, it.provider, it.song) }
                }
                if (attach(surface, width, height)) {
                    bridge.installMonetMaskFilter(MonetGlyphBlur())
                    true
                } else false
            } catch (error: Exception) {
                android.util.Log.e("FoliaMonet", "Could not prepare lyrics surface", error)
                false
            } finally { surface.release() }
            if (ready) wake() else post { if (serial == id && !disposed) report(3) }
        }
    }

    fun retryLyrics() {
        val texture = surfaceTexture ?: return
        attachSurface(texture, width, height, true)
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
        val revision = ++layoutSerial
        worker.post {
            surfaceWidth = width; surfaceHeight = height
            workerLayoutSerial = revision; railDirty = true; wake()
        }
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { onFramePresented() }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        ++serial
        if (!worker.post { stopSurface(); texture.release() }) texture.release()
        return false
    }

    private fun stopSurface() {
        if (queued) clock.removeFrameCallback(vsync)
        queued = false
        lastPresentedVsyncNanos = 0L
        ready = false
        detach()
    }

    private fun resolveEffectiveFps(requested: Int): Int {
        val clamped = requested.coerceIn(30, 120)
        val powerSave = try {
            (context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode == true
        } catch (_: Exception) {
            false
        }
        return if (powerSave) minOf(clamped, 60) else clamped
    }

    private fun wake() {
        if (queued && !delayed && ready && visible && scene?.song != null && scene?.active == true) return
        if (queued) clock.removeFrameCallback(vsync)
        queued = false
        schedule(0)
    }

    private fun schedule(delay: Long) {
        if (!ready || !visible || scene?.active != true || scene?.song == null || surfaceWidth <= 0 || surfaceHeight <= 0 || queued) return
        queued = true
        delayed = delay > 0
        clock.postFrameCallbackDelayed(vsync, delay)
    }

    fun setTickerReady(ready: Boolean) {
        worker.post {
            if (tickerReady != ready) {
                tickerReady = ready
                wake()
            }
        }
    }

    private fun render() {
        queued = false
        val current = scene ?: return
        val owner = current.song ?: return
        val id = surfaceId
        val generation = workerSongGeneration
        val revision = workerLayoutSerial
        val drawnWidth = surfaceWidth
        val drawnHeight = surfaceHeight
        val result = try {
            if (selected != owner) {
                bridge.selectMonet(owner.id, owner.provider, owner.song)
                selected = owner
            }
            if (appliedStyle != current.style) {
                bridge.setLyricsStyle(current.style)
                appliedStyle = current.style
            }
            val effectiveOptions = if (current.customBackground) current.options.copy(customBackground = true) else current.options
            if (applied != effectiveOptions) {
                bridge.configureMonet(effectiveOptions)
                applied = effectiveOptions
            }
            if (appliedNebbia != current.nebbia) {
                bridge.configureNebbia(current.nebbia)
                appliedNebbia = current.nebbia
            }
            drawFrame(surfaceWidth, surfaceHeight, density, current.dark, current.viewport.left,
                current.viewport.top, current.viewport.right, current.viewport.bottom)
        } catch (e: Exception) {
            android.util.Log.e("FoliaMonet", "Could not draw lyrics", e)
            3
        }
        val status = result and 15
        val lines = if (result and 16 != 0) bridge.monetTickerLines() else null
        val bounds = if (result and 32 != 0 || railDirty)
            bridge.monetTickerBounds().takeIf { it.size == 6 } else null
        if (bounds != null) railDirty = false
        val staticFrame = (result and 64) != 0
        val offset = result ushr 8
        if ((status != 4 && status != lastStatus) || offset != 0 || bounds != null || lines != null) {
            if (status != 4) lastStatus = status
            post {
                if (id == serial && generation == songGeneration && !disposed && requested?.song == owner) {
                    val geometryCurrent = revision == layoutSerial && width == drawnWidth && height == drawnHeight &&
                        requested?.viewport == current.viewport && current.viewport.landscape == (drawnWidth > drawnHeight)
                    if (bounds != null || lines != null) onRail(bounds.takeIf { geometryCurrent }, lines)
                    if (bounds != null && !geometryCurrent) worker.post {
                        // The previous packet was not applied. Do not depend on Rust's
                        // change bit being raised a second time for the same final bounds.
                        railDirty = true
                        wake()
                    }
                    if (status != 4 && requested?.dark == current.dark && requested?.style == current.style) report(status)
                    if (offset != 0) onPortraitOffset((1 - offset).toFloat())
                }
            }
        }
        val rustOnlyMode = current.style == "nebbia" || current.style == "cadenza" || current.style == "diorama"
        val effectiveTickerReady = rustOnlyMode || tickerReady
        val settled = staticFrame && !current.playing && SystemClock.uptimeMillis() > interactiveUntil &&
            status != 0 && status != 3 && status != 5 && effectiveTickerReady
        if (!settled) {
            schedule(when {
                status == 3 || status == 5 -> 1000L
                status == 0 -> 80L
                status == 1 && !effectiveTickerReady -> 80L
                !current.playing && SystemClock.uptimeMillis() > interactiveUntil -> 80L
                // Cadenza/Diorama now use the same vsync-driven scheduler as other styles;
                // the selected performance frame rate caps work without postDelayed jitter.
                else -> 0L
            })
        }
    }

    fun seek(ms: Long) {
        val song = requested?.song ?: return
        worker.post { if (scene?.song == song) bridge.seek(ms / 1000.0) }
    }

    private fun send(kind: Int, x: Float, y: Float, dy: Float = 0f) {
        worker.post {
            if (ready) {
                pointer(kind, x / density, y / density, dy / density)
                interactiveUntil = SystemClock.uptimeMillis() + 3200
                wake()
            }
        }
    }
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (requested?.style == "nebbia" || requested?.style == "cadenza" || requested?.style == "diorama") return false
        val x = event.x
        val y = event.y
        if (forwardingToTicker) {
            onPortraitVerticalTouch?.invoke(event)
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                forwardingToTicker = false
                scrolling = false
                dragging = false
                moved = false
            }
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { startX=x; startY=y; lastY=y; scrolling=false; dragging=false; moved=false; forwardingToTicker=false }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - startX
                val dy = y - startY
                if (!moved && kotlin.math.hypot(dx.toDouble(), dy.toDouble()) > slop) moved = true
                if (!scrolling && !dragging) {
                    if (abs(dy) > slop && abs(dy) >= abs(dx)) {
                        val forward = onPortraitVerticalTouch
                        if (forward != null) {
                            val down = MotionEvent.obtain(
                                event.downTime, event.eventTime, MotionEvent.ACTION_DOWN,
                                startX, startY, event.metaState,
                            )
                            val accepted = forward(down)
                            down.recycle()
                            if (accepted) {
                                forwardingToTicker = true
                                scrolling = true
                                forward(event)
                                lastY = y
                                return true
                            }
                        }
                        scrolling = true
                    } else if (abs(dx) > slop) {
                        dragging = true
                        send(0, startX, startY)
                    }
                }
                if (scrolling) send(3,x,y,y-lastY) else if (dragging) send(2,x,y)
                lastY=y
            }
            MotionEvent.ACTION_UP -> if (!scrolling) {
                if (!dragging && !moved) {
                    send(0,x,y)
                    onBackgroundTap()
                }
                if (dragging || !moved) send(1,x,y)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> if (dragging) send(1,x,y)
        }
        return true
    }
    override fun performClick(): Boolean { super.performClick(); return true }
    fun release() {
        disposed = true
        onFramePresented = {}
        ++serial
        worker.post { stopSurface(); thread.quitSafely() }
    }
}
