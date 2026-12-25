package top.izuna.yuling

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import top.izuna.yuling.bridge.MonetOptions
import top.izuna.yuling.bridge.NebbiaOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** Shared reactive lyrics style so MusicBarBubble and lyrics views stay in sync. */
internal object LyricsStyleStore {
    private var loaded = false
    var style by mutableStateOf("monet")
        private set

    fun ensureLoaded(context: Context): String {
        if (!loaded) {
            loaded = true
            val saved = context.applicationContext
                .getSharedPreferences("monet_lyrics", Context.MODE_PRIVATE)
                .getString("lyricsStyle", "monet")
            style = when (saved) {
                "nebbia" -> "nebbia"
                "candy" -> "candy"
                "hanabi" -> "hanabi"
                "cadenza" -> "cadenza"
                "diorama" -> "diorama"
                "stamp" -> "stamp"
                else -> "monet"
            }
        }
        return style
    }

    fun set(context: Context, next: String) {
        val normalized = when (next) {
            "nebbia" -> "nebbia"
            "candy" -> "candy"
            "hanabi" -> "hanabi"
            "cadenza" -> "cadenza"
            "diorama" -> "diorama"
            "stamp" -> "stamp"
            else -> "monet"
        }
        loaded = true
        if (style == normalized) return
        style = normalized
        context.applicationContext
            .getSharedPreferences("monet_lyrics", Context.MODE_PRIVATE)
            .edit().putString("lyricsStyle", normalized).apply()
    }
}

internal class MonetPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val store = appContext.getSharedPreferences("monet_lyrics", Context.MODE_PRIVATE)
    private val folder = File(appContext.filesDir, "monet_portraits")
    val defaults = MonetOptions(fontScale = 1.2f, keywordColoring = true, rainbowLyrics = false,
        showDescription = true, squarePortrait = true, showHanger = true, showSpectrum = true,
        lineSpectrum = false, useCustom = false, portraitPath = "", portraitOffset = 0f,
        rainbowBars = false, customBackground = false)
    val candyDefaults = CandyOptions()
    val hanabiDefaults = HanabiOptions()

    init { migrateHanabiDefaults() }
    var candy by mutableStateOf(readCandy())
        private set
    var hanabi by mutableStateOf(readHanabi())
        private set
    val nebbiaDefaults = NebbiaOptions(fontScale = 1.0f, strokeWidth = 0.09f, writeSpeed = 1.0f,
        mist = 0.75f, refog = 4.0f, busSpeed = 1.0f, neon = 1.0f, rainHit = 1.0f, fingerWipe = false)
    val style: String get() = LyricsStyleStore.ensureLoaded(appContext)
    var nebbia by mutableStateOf(readNebbia())
        private set
    var rainbowPerChar by mutableStateOf(store.getBoolean("rainbowPerChar", true))
        private set
    var performanceFps by mutableStateOf(store.getInt("performanceFps", 60).coerceIn(30, 120))
        private set
    var backgroundUri by mutableStateOf(store.getString("backgroundUri", "").orEmpty())
        private set
    var backgroundKind by mutableStateOf(store.getString("backgroundKind", "").orEmpty())
        private set

    init {
        // Prepare the cached 1080p/30 copy early so opening lyrics doesn't start on 4K/60 frames.
        if (backgroundKind == "video" && backgroundUri.isNotEmpty()) {
            BackgroundVideoOptimizer.warm(appContext, backgroundUri)
        }
    }

    fun updateRainbowPerChar(next: Boolean) {
        if (rainbowPerChar == next) return
        rainbowPerChar = next
        store.edit().putBoolean("rainbowPerChar", next).apply()
    }

    fun updatePerformanceFps(next: Int) {
        val normalized = when {
            next <= 30 -> 30
            next <= 60 -> 60
            else -> 120
        }
        if (performanceFps == normalized) return
        performanceFps = normalized
        store.edit().putInt("performanceFps", normalized).apply()
    }

    fun updateBackground(uri: String, kind: String) {
        if (backgroundUri == uri && backgroundKind == kind) return
        backgroundUri = uri
        backgroundKind = kind
        store.edit().putString("backgroundUri", uri).putString("backgroundKind", kind).apply()
        if (kind == "video") {
            BackgroundVideoOptimizer.warm(appContext, uri)
        } else {
            BackgroundVideoOptimizer.cancel()
            if (kind == "image") MonetBackgroundLoader.warm(appContext, uri)
        }
    }

    fun clearBackground() {
        if (backgroundUri.isEmpty() && backgroundKind.isEmpty()) return
        backgroundUri = ""
        backgroundKind = ""
        BackgroundVideoOptimizer.cancel()
        store.edit().remove("backgroundUri").remove("backgroundKind").apply()
    }

    /** 自定义已唱歌词色，存用户填的原文（`#RRGGBB` 之类）；空串表示跟主题。 */
    var lyricColorActive by mutableStateOf(store.getString("lyricColor", "").orEmpty())
        private set
    /** 自定义未唱歌词色；空串表示跟已唱同色。 */
    var lyricColorPending by mutableStateOf(store.getString("lyricColorPending", "").orEmpty())
        private set
    var value by mutableStateOf(defaults.copy(
        fontScale = store.getFloat("fontScale", defaults.fontScale),
        keywordColoring = store.getBoolean("keywords", true),
        rainbowLyrics = store.getBoolean("rainbow", false),
        showDescription = store.getBoolean("description", true),
        squarePortrait = store.getBoolean("square", true),
        showHanger = store.getBoolean("hanger", true),
        showSpectrum = store.getBoolean("spectrum", true),
        lineSpectrum = store.getBoolean("line", false),
        useCustom = store.getBoolean("custom", false),
        portraitPath = store.getString("path", "").orEmpty(),
        portraitOffset = store.getFloat("offset", 0f),
        rainbowBars = store.getBoolean("rainbowBars", false)))
        private set

    /** 邮票样式的字号与当前行渐变两色。 */
    var stamp by mutableStateOf(
        StampOptions(
            fontScale = store.getFloat("stampFontScale", 1f),
            fontScaleWide = store.getFloat("stampFontScaleWide", store.getFloat("stampFontScale", 1f)),
            sungColor = dropLegacyStampColor(store.getString("stampSungColor", "").orEmpty()),
            unsungColor = dropLegacyStampColor(store.getString("stampUnsungColor", "").orEmpty()),
            spectrumColor = store.getString("stampSpectrumColor", "").orEmpty(),
        )
    )
        private set

    /** 旧版的粉紫渐变默认值不是用户选的颜色，读到就当空，回落到莫奈默认。 */
    private fun dropLegacyStampColor(v: String): String =
        if (v.equals("#F2A6DC", true) || v.equals("#B48BE6", true)) "" else v

    fun updateStamp(next: StampOptions) {
        stamp = next
        store.edit()
            .putFloat("stampFontScale", next.fontScale)
            .putFloat("stampFontScaleWide", next.fontScaleWide)
            .putString("stampSungColor", next.sungColor)
            .putString("stampUnsungColor", next.unsungColor)
            .putString("stampSpectrumColor", next.spectrumColor)
            .apply()
    }

    /** 莫奈歌词页底部往上飘的浮尘，配色跟光丝浮光同一套。 */
    var particleDrift by mutableStateOf(store.getBoolean("particleDrift", false))
        private set

    fun updateParticleDrift(on: Boolean) {
        if (on == particleDrift) return
        particleDrift = on
        store.edit().putBoolean("particleDrift", on).apply()
    }

    private fun readNebbia(): NebbiaOptions = nebbiaDefaults.copy(
        fontScale = store.getFloat("nebbiaFontScale", nebbiaDefaults.fontScale),
        strokeWidth = store.getFloat("nebbiaStrokeWidth", nebbiaDefaults.strokeWidth),
        writeSpeed = store.getFloat("nebbiaWriteSpeed", nebbiaDefaults.writeSpeed),
        mist = store.getFloat("nebbiaMist", nebbiaDefaults.mist),
        refog = store.getFloat("nebbiaRefog", nebbiaDefaults.refog),
        busSpeed = store.getFloat("nebbiaBusSpeed", nebbiaDefaults.busSpeed),
        neon = store.getFloat("nebbiaNeon", nebbiaDefaults.neon),
        rainHit = store.getFloat("nebbiaRainHit", nebbiaDefaults.rainHit),
        fingerWipe = store.getBoolean("nebbiaFingerWipe", nebbiaDefaults.fingerWipe))

    fun updateStyle(next: String) {
        LyricsStyleStore.set(appContext, next)
    }

    private fun readCandy(): CandyOptions = candyDefaults.copy(
        flightSpeed = store.getFloat("candyFlightSpeed", candyDefaults.flightSpeed),
        depth = store.getFloat("candyDepth", candyDefaults.depth),
        spring = store.getFloat("candySpring", candyDefaults.spring),
        beat = store.getFloat("candyBeat", candyDefaults.beat),
        transparent = store.getBoolean("candyTransparent", candyDefaults.transparent),
        renderScale = store.getFloat("candyScale", candyDefaults.renderScale))

    /**
     * 0.4.2 之前的「烟花」默认值是我按当时缺封面搭的（拼贴 0、色块 92%、整体辉光 1.0…），
     * 和原版对不上。老用户存过这些值，这里一次性抹掉，回到原版默认。
     */
    private fun migrateHanabiDefaults() {
        if (store.getBoolean("hanabiDefaultsV2", false)) return
        store.edit()
            .remove("hanabiBlockOpacity").remove("hanabiBloom").remove("hanabiChorus")
            .remove("hanabiSky").remove("hanabiCollage")
            .putBoolean("hanabiDefaultsV2", true)
            .apply()
    }

    private fun readHanabi(): HanabiOptions = hanabiDefaults.copy(
        blockOpacity = store.getFloat("hanabiBlockOpacity", hanabiDefaults.blockOpacity),
        spark = store.getFloat("hanabiSpark", hanabiDefaults.spark),
        ornament = store.getFloat("hanabiOrnament", hanabiDefaults.ornament),
        textMotion = store.getFloat("hanabiTextMotion", hanabiDefaults.textMotion),
        riseSpeed = store.getFloat("hanabiRise", hanabiDefaults.riseSpeed),
        spin = store.getFloat("hanabiSpin", hanabiDefaults.spin),
        glow = store.getFloat("hanabiGlow", hanabiDefaults.glow),
        bloom = store.getFloat("hanabiBloom", hanabiDefaults.bloom),
        chorus = store.getFloat("hanabiChorus", hanabiDefaults.chorus),
        sky = store.getFloat("hanabiSky", hanabiDefaults.sky),
        collage = store.getFloat("hanabiCollage", hanabiDefaults.collage),
        launches = store.getBoolean("hanabiLaunches", hanabiDefaults.launches),
        overlayFrame = store.getBoolean("hanabiFrame", hanabiDefaults.overlayFrame),
        textOnly = store.getBoolean("hanabiTextOnly", hanabiDefaults.textOnly))

    fun updateHanabi(next: HanabiOptions) {
        if (next == hanabi) return
        hanabi = next
        store.edit()
            .putFloat("hanabiBlockOpacity", next.blockOpacity)
            .putFloat("hanabiSpark", next.spark)
            .putFloat("hanabiOrnament", next.ornament)
            .putFloat("hanabiTextMotion", next.textMotion)
            .putFloat("hanabiRise", next.riseSpeed)
            .putFloat("hanabiSpin", next.spin)
            .putFloat("hanabiGlow", next.glow)
            .putFloat("hanabiBloom", next.bloom)
            .putFloat("hanabiChorus", next.chorus)
            .putFloat("hanabiSky", next.sky)
            .putFloat("hanabiCollage", next.collage)
            .putBoolean("hanabiLaunches", next.launches)
            .putBoolean("hanabiFrame", next.overlayFrame)
            .putBoolean("hanabiTextOnly", next.textOnly)
            .apply()
    }

    fun updateCandy(next: CandyOptions) {
        if (next == candy) return
        candy = next
        store.edit()
            .putFloat("candyFlightSpeed", next.flightSpeed)
            .putFloat("candyDepth", next.depth)
            .putFloat("candySpring", next.spring)
            .putFloat("candyBeat", next.beat)
            .putBoolean("candyTransparent", next.transparent)
            .putFloat("candyScale", next.renderScale)
            .apply()
    }

    fun updateNebbia(next: NebbiaOptions) {
        if (next == nebbia) return
        nebbia = next
        store.edit()
            .putFloat("nebbiaFontScale", next.fontScale)
            .putFloat("nebbiaStrokeWidth", next.strokeWidth)
            .putFloat("nebbiaWriteSpeed", next.writeSpeed)
            .putFloat("nebbiaMist", next.mist)
            .putFloat("nebbiaRefog", next.refog)
            .putFloat("nebbiaBusSpeed", next.busSpeed)
            .putFloat("nebbiaNeon", next.neon)
            .putFloat("nebbiaRainHit", next.rainHit)
            .putBoolean("nebbiaFingerWipe", next.fingerWipe)
            .apply()
    }

    fun useLyricColor(active: Boolean, text: String) {
        val clean = text.trim()
        val current = if (active) lyricColorActive else lyricColorPending
        if (clean == current) return
        if (active) {
            lyricColorActive = clean
            store.edit().putString("lyricColor", clean).apply()
        } else {
            lyricColorPending = clean
            store.edit().putString("lyricColorPending", clean).apply()
        }
    }

    fun update(next: MonetOptions) {
        if (next == value) return
        val previous = value.portraitPath
        value = next
        store.edit().putFloat("fontScale", next.fontScale).putBoolean("keywords", next.keywordColoring)
            .putBoolean("rainbow", next.rainbowLyrics)
            .putBoolean("description", next.showDescription).putBoolean("square", next.squarePortrait)
            .putBoolean("hanger", next.showHanger).putBoolean("spectrum", next.showSpectrum)
            .putBoolean("line", next.lineSpectrum).putBoolean("custom", next.useCustom)
            .putString("path", next.portraitPath).putFloat("offset", next.portraitOffset)
            .putBoolean("rainbowBars", next.rainbowBars).apply()
        if (previous != next.portraitPath && previous.isNotEmpty()) {
            File(previous).takeIf { it.parentFile == folder }?.delete()
        }
    }

    suspend fun importPortrait(context: Context, uri: Uri) {
        var pending: File? = null
        try {
            val path = withContext(Dispatchers.IO) {
                val resolver = context.contentResolver
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid image")
                val options = BitmapFactory.Options()
                while (maxOf(bounds.outWidth, bounds.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1536) {
                    options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
                }
                val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    ?: throw IOException("Cannot decode portrait")
                try {
                    folder.mkdirs()
                    val file = File.createTempFile("portrait-", ".png", folder)
                    pending = file
                    file.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("Cannot save portrait") }
                    file.absolutePath
                } finally { bitmap.recycle() }
            }
            update(value.copy(portraitPath = path, useCustom = true))
            pending = null
        } finally { pending?.delete() }
    }

}

@Composable
internal fun BoxScope.MonetMenu(settings: MonetPreferences, dark: Boolean, frost: FrostBackdrop) {
    var open by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    val motion = remember { CornerMotion(bottomOrigin = true) }
    val frame = remember { mutableIntStateOf(0) }
    var geometry by remember { mutableIntStateOf(0) }
    val moving by remember { derivedStateOf { frame.intValue; !motion.docked } }
    val dockWidth = 48.dp
    val dockHeight = 48.dp
    SideEffect { motion.dockBounds(CornerRect(0f, 0f, dockWidth.value, dockHeight.value)) }
    LaunchedEffect(open, pressed, geometry, dockWidth) {
        var last = System.nanoTime()
        do {
            val again = withFrameNanos { now ->
                val active = motion.step(open, (now - last) / 1e9f, pressed)
                last = now
                frame.intValue++
                active
            }
        } while (again)
    }
    val navigation = LocalCornerNavigation.current
    SideEffect { navigation?.lyricsMenuOpen = open }
    DisposableEffect(navigation) { onDispose { navigation?.lyricsMenuOpen = false } }
    PinMusicBarSide(open || moving || pressed)
    BackHandler(open) { open = false }
    if (open) Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { open = false } })
    val ink = if (dark) Color(0xFFF4F4F5) else Color(0xFF1C1917)
    val viewport = LocalLyricsViewport.current
    val landscape = viewport.landscape
    val clearance = LocalPlayerClearance.current
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val panel = clearance?.panel ?: Rect.Zero
    val density = LocalDensity.current
    val overlaps = !landscape && !anchor.isEmpty && !panel.isEmpty &&
        panel.left < anchor.left + with(density) { dockWidth.toPx() } && panel.right > anchor.left
    val footerBottom = rustTravel(if (landscape) 0f else
        (MusicBarDockBottom + CORNER_BUTTON_DIAMETER.dp).value, 14.0,
        (MusicBarDockBottom + CORNER_BUTTON_DIAMETER.dp).value)
    val lift = rustTravel(if (overlaps) (anchor.bottom - panel.top).coerceAtLeast(0f) else 0f, 19.0)
    val inset = rustTravel(if (overlaps) with(density) { (MusicBarPanelSide - MusicBarDockSide).toPx() } else 0f, 19.0)
    val topClearance = viewport.top + CORNER_BUTTON_DIAMETER + 18f
    val bottomClearance = viewport.bottom + footerBottom.floatValue + 16f + (lift.floatValue / density.density)
    val maxMenuHeight = (viewport.height - topClearance - bottomClearance).coerceAtLeast(180f).dp
    val dockHidden = navigation?.nebbiaChromeHidden == true && navigation.lyricsMenuOpen != true
    val dockAlpha by animateFloatAsState(
        targetValue = if (dockHidden) 0f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "lyricsMenuDockAlpha",
    )
    Box(Modifier.align(AbsoluteAlignment.BottomLeft)
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .absolutePadding(left = MusicBarDockSide, right = 16.dp,
            bottom = footerBottom.floatValue.dp)
        .graphicsLayer { alpha = dockAlpha }
        .onGloballyPositioned { anchor = it.boundsInRoot() }) {
        CornerBubble(modifier = Modifier.absoluteOffset { IntOffset(inset.floatValue.roundToInt(), -lift.floatValue.roundToInt()) }
            .padding(bottom = 12.dp)
            .heightIn(max = maxMenuHeight)
            .then(if (landscape) Modifier.widthIn(max = 320.dp) else Modifier),
            attachedToPlayer = true, motion = motion, frame = frame, active = open || moving, right = false,
            frost = frost, dark = dark,
            avatar = null, label = "歌词设置", title = "歌词设置", dockWidth = dockWidth, dockHeight = dockHeight,
            artworkPlaceholder = {
                Box(
                    Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.lyrics_settings),
                        contentDescription = null,
                        modifier = Modifier.size(21.dp),
                        colorFilter = ColorFilter.tint(ink),
                    )
                }
            }, onPressed = { pressed = it }, onGeometryChanged = { Snapshot.withoutReadObservation { geometry++ } },
            onClick = { open = !open }) {
            LyricsSettingsContent(settings = settings, onClose = { open = false })

        }
    }
}


/** 「歌词设置」面板内容：播放页悬浮菜单与音乐条弹出的设置面板共用。 */
@Composable
internal fun LyricsSettingsContent(
    settings: MonetPreferences,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = settings.value
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            error = null
            try { settings.importPortrait(context, uri) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "无法读取这张图片，请重新选择。" }
            finally { importing = false }
        }
    }
    var backgroundError by remember { mutableStateOf<String?>(null) }
    val imageBackgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            backgroundError = null
            settings.updateBackground(uri.toString(), "image")
        }
    }
    val videoBackgroundPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            backgroundError = null
            settings.updateBackground(uri.toString(), "video")
        }
    }
    // A glass bubble has no Material Surface to supply its content colour.
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        val style = settings.style
        val isNebbia = style == "nebbia"
        val isCandy = style == "candy"
        val isHanabi = style == "hanabi"
        val isStamp = style == "stamp"
        val isCadenza = style == "cadenza"
        val isDiorama = style == "diorama"
        val nebbia = settings.nebbia
        val candy = settings.candy
        Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    LyricsStylePicker(style) { settings.updateStyle(it) }
                    LyricsCardGroup("性能与流畅度") {
                        LyricsFpsRow(settings.performanceFps) { settings.updatePerformanceFps(it) }
                        Text(
                            "默认 60 帧；30 帧更省电，120 帧需要屏幕支持高刷新率，否则会跟随屏幕刷新率。",
                            fontSize = 12.sp,
                            color = LocalContentColor.current.copy(alpha = 0.58f),
                            modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                        )
                    }
                    val app = FoliaApp.from(LocalContext.current)
                    LyricsCardGroup("桌面歌词") {
                        MonetSwitch("桌面悬浮歌词", app.displaySettings.floatingLyricsEnabled) { enabled ->
                            FloatingLyricsPermission.toggleFromUi(app, app.displaySettings, enabled)
                        }
                    }
                    if (isNebbia) {
                        LyricsCardGroup("手写与雾气") {
                            LyricsSlider("歌词字号", "${(nebbia.fontScale * 100).roundToInt()}%",
                                nebbia.fontScale, 0.7f..1.4f) {
                                settings.updateNebbia(nebbia.copy(fontScale = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("笔触粗细", "${(nebbia.strokeWidth * 100).roundToInt()}",
                                nebbia.strokeWidth, 0.04f..0.16f) {
                                settings.updateNebbia(nebbia.copy(strokeWidth = (it * 200).roundToInt() / 200f))
                            }
                            LyricsDivider()
                            LyricsSlider("书写速度", "${"%.1fx".format(java.util.Locale.US, nebbia.writeSpeed)}",
                                nebbia.writeSpeed, 0.4f..2.2f) {
                                settings.updateNebbia(nebbia.copy(writeSpeed = (it * 10).roundToInt() / 10f))
                            }
                            LyricsDivider()
                            LyricsSlider("雾气浓度", "${(nebbia.mist * 100).roundToInt()}%",
                                nebbia.mist, 0.25f..1.0f) {
                                settings.updateNebbia(nebbia.copy(mist = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("重雾时长", "${"%.1fs".format(java.util.Locale.US, nebbia.refog)}",
                                nebbia.refog, 1.0f..10.0f) {
                                settings.updateNebbia(nebbia.copy(refog = (it * 2).roundToInt() / 2f))
                            }
                            LyricsDivider()
                            MonetSwitch("手指擦除", nebbia.fingerWipe) {
                                settings.updateNebbia(nebbia.copy(fingerWipe = it))
                            }
                        }
                        LyricsCardGroup("雨夜窗景") {
                            LyricsSlider("车速", "${"%.1fx".format(java.util.Locale.US, nebbia.busSpeed)}",
                                nebbia.busSpeed, 0.0f..2.5f) {
                                settings.updateNebbia(nebbia.copy(busSpeed = (it * 10).roundToInt() / 10f))
                            }
                            LyricsDivider()
                            LyricsSlider("霓虹亮度", "${(nebbia.neon * 100).roundToInt()}%",
                                nebbia.neon, 0.0f..2.0f) {
                                settings.updateNebbia(nebbia.copy(neon = (it * 10).roundToInt() / 10f))
                            }
                            LyricsDivider()
                            LyricsSlider("雨滴密度", "${(nebbia.rainHit * 100).roundToInt()}%",
                                nebbia.rainHit, 0.0f..2.5f) {
                                settings.updateNebbia(nebbia.copy(rainHit = (it * 10).roundToInt() / 10f))
                            }
                        }
                        LyricsFooterActions(
                            resetEnabled = true,
                            onReset = { settings.updateNebbia(settings.nebbiaDefaults) },
                            onDone = onClose,
                        )
                    } else if (isHanabi) {
                        val hanabi = settings.hanabi
                        LyricsCardGroup("烟花") {
                            LyricsSlider("色块浓度", "${(hanabi.blockOpacity * 100).roundToInt()}%",
                                hanabi.blockOpacity, 0f..1f) {
                                settings.updateHanabi(hanabi.copy(blockOpacity = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("烟花密度", "${(hanabi.spark * 100).roundToInt()}%",
                                hanabi.spark, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(spark = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("装饰密度", "${(hanabi.ornament * 100).roundToInt()}%",
                                hanabi.ornament, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(ornament = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("文字动效", "${(hanabi.textMotion * 100).roundToInt()}%",
                                hanabi.textMotion, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(textMotion = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("上升速度", "${(hanabi.riseSpeed * 100).roundToInt()}%",
                                hanabi.riseSpeed, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(riseSpeed = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("镜面旋转", "${(hanabi.spin * 100).roundToInt()}%",
                                hanabi.spin, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(spin = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("辉光", "${(hanabi.glow * 100).roundToInt()}%",
                                hanabi.glow, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(glow = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("整体辉光", "${(hanabi.bloom * 100).roundToInt()}%",
                                hanabi.bloom, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(bloom = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("副歌辉光", "${(hanabi.chorus * 100).roundToInt()}%",
                                hanabi.chorus, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(chorus = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("夜空浓度", "${(hanabi.sky * 100).roundToInt()}%",
                                hanabi.sky, 0f..1f) {
                                settings.updateHanabi(hanabi.copy(sky = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("拼贴密度", "${(hanabi.collage * 100).roundToInt()}%",
                                hanabi.collage, 0f..2f) {
                                settings.updateHanabi(hanabi.copy(collage = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSegmentedRow("上升镜头", "关", "开", hanabi.launches) {
                                settings.updateHanabi(hanabi.copy(launches = it))
                            }
                            LyricsDivider()
                            LyricsSegmentedRow("片框", "关", "开", hanabi.overlayFrame) {
                                settings.updateHanabi(hanabi.copy(overlayFrame = it))
                            }
                            LyricsDivider()
                            LyricsSegmentedRow("纯文字", "关", "开", hanabi.textOnly) {
                                settings.updateHanabi(hanabi.copy(textOnly = it))
                            }
                            LyricsFooterActions(
                                resetEnabled = true,
                                onReset = { settings.updateHanabi(settings.hanabiDefaults) },
                                onDone = onClose,
                            )
                        }
                    } else if (isStamp) {
                        LyricsCardGroup("邮票") {
                            LyricsSlider("竖屏字号", "${(settings.stamp.fontScale * 100).roundToInt()}%",
                                settings.stamp.fontScale, .7f..1.5f) {
                                settings.updateStamp(settings.stamp.copy(fontScale = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("横屏字号", "${(settings.stamp.fontScaleWide * 100).roundToInt()}%",
                                settings.stamp.fontScaleWide, .7f..1.5f) {
                                settings.updateStamp(settings.stamp.copy(fontScaleWide = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                                LyricColorRow("已唱颜色", settings.stamp.sungColor.ifBlank { "#1C1917" }) {
                                    settings.updateStamp(settings.stamp.copy(sungColor = it.ifBlank { "#1C1917" }))
                                }
                                Spacer(Modifier.height(8.dp))
                                LyricColorRow("未唱颜色", settings.stamp.unsungColor.ifBlank { "#8A8785" }) {
                                    settings.updateStamp(settings.stamp.copy(unsungColor = it.ifBlank { "#8A8785" }))
                                }
                                Spacer(Modifier.height(8.dp))
                                LyricColorRow("节奏频谱条颜色", settings.stamp.spectrumColor.ifBlank { "#44403C" }) {
                                    settings.updateStamp(settings.stamp.copy(spectrumColor = it.ifBlank { "#44403C" }))
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "唱到的字用已唱颜色，还没唱到的用未唱颜色；留空就是莫奈默认（已唱 #1C1917、未唱 #8A8785）。节奏频谱条会跟着鼓点起伏，填 #RRGGBB 就能换色",
                                    fontSize = 11.sp,
                                    color = LocalContentColor.current.copy(alpha = 0.5f),
                                    modifier = Modifier.padding(top = 8.dp, start = 38.dp),
                                )
                            }
                        }
                        LyricsFooterActions(
                            resetEnabled = true,
                            onReset = {
                                settings.updateStamp(StampOptions())
                            },
                            onDone = onClose,
                        )
                    } else if (isCandy) {
                        LyricsCardGroup("糖果派对") {
                            LyricsSlider("穿梭速度", "${(candy.flightSpeed * 100).roundToInt()}%",
                                candy.flightSpeed, 0.55f..1.2f) {
                                settings.updateCandy(candy.copy(flightSpeed = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("纵深距离", "${(candy.depth * 100).roundToInt()}%",
                                candy.depth, 0.55f..1.65f) {
                                settings.updateCandy(candy.copy(depth = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("文字弹性", "${(candy.spring * 100).roundToInt()}%",
                                candy.spring, 0f..1.5f) {
                                settings.updateCandy(candy.copy(spring = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            LyricsSlider("唱词律动", "${(candy.beat * 100).roundToInt()}%",
                                candy.beat, 0f..1.5f) {
                                settings.updateCandy(candy.copy(beat = (it * 20).roundToInt() / 20f))
                            }
                        }
                        LyricsCardGroup("画面") {
                            MonetSwitch("透明背景", candy.transparent) {
                                settings.updateCandy(candy.copy(transparent = it))
                            }
                            LyricsDivider()
                            LyricsSegmentedRow("渲染精度", "省电", "清晰", candy.renderScale >= 0.9f) {
                                settings.updateCandy(candy.copy(renderScale = if (it) 1f else 0.8f))
                            }
                        }
                        LyricsFooterActions(
                            resetEnabled = true,
                            onReset = { settings.updateCandy(settings.candyDefaults) },
                            onDone = onClose,
                        )
                    } else if (isCadenza || isDiorama) {
                        val title = if (isCadenza) "心象" else "镜台"
                        val description = if (isCadenza)
                            "字符散落成云，焦点字被光圈套住；音频电平会托起整行字。"
                        else
                            "歌词排布在蜿蜒的三维路径上，镜头沿每个方块飞行，景深与雾带逐层退去。"
                        LyricsCardGroup(title) {
                            Text(
                                description,
                                fontSize = 12.sp,
                                color = LocalContentColor.current.copy(alpha = 0.62f),
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                            LyricsDivider()
                            LyricsSlider("歌词字号", "${(options.fontScale * 100).roundToInt()}%",
                                options.fontScale, 0.7f..1.5f) {
                                settings.update(options.copy(fontScale = (it * 20).roundToInt() / 20f))
                            }
                        }
                        CustomBackgroundCard(
                            settings = settings,
                            error = backgroundError,
                            onPickImage = {
                                runCatching { imageBackgroundPicker.launch(arrayOf("image/*")) }
                                    .onFailure { backgroundError = "无法打开图片选择器。" }
                            },
                            onPickVideo = {
                                runCatching { videoBackgroundPicker.launch(arrayOf("video/*")) }
                                    .onFailure { backgroundError = "无法打开视频选择器。" }
                            },
                        )
                        LyricsFooterActions(
                            resetEnabled = true,
                            onReset = { settings.update(options.copy(fontScale = 1.2f)) },
                            onDone = onClose,
                        )
                    } else {
                        LyricsCardGroup("排版与频谱") {
                            LyricsSegmentedRow("歌词颜色", "原版颜色", "彩虹", options.rainbowLyrics) {
                                settings.update(options.copy(rainbowLyrics = it))
                            }
                            AnimatedVisibility(
                                visible = options.rainbowLyrics,
                                enter = expandVertically(tween(120, easing = FastOutSlowInEasing)) + fadeIn(tween(100)),
                                exit = shrinkVertically(tween(100, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
                            ) {
                                Column {
                                    LyricsDivider()
                                    LyricsSegmentedRow("彩虹样式", "行行同色", "逐字彩虹", settings.rainbowPerChar) {
                                        settings.updateRainbowPerChar(it)
                                    }
                                }
                            }
                            LyricsDivider()
                            LyricsSlider("歌词字号", "${(options.fontScale * 100).roundToInt()}%",
                                options.fontScale, .7f..1.5f) {
                                settings.update(options.copy(fontScale = (it * 20).roundToInt() / 20f))
                            }
                            LyricsDivider()
                            MonetSwitch("关键词着色", options.keywordColoring) {
                                settings.update(options.copy(keywordColoring = it))
                            }
                            LyricsDivider()
                            MonetSwitch("显示音频频谱", options.showSpectrum) {
                                settings.update(options.copy(showSpectrum = it))
                            }
                            AnimatedVisibility(
                                visible = options.showSpectrum,
                                enter = expandVertically(tween(120, easing = FastOutSlowInEasing)) + fadeIn(tween(100)),
                                exit = shrinkVertically(tween(100, easing = FastOutSlowInEasing)) + fadeOut(tween(80)),
                            ) {
                                Column {
                                    LyricsDivider()
                                    LyricsSegmentedRow("频谱样式", "柱状", "曲线", options.lineSpectrum) {
                                        settings.update(options.copy(lineSpectrum = it))
                                    }
                                    // 曲线没有柱子，彩虹柱状只在柱状样式下出现。
                                    if (!options.lineSpectrum) {
                                        LyricsDivider()
                                        MonetSwitch("彩虹柱状", options.rainbowBars) {
                                            settings.update(options.copy(rainbowBars = it))
                                        }
                                    }
                                }
                            }
                            LyricsDivider()
                            MonetSwitch("粒子漂浮", settings.particleDrift) {
                                settings.updateParticleDrift(it)
                            }
                            Text(
                                "频谱上方往上飘一些细小的光尘，飘一会儿淡掉散开，颜色跟光丝浮光一致",
                                fontSize = 11.sp,
                                color = LocalContentColor.current.copy(alpha = 0.5f),
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                        CustomBackgroundCard(
                            settings = settings,
                            error = backgroundError,
                            onPickImage = {
                                runCatching { imageBackgroundPicker.launch(arrayOf("image/*")) }
                                    .onFailure { backgroundError = "无法打开图片选择器。" }
                            },
                            onPickVideo = {
                                runCatching { videoBackgroundPicker.launch(arrayOf("video/*")) }
                                    .onFailure { backgroundError = "无法打开视频选择器。" }
                            },
                        )
                        LyricsCardGroup("宽屏肖像") {
                            MonetSwitch("显示肖像拖动柄", options.showHanger) {
                                settings.update(options.copy(showHanger = it))
                            }
                            LyricsDivider()
                            LyricsSegmentedRow("肖像比例", "方形", "长方形", !options.squarePortrait) {
                                settings.update(options.copy(squarePortrait = !it))
                            }
                            if (options.portraitPath.isNotEmpty()) {
                                LyricsDivider()
                                LyricsSegmentedRow("肖像来源", "封面", "自选", options.useCustom) {
                                    settings.update(options.copy(useCustom = it))
                                }
                            }
                            LyricsDivider()
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LyricsPillButton(
                                    label = if (importing) "正在读取…" else "选择肖像图片",
                                    primary = false,
                                    enabled = !importing,
                                    modifier = Modifier.weight(1f),
                                    onClick = { picker.launch("image/*") },
                                )
                                if (options.portraitPath.isNotEmpty()) {
                                    LyricsPillButton(
                                        label = "清除图片",
                                        primary = false,
                                        enabled = !importing,
                                        onClick = { settings.update(options.copy(portraitPath = "", useCustom = false)) },
                                    )
                                }
                            }
                            error?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                                    modifier = Modifier.padding(bottom = 6.dp))
                            }
                        }
                        LyricsCardGroup("歌词颜色") {
                            LyricColorField(settings)
                        }
                        LyricsFooterActions(
                            resetEnabled = !importing,
                            onReset = {
                                settings.update(settings.defaults)
                                settings.updateRainbowPerChar(true)
                                settings.clearBackground()
                            },
                            onDone = onClose,
                        )
                    }
                }
    }
}

/** 自定义歌词颜色：已唱、未唱各一色，粘贴网页上抄来的编号就立刻生效。 */
@Composable
private fun LyricColorField(settings: MonetPreferences) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("自定义歌词颜色", fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = LocalContentColor.current.copy(alpha = .72f), modifier = Modifier.padding(start = 4.dp))
        LyricColorRow(
            label = "已唱",
            value = settings.lyricColorActive,
            onChange = { settings.useLyricColor(true, it) },
        )
        LyricColorRow(
            label = "未唱",
            value = settings.lyricColorPending,
            onChange = { settings.useLyricColor(false, it) },
        )
        Text(
            "认 #RRGGBB / RRGGBB / #RGB / rgb(r,g,b)，填完立刻生效；未唱留空就跟已唱同色",
            fontSize = 11.sp,
            color = LocalContentColor.current.copy(alpha = .5f),
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

@Composable
private fun LyricColorRow(label: String, value: String, onChange: (String) -> Unit) {
    var draft by remember { mutableStateOf(value) }
    LaunchedEffect(value) { if (value != draft) draft = value }
    val parsed = remember(draft) { parseLyricColor(draft) }
    val ink = LocalContentColor.current
    val accent = MaterialTheme.colorScheme.primary
    val bad = draft.isNotEmpty() && parsed == null
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, fontSize = 12.sp, color = ink.copy(alpha = .62f), modifier = Modifier.width(30.dp))
        Row(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(ink.copy(alpha = .06f))
                .border(1.dp, if (bad) Color(0xFFE5484D).copy(alpha = .65f) else accent.copy(alpha = .26f), RoundedCornerShape(12.dp))
                .padding(horizontal = 11.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(17.dp).clip(CircleShape)
                .background(if (parsed != null) Color(parsed) else ink.copy(alpha = .14f))
                .border(1.dp, ink.copy(alpha = .20f), CircleShape))
            BasicTextField(
                value = draft,
                onValueChange = { input ->
                    val trimmed = input.take(18)
                    draft = trimmed
                    // 只把能认出来的写进偏好，避免半截输入把歌词刷黑。
                    if (trimmed.isBlank() || parseLyricColor(trimmed) != null) onChange(trimmed)
                },
                singleLine = true,
                cursorBrush = SolidColor(accent),
                textStyle = TextStyle(color = ink, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (draft.isEmpty()) Text("#7C5CFF", fontSize = 14.sp, color = ink.copy(alpha = .34f))
                    inner()
                },
            )
            if (draft.isNotEmpty()) {
                Text("清除", fontSize = 12.sp, color = accent.copy(alpha = .82f),
                    modifier = Modifier.springPress().clickable(role = Role.Button) {
                        draft = ""
                        onChange("")
                    })
            }
        }
    }
}

@Composable
private fun LyricsStylePicker(style: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("歌词样式", fontSize = 13.sp, fontWeight = FontWeight.Medium,
            color = LocalContentColor.current.copy(alpha = 0.72f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StylePreviewCard(
                title = "莫奈",
                subtitle = "Monet",
                selected = style == "monet",
                variant = "monet",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("monet") },
            )
            StylePreviewCard(
                title = "雾笺",
                subtitle = "Nebbia",
                selected = style == "nebbia",
                variant = "nebbia",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("nebbia") },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StylePreviewCard(
                title = "糖果派对",
                subtitle = "Candy",
                selected = style == "candy",
                variant = "candy",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("candy") },
            )
            StylePreviewCard(
                title = "烟花",
                subtitle = "Hanabi",
                selected = style == "hanabi",
                variant = "hanabi",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("hanabi") },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StylePreviewCard(
                title = "心象",
                subtitle = "Cadenza",
                selected = style == "cadenza",
                variant = "cadenza",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("cadenza") },
            )
            StylePreviewCard(
                title = "镜台",
                subtitle = "Diorama",
                selected = style == "diorama",
                variant = "diorama",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("diorama") },
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StylePreviewCard(
                title = "邮票",
                subtitle = "Stamp",
                selected = style == "stamp",
                variant = "stamp",
                modifier = Modifier.weight(1f),
                onClick = { onSelect("stamp") },
            )
            Box(Modifier.weight(1f))
        }
    }
}

@Composable
private fun StylePreviewCard(
    title: String,
    subtitle: String,
    selected: Boolean,
    variant: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val nebbia = variant == "nebbia"
    val candy = variant == "candy"
    val hanabi = variant == "hanabi"
    val cadenza = variant == "cadenza"
    val diorama = variant == "diorama"
    val stamp = variant == "stamp"
    val darkPreview = nebbia || hanabi || cadenza || diorama
    val accent = MaterialTheme.colorScheme.primary
    val borderColor by animateColorAsState(
        if (selected) accent else LocalContentColor.current.copy(alpha = 0.14f),
        label = "styleBorder",
    )
    val scale by animateFloatAsState(
        if (selected) 1f else 0.97f,
        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "styleScale",
    )
    val shape = RoundedCornerShape(16.dp)
    val bgBrush = when {
        nebbia -> Brush.linearGradient(listOf(Color(0xFF101829), Color(0xFF1E293B), Color(0xFF282436)))
        candy -> Brush.linearGradient(listOf(Color(0xFFFDE7F3), Color(0xFFE9E4FF), Color(0xFFDFF6F3)))
        hanabi -> Brush.linearGradient(listOf(Color(0xFF0B0D24), Color(0xFF1B1F44), Color(0xFF2A1B3D)))
        cadenza -> Brush.linearGradient(listOf(Color(0xFF121726), Color(0xFF20223A), Color(0xFF2D2742)))
        diorama -> Brush.linearGradient(listOf(Color(0xFF060A15), Color(0xFF0D1730), Color(0xFF181437)))
        stamp -> Brush.linearGradient(listOf(Color(0xFFE9F2F7), Color(0xFFC6DBE8), Color(0xFF8FA9BD)))
        else -> Brush.linearGradient(listOf(Color(0xFFFBF9F5), Color(0xFFF1ECE2)))
    }
    val textPrimary = when {
        darkPreview -> Color(0xFFF4F6FA)
        candy -> Color(0xFF3B2B3F)
        stamp -> Color(0xFF20272E)
        else -> Color(0xFF1C1917)
    }
    val textSecondary = when {
        darkPreview -> Color(0xFFA8B5CC)
        candy -> Color(0xFF8A6E93)
        stamp -> Color(0xFF66737F)
        else -> Color(0xFF78716C)
    }
    Box(
        modifier = modifier
            .height(66.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(bgBrush)
            .border(BorderStroke(if (selected) 2.dp else 1.dp, borderColor), shape)
            .springPress().clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Canvas(Modifier.matchParentSize()) {
            if (cadenza) {
                // Scattered glyph dots gathered around a haloed focus character.
                val halo = Offset(size.width * 0.27f, size.height * 0.52f)
                drawCircle(Color(0x33FFD8A8), radius = size.height * 0.33f, center = halo)
                drawCircle(Color(0xCCFFD8A8), radius = size.height * 0.23f, center = halo, style = Stroke(width = 1.8f))
                drawCircle(Color(0xFFFFE8C8), radius = size.height * 0.055f, center = halo)
                val dots = listOf(
                    Offset(0.48f, 0.24f), Offset(0.62f, 0.62f), Offset(0.78f, 0.36f),
                    Offset(0.88f, 0.72f), Offset(0.55f, 0.82f), Offset(0.72f, 0.18f),
                )
                dots.forEachIndexed { index, at ->
                    drawCircle(
                        Color(if (index % 2 == 0) 0x99B9C8FF else 0x77C4B5FD),
                        radius = size.height * (0.035f + (index % 3) * 0.012f),
                        center = Offset(size.width * at.x, size.height * at.y),
                    )
                }
                drawLine(
                    Color(0x55FFD8A8),
                    start = Offset(size.width * 0.41f, size.height * 0.34f),
                    end = Offset(size.width * 0.48f, size.height * 0.26f),
                    strokeWidth = 1.2f,
                )
            } else if (diorama) {
                // Receding slabs on a winding corridor: three depth planes with guide rails.
                drawLine(
                    Color(0x338DD5FF),
                    start = Offset(size.width * 0.18f, size.height * 0.56f),
                    end = Offset(size.width * 0.82f, size.height * 0.30f),
                    strokeWidth = 1.0f,
                )
                drawLine(
                    Color(0x228DD5FF),
                    start = Offset(size.width * 0.18f, size.height * 0.56f),
                    end = Offset(size.width * 0.82f, size.height * 0.80f),
                    strokeWidth = 1.0f,
                )
                drawCircle(Color(0x338DD5FF), radius = size.height * 0.24f,
                    center = Offset(size.width * 0.42f, size.height * 0.5f))
                drawRoundRect(
                    Color(0x662A3A62),
                    topLeft = Offset(size.width * 0.48f, size.height * 0.30f),
                    size = Size(size.width * 0.30f, size.height * 0.13f),
                    cornerRadius = CornerRadius(3f, 3f),
                )
                drawRoundRect(
                    Color(0x99C4B5FD),
                    topLeft = Offset(size.width * 0.55f, size.height * 0.46f),
                    size = Size(size.width * 0.32f, size.height * 0.16f),
                    cornerRadius = CornerRadius(3f, 3f),
                )
                drawRoundRect(
                    Color(0x667DD3FC),
                    topLeft = Offset(size.width * 0.38f, size.height * 0.64f),
                    size = Size(size.width * 0.26f, size.height * 0.13f),
                    cornerRadius = CornerRadius(3f, 3f),
                )
            } else if (nebbia) {
                // Soft warm streetlight bokeh + diagonal raindrop hints on night glass.
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x66FFB35C), Color.Transparent),
                        center = Offset(size.width * 0.84f, size.height * 0.30f),
                        radius = size.height * 0.72f,
                    ),
                    radius = size.height * 0.72f,
                    center = Offset(size.width * 0.84f, size.height * 0.30f),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x445FA8FF), Color.Transparent),
                        center = Offset(size.width * 0.72f, size.height * 0.78f),
                        radius = size.height * 0.55f,
                    ),
                    radius = size.height * 0.55f,
                    center = Offset(size.width * 0.72f, size.height * 0.78f),
                )
            } else if (hanabi) {
                // 夜空 + 一朵烟花：花火的招牌。
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x55FF7AC6), Color.Transparent),
                        center = Offset(size.width * 0.30f, size.height * 0.68f),
                        radius = size.height * 0.60f,
                    ),
                    radius = size.height * 0.60f,
                    center = Offset(size.width * 0.30f, size.height * 0.68f),
                )
                drawCircle(Color(0xCCFFF4C2), radius = size.height * 0.035f,
                    center = Offset(size.width * 0.30f, size.height * 0.62f))
                for (k in 0 until 8) {
                    val angle = (k / 8f) * 6.2832f
                    drawLine(
                        Color(0x99FFE9A8),
                        start = Offset(size.width * 0.30f, size.height * 0.62f),
                        end = Offset(
                            size.width * 0.30f + kotlin.math.cos(angle) * size.height * 0.26f,
                            size.height * 0.62f + kotlin.math.sin(angle) * size.height * 0.26f,
                        ),
                        strokeWidth = 1.4f,
                    )
                }
                drawCircle(Color(0x99FFFFFF), radius = size.height * 0.06f,
                    center = Offset(size.width * 0.80f, size.height * 0.28f))
            } else if (candy) {
                // Sugar pearls and a soft candy sheen on pastel glass.
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x66FFFFFF), Color.Transparent),
                        center = Offset(size.width * 0.30f, size.height * 0.26f),
                        radius = size.height * 0.62f,
                    ),
                    radius = size.height * 0.62f,
                    center = Offset(size.width * 0.30f, size.height * 0.26f),
                )
                drawCircle(Color(0x99FFFFFF), radius = size.height * 0.13f,
                    center = Offset(size.width * 0.82f, size.height * 0.32f))
                drawCircle(Color(0x55FF9EC7), radius = size.height * 0.09f,
                    center = Offset(size.width * 0.72f, size.height * 0.72f))
                drawCircle(Color(0x5566D9F2), radius = size.height * 0.07f,
                    center = Offset(size.width * 0.90f, size.height * 0.66f))
            } else {
                // Subtle editorial layout lines on warm paper.
                drawRoundRect(
                    color = Color(0x181C1917),
                    topLeft = Offset(size.width * 0.70f, size.height * 0.16f),
                    size = Size(size.width * 0.24f, size.height * 0.66f),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                )
            }
        }
        Column(Modifier.align(Alignment.CenterStart), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = textPrimary,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(subtitle, fontSize = 11.sp, color = textSecondary)
        }
        if (selected) {
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            nebbia -> Color(0xFFFFC078)
                            cadenza -> Color(0xFFFFD8A8)
                            diorama -> Color(0xFF7DD3FC)
                            else -> accent
                        },
                    ),
            )
        }
    }
}

@Composable
private fun LyricsCardGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    val ink = LocalContentColor.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = ink.copy(alpha = 0.54f),
            modifier = Modifier.padding(start = 4.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(ink.copy(alpha = 0.05f))
                .padding(horizontal = 14.dp, vertical = 4.dp),
            content = content,
        )
    }
}

@Composable
private fun LyricsDivider() {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(LocalContentColor.current.copy(alpha = 0.08f)))
}

@Composable
private fun LyricsSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit,
) {
    val ink = LocalContentColor.current
    val accent = MaterialTheme.colorScheme.primary
    val span = (range.endInclusive - range.start).coerceAtLeast(1e-4f)
    val fraction = ((value - range.start) / span).coerceIn(0f, 1f)
    var dragging by remember { mutableStateOf(false) }
    val currentChange by rememberUpdatedState(change)
    val thumbScale by animateFloatAsState(
        targetValue = if (dragging) 1.18f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "lyricsSliderThumb",
    )
    fun updateFromX(x: Float, width: Float, pad: Float) {
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        val raw = ((x - pad) / usable).coerceIn(0f, 1f)
        currentChange(range.start + raw * span)
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(valueText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = accent)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(32.dp)
                .pointerInput(range) {
                    detectTapGestures { offset -> updateFromX(offset.x, size.width.toFloat(), 10.dp.toPx()) }
                }
                .pointerInput(range) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            dragging = true
                            updateFromX(offset.x, size.width.toFloat(), 10.dp.toPx())
                        },
                        onDragEnd = { dragging = false },
                        onDragCancel = { dragging = false },
                        onHorizontalDrag = { pointer, _ ->
                            pointer.consume()
                            updateFromX(pointer.position.x, size.width.toFloat(), 10.dp.toPx())
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val pad = 10.dp.toPx()
                val cy = size.height / 2f
                val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
                val thumbX = pad + trackW * fraction
                val trackH = 5.5.dp.toPx()
                drawLine(ink.copy(alpha = 0.14f), Offset(pad, cy), Offset(pad + trackW, cy), trackH, StrokeCap.Round)
                drawLine(accent.copy(alpha = 0.88f), Offset(pad, cy), Offset(thumbX, cy), trackH, StrokeCap.Round)
                val r = 8.5.dp.toPx() * thumbScale
                drawCircle(Color.Black.copy(alpha = 0.16f), r + 1.2.dp.toPx(), Offset(thumbX, cy + 1.dp.toPx()))
                drawCircle(Color.White, r, Offset(thumbX, cy))
                drawCircle(accent, r * 0.44f, Offset(thumbX, cy))
            }
        }
    }
}

@Composable
private fun MonetSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(checked, role = Role.Switch, onValueChange = change)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun LyricsSegmentedRow(label: String, first: String, second: String, secondSelected: Boolean, change: (Boolean) -> Unit) {
    val ink = LocalContentColor.current
    val accent = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Row(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(ink.copy(alpha = 0.08f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            listOf(first to false, second to true).forEach { (text, isSecond) ->
                val active = secondSelected == isSecond
                val bg by animateColorAsState(
                    if (active) accent else Color.Transparent,
                    tween(140, easing = FastOutSlowInEasing),
                    label = "segBg",
                )
                val fg by animateColorAsState(
                    if (active) MaterialTheme.colorScheme.onPrimary else ink.copy(alpha = 0.72f),
                    tween(140, easing = FastOutSlowInEasing),
                    label = "segFg",
                )
                val src = remember(text) { MutableInteractionSource() }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(bg)
                        .springPress().clickable(interactionSource = src, indication = null) { change(isSecond) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(text, fontSize = 12.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium, color = fg)
                }
            }
        }
    }
}

@Composable
private fun LyricsFpsRow(selectedFps: Int, onChange: (Int) -> Unit) {
    val ink = LocalContentColor.current
    val accent = MaterialTheme.colorScheme.primary
    val choices = listOf(30, 60, 120)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f)) {
            Text("性能帧率", fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text("上限", fontSize = 11.sp, color = ink.copy(alpha = 0.5f))
        }
        Row(
            Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(ink.copy(alpha = 0.08f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            choices.forEach { fps ->
                val active = selectedFps == fps
                val bg by animateColorAsState(
                    if (active) accent else Color.Transparent,
                    tween(140, easing = FastOutSlowInEasing),
                    label = "fpsBg",
                )
                val fg by animateColorAsState(
                    if (active) MaterialTheme.colorScheme.onPrimary else ink.copy(alpha = 0.72f),
                    tween(140, easing = FastOutSlowInEasing),
                    label = "fpsFg",
                )
                val src = remember(fps) { MutableInteractionSource() }
                Box(
                    Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(bg)
                        .springPress().clickable(interactionSource = src, indication = null) { onChange(fps) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        fps.toString(),
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        color = fg,
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsFooterActions(resetEnabled: Boolean, onReset: () -> Unit, onDone: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        LyricsPillButton("恢复默认", primary = false, enabled = resetEnabled, modifier = Modifier.weight(1f), onClick = onReset)
        LyricsPillButton("完成", primary = true, enabled = true, modifier = Modifier.weight(1f), onClick = onDone)
    }
}

@Composable
private fun LyricsPillButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val ink = LocalContentColor.current
    val bg = if (primary) MaterialTheme.colorScheme.primary else ink.copy(alpha = 0.08f)
    val fg = if (primary) MaterialTheme.colorScheme.onPrimary else ink.copy(alpha = 0.85f)
    Box(
        modifier = modifier
            .height(40.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.4f))
            .springPress().clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (enabled) fg else fg.copy(alpha = 0.45f))
    }
}

@Composable
private fun CustomBackgroundCard(
    settings: MonetPreferences,
    error: String?,
    onPickImage: () -> Unit,
    onPickVideo: () -> Unit,
) {
    LyricsCardGroup("自定义背景") {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LyricsPillButton(
                label = if (settings.backgroundKind == "image" && settings.backgroundUri.isNotEmpty()) "更换背景图片" else "选择背景图片",
                primary = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onPickImage,
            )
            LyricsPillButton(
                label = if (settings.backgroundKind == "video" && settings.backgroundUri.isNotEmpty()) "更换背景视频" else "选择背景视频",
                primary = false,
                enabled = true,
                modifier = Modifier.weight(1f),
                onClick = onPickVideo,
            )
        }
        if (settings.backgroundUri.isNotEmpty()) {
            LyricsDivider()
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (settings.backgroundKind == "video") "当前：视频背景" else "当前：图片背景",
                    fontSize = 12.sp,
                    color = LocalContentColor.current.copy(alpha = 0.62f),
                    modifier = Modifier.weight(1f),
                )
                LyricsPillButton(
                    label = "清除背景",
                    primary = false,
                    enabled = true,
                    onClick = { settings.clearBackground() },
                )
            }
        }
        error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                modifier = Modifier.padding(bottom = 6.dp))
        }
    }
}
