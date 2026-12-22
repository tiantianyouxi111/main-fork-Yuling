package top.izuna.yuling

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.MonetTickerLine
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.TransportState
import java.io.ByteArrayInputStream
import java.io.IOException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** 「烟花」的可调项，键名对应花火（Hanabi）自己的 tuning。 */
internal data class HanabiOptions(
    // 默认值与花火自己的 DEFAULT_HANABI_TUNING 对齐，改一个就会和原版走形。
    val blockOpacity: Float = 1f,
    val spark: Float = 1f,
    val ornament: Float = 1f,
    val textMotion: Float = 1f,
    val riseSpeed: Float = 1f,
    val spin: Float = 1f,
    val glow: Float = 1f,
    val bloom: Float = 0.8f,
    val chorus: Float = 1.3f,
    val sky: Float = 0.85f,
    val collage: Float = 1f,
    val launches: Boolean = true,
    val overlayFrame: Boolean = true,
    val textOnly: Boolean = false,
    val renderScale: Float = 1f,
)

/**
 * 花火的 WebView 宿主：歌词、时钟、参数都从这里推下去，页面只认 `HanabiHost.apply`。
 * 渲染在页面里的 Pixi 运行时完成，每帧不跨 JNI。
 */
@SuppressLint("SetJavaScriptEnabled")
internal class HanabiLyricsView(context: Context, private val bridge: FoliaBridge) : FrameLayout(context) {

    var onStatus: (Int) -> Unit = {}
    var onFailure: (String) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var audioJob: Job? = null
    @Volatile private var playerPlaying = false
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val web = WebView(context)
    private var pageReady = false
    private var released = false
    private var pendingSong: String? = null
    private var lastOptions: HanabiOptions? = null
    private var lastActive: Boolean? = null
    private var lastClockPayload: String? = null
    private var songOwner: ArtworkOwner? = null
    private var songJob: Job? = null
    private var lastClockAt = 0L
    private var lastStatus = -1
    private var clockStampUptime = 0L
    private var clockPosition = 0L
    // 上一次「播放器真的上报了新位置」的时刻：位置只在引擎快照里变，隔 250ms 才更新一次。
    // 用「已知位置 + 距上次更新过了多久」补正，才是 unbiased 的真实位置；
    // 旧写法 max(raw, projected) 只许前进、从不回退，暂停时多推的那一截会被永久保留，
    // 越听越靠前，每次恢复都要跳一下 —— 就是那个「卡一下」。
    private var clockRaw = -1L
    private var clockRawAt = 0L
    private var clockSent = -1L
    private var pingAttempts = 0
    private var renderedOnce = false
    private var lastFailure: String? = null

    private val nativeBridge = HanabiJsBridge(
        status = { code ->
            if (!released && code != lastStatus) {
                if (code == 1) renderedOnce = true
                lastStatus = code
                onStatus(code)
            }
        },
        failure = { message ->
            if (!released) {
                lastFailure = message
                onFailure(message)
                if (lastStatus != 3) { lastStatus = 3; onStatus(3) }
            }
        },
        pageReady = {
            if (!released && !pageReady) {
                pageReady = true
                pendingSong?.let(::push)
                lastOptions?.let { push(optionsJson(it)) }
                lastActive?.let { push(if (it) ACTIVE_ON else ACTIVE_OFF) }
                lastClockPayload?.let(::push)
            }
        },
    )

    init {
        setBackgroundColor(Color.TRANSPARENT)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? = assetResponse(request)

            override fun onPageFinished(view: WebView, url: String?) {
                pingAttempts = 0
                pingPage()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (released) return true
                pageReady = false
                renderedOnce = false
                runCatching { view.loadUrl(PAGE_URL) }
                return true
            }
        }
        web.addJavascriptInterface(nativeBridge, "HanabiNative")
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        web.loadUrl(PAGE_URL)
        main.postDelayed({
            if (!released && !pageReady) {
                onFailure("页面未就绪")
                if (lastStatus != 3) { lastStatus = 3; onStatus(3) }
            }
        }, PAGE_READY_TIMEOUT_MS)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == oldw && h == oldh) return
        // 旋转/分屏：WebView 的 GL 画布会按新尺寸重建，缓冲清空后不会自己再画。
        // 暂停状态下帧循环按「同一毫秒不重画」直接跳过，就成了整块黑屏，必须主动补一帧。
        web.post { if (!released && pageReady) push(RESIZE) }
    }

    private fun pingPage() {
        if (released || pageReady) return
        if (pingAttempts++ > 80) return
        web.evaluateJavascript("window.HanabiHost&&window.HanabiHost.ping?window.HanabiHost.ping():0", null)
        main.postDelayed({ pingPage() }, 120)
    }

    private fun assetResponse(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url ?: return null
        if (!url.host.equals(ASSET_HOST, ignoreCase = true)) return null
        val path = url.path.orEmpty().trimStart('/')
        if (path.isEmpty() || path.contains("..")) return null
        return try {
            val bytes = context.assets.open("hanabi/$path").use { it.readBytes() }
            WebResourceResponse(mimeOf(path), "UTF-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes))
        } catch (error: IOException) {
            WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream(ByteArray(0)))
        }
    }

    private fun mimeOf(path: String): String = when {
        path.endsWith(".html") -> "text/html"
        path.endsWith(".mjs") || path.endsWith(".js") -> "text/javascript"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".css") -> "text/css"
        else -> "application/octet-stream"
    }

    private fun push(payload: String) {
        if (released || !pageReady) return
        web.evaluateJavascript("window.HanabiHost&&window.HanabiHost.apply(${JSONObject.quote(payload)})", null)
    }

    fun update(owner: ArtworkOwner?, snapshot: PlaybackSnapshot, options: HanabiOptions, active: Boolean) {
        if (released) return
        if (owner != songOwner) {
            val previous = songOwner
            songOwner = owner
            songJob?.cancel()
            pendingSong = null
            clockStampUptime = 0L; clockRaw = -1L; clockRawAt = 0L; clockSent = -1L
            if (previous != null && owner != null && renderedOnce && pageReady) push(HOLD)
            if (owner == null) onStatus(2) else loadLines(owner, snapshot)
        }
        if (options != lastOptions) {
            lastOptions = options
            if (pageReady) push(optionsJson(options))
        }
        if (active != lastActive) {
            lastActive = active
            if (pageReady) push(if (active) ACTIVE_ON else ACTIVE_OFF)
            if (active) {
                lastClockAt = 0L
                if (pageReady) push(RESIZE)
            }
            if (active) startAudio() else stopAudio()
        }
        val playingNow = snapshot.state == TransportState.PLAYING
        // 播放/暂停切换必须立刻推：等下一次快照（最多 250ms）画面会先跑掉一段再冻住，
        // 恢复时又要多冻一截才动起来 —— 用户看到的「卡一下」就是这个。
        if (playingNow != playerPlaying) {
            playerPlaying = playingNow
            lastClockAt = 0L
        }
        if (active) pushClock(snapshot)
    }

    /**
     * 音频电平：Rust 侧 FFT 每 50ms 取一帧（5 段 + 总功率），推给 WebView 让律动吃真实频谱。
     * 取帧走 Dispatchers.Default，别占主线程；切歌/暂停时自行停掉。
     */
    private fun startAudio() {
        if (audioJob != null) return
        audioJob = scope.launch {
            var wasPlaying = false
            while (true) {
                // 暂停时不取频谱：FFT + 跨 JNI 每秒 20 次全是白费，画面也冻着。
                if (!pageReady) { delay(200); continue }
                if (!playerPlaying) {
                    if (wasPlaying) {
                        wasPlaying = false
                        if (pageReady) push(SILENT_AUDIO)
                    }
                    delay(200)
                    continue
                }
                wasPlaying = true
                val payload = runCatching {
                    withContext(Dispatchers.Default) { audioPayload() }
                }.getOrNull()
                if (payload != null && pageReady) push(payload)
                delay(AUDIO_PUSH_MS)
            }
        }
    }

    private fun stopAudio() {
        audioJob?.cancel()
        audioJob = null
    }

    private fun audioPayload(): String {
        val levels = bridge.audioLevels()
        return JSONObject().apply {
            put("k", "audio")
            put("power", (levels.power / 255.0).coerceIn(0.0, 1.0))
            put("bass", (levels.bass / 255.0).coerceIn(0.0, 1.0))
            put("lowMid", (levels.lowMid / 255.0).coerceIn(0.0, 1.0))
            put("mid", (levels.mid / 255.0).coerceIn(0.0, 1.0))
            put("vocal", (levels.vocal / 255.0).coerceIn(0.0, 1.0))
            put("treble", (levels.treble / 255.0).coerceIn(0.0, 1.0))
            put("has", levels.hasSpectrum)
        }.toString()
    }

    private fun pushClock(snapshot: PlaybackSnapshot) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastClockAt < CLOCK_PUSH_MS) return
        lastClockAt = now
        val raw = (snapshot.positionSeconds * 1000.0).takeIf { it.isFinite() }?.roundToLong() ?: 0L
        val playing = snapshot.state == TransportState.PLAYING
        if (raw != clockRaw) {
            clockRaw = raw
            clockRawAt = now
        }
        // 位置每 250ms 才刷新一次，这里补上「距上次刷新过了多久」，得到当前真实位置。
        val age = if (playing && clockRawAt != 0L) (now - clockRawAt).coerceIn(0L, 260L) else 0L
        val position = (raw + age).coerceAtLeast(0L)
        // 真正的跳转（拖动进度条、切段）才让画面硬切，普通抖动交给页面自己的平滑时钟吸收。
        val seek = clockSent >= 0 && abs(position - clockSent) > SEEK_DRIFT_MS
        clockStampUptime = now
        clockPosition = position
        clockSent = position
        val payload = JSONObject().apply {
            put("k", "clock")
            put("pos", position)
            put("playing", playing)
            if (seek) put("seek", true)
        }.toString()
        lastClockPayload = payload
        push(payload)
    }

    private fun optionsJson(options: HanabiOptions): String = JSONObject().apply {
        put("k", "opt")
        put("tuning", JSONObject().apply {
            put("blockOpacity", options.blockOpacity.toDouble())
            put("sparkAmount", options.spark.toDouble())
            put("ornamentAmount", options.ornament.toDouble())
            put("textMotion", options.textMotion.toDouble())
            put("riseSpeed", options.riseSpeed.toDouble())
            put("spin", options.spin.toDouble())
            put("glow", options.glow.toDouble())
            put("bloom", options.bloom.toDouble())
            put("chorusBloom", options.chorus.toDouble())
            put("sky", options.sky.toDouble())
            put("collage", options.collage.toDouble())
            put("launches", options.launches)
            put("overlayFrame", options.overlayFrame)
            put("textOnly", options.textOnly)
        })
    }.toString()

    private fun loadLines(owner: ArtworkOwner, snapshot: PlaybackSnapshot) {
        if (!renderedOnce) onStatus(0)
        songJob = scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { if (owner.song.isNotBlank()) bridge.selectMonet(owner.id, owner.provider, owner.song) }
            }
            var lines: List<MonetTickerLine> = emptyList()
            for (delayMs in POLL_DELAYS) {
                val ready = withContext(Dispatchers.IO) {
                    val id = runCatching { bridge.currentLyricsTrackId() }.getOrNull()
                    if (id == null || id != owner.id) null
                    else runCatching { bridge.currentLyricsLines() }.getOrDefault(emptyList())
                }
                if (!ready.isNullOrEmpty()) { lines = ready; break }
                delay(delayMs)
            }
            if (released || songOwner != owner) return@launch
            publishSong(owner, freshSnapshot(snapshot, owner), lines)
            if (lines.isNotEmpty()) return@launch
            // 慢网取词可能拖十几秒：先让「暂无歌词」出来，随后一直盯着，取到了补上，
            // 别让一整首歌空着 —— 那就是用户眼里的「漏歌词」。
            var late = 0L
            var kicks = 0
            while (!released && songOwner == owner && late < LATE_WAIT_MS) {
                delay(LATE_POLL_MS)
                late += LATE_POLL_MS
                if (kicks < 2 && owner.song.isNotBlank() && late >= LATE_KICK_MS * (kicks + 1)) {
                    kicks += 1
                    withContext(Dispatchers.IO) {
                        runCatching { bridge.retryMonetLyrics(owner.id, owner.provider, owner.song) }
                    }
                }
                val ready = withContext(Dispatchers.IO) {
                    val id = runCatching { bridge.currentLyricsTrackId() }.getOrNull()
                    if (id != owner.id) emptyList()
                    else runCatching { bridge.currentLyricsLines() }.getOrDefault(emptyList())
                }
                if (ready.isNotEmpty() && !released && songOwner == owner) {
                    publishSong(owner, freshSnapshot(snapshot, owner), ready)
                    return@launch
                }
            }
        }
    }

    private suspend fun freshSnapshot(fallback: PlaybackSnapshot, owner: ArtworkOwner): PlaybackSnapshot =
        withContext(Dispatchers.IO) { runCatching { bridge.status() }.getOrNull() }
            ?.takeIf { it.trackId == owner.id }
            ?: fallback

    private fun publishSong(owner: ArtworkOwner, snapshot: PlaybackSnapshot, lines: List<MonetTickerLine>) {
        val pos = (snapshot.positionSeconds * 1000.0).takeIf { it.isFinite() }?.roundToLong() ?: 0L
        val key = "${owner.id}|${owner.provider}|${owner.song}"
        val payload = songJson(key, snapshot, lines, pos.coerceAtLeast(0L))
        pendingSong = payload
        push(payload)
        if (lines.isEmpty()) onStatus(2)
    }

    private fun songJson(
        key: String,
        snapshot: PlaybackSnapshot,
        lines: List<MonetTickerLine>,
        positionMs: Long,
    ): String {
        val payload = JSONArray()
        for (line in lines) {
            if (line.text.isBlank()) continue
            val words = wordsOf(line)
            if (words.length() == 0) continue
            payload.put(JSONObject().apply {
                put("t", line.startMs.coerceAtLeast(0L))
                // 行尾取解析器给的时长：只用「最后一个词结束」，没有词级时间的长句会被压扁、唱不完。
                put("e", max(line.startMs + 20L, max(line.endMs, line.lineEndMs)))
                put("s", line.text)
                line.translation?.takeIf { it.isNotBlank() }?.let { put("tr", it) }
                put("w", words)
            })
        }
        val duration = snapshot.durationSeconds
        return JSONObject().apply {
            put("k", "song")
            put("key", key)
            put("title", snapshot.title)
            put("artist", snapshot.artist)
            put("dur", if (duration.isFinite() && duration > 0) (duration * 1000).roundToLong() else 0L)
            put("pos", positionMs)
            put("lines", payload)
        }.toString()
    }

    private fun wordsOf(line: MonetTickerLine): JSONArray {
        val out = JSONArray()
        val codePoints = line.text.codePoints().toArray()
        if (codePoints.isEmpty()) return out
        val startMs = line.startMs
        val endMs = max(startMs + 300L, max(line.endMs, line.lineEndMs))
        val spans = ArrayList<TimedWord>()
        var cursor = 0
        for (index in line.wordTimes.indices) {
            val raw = line.wordEnds.getOrNull(index) ?: continue
            // 快歌 / 词级时间戳重复时 wordEnds 会出现「不递增」甚至越界，
            // 老逻辑直接 continue → 整词字符被吞掉，看起来就是「字没写完」。
            val wordEnd = max(raw, cursor + 1).coerceAtMost(codePoints.size)
            if (wordEnd <= cursor) continue
            val word = String(codePoints, cursor, wordEnd - cursor)
            cursor = wordEnd
            if (word.isBlank()) continue
            val wordStart = line.wordTimes[index].coerceIn(startMs, endMs)
            val next = line.wordTimes.getOrNull(index + 1) ?: endMs
            spans += TimedWord(word, wordStart, next.coerceIn(wordStart, endMs))
        }
        // 兜底：词级时间只覆盖了前半句时，把剩下的字符补成一个词，避免整句尾巴消失。
        if (cursor < codePoints.size) {
            val tail = String(codePoints, cursor, codePoints.size - cursor)
            val tailStart = (spans.lastOrNull()?.b ?: startMs).coerceIn(startMs, endMs)
            spans += TimedWord(tail, tailStart, endMs)
        }
        if (spans.isEmpty()) {
            val step = ((endMs - startMs) / codePoints.size).coerceAtLeast(1L)
            var at = startMs
            for (point in codePoints) {
                spans += TimedWord(String(Character.toChars(point)), at, at + step)
                at += step
            }
        }
        for (span in LyricTiming.normalize(spans, startMs, endMs)) {
            out.put(JSONObject().apply {
                put("s", span.text)
                put("a", span.a)
                put("b", span.b)
            })
        }
        return out
    }

    /** 页面离开舞台：停掉电平和时钟推送，舞台本身留着（挂进池里），下次进来直接接着用。 */
    fun detachStage() {
        if (released) return
        stopAudio()
        lastActive = false
        lastClockAt = 0L
        // 下一首不许沿用上一场的曲目身份：进来时会重新取词（有缓存，几乎瞬时）。
        songOwner = null
        songJob?.cancel()
        pendingSong = null
        if (pageReady) push(ACTIVE_OFF)
    }

    /**
     * 舞台是从池里搬回来的：状态变化早就在上一次发生过了，去重会让新宿主一直停在「准备中」，
     * 所以这里主动把上一次的真实状态回放一次（post 到下一轮，别在组合期写状态）。
     */
    fun replayStage() {
        if (released || lastStatus < 0) return
        val code = lastStatus
        val message = lastFailure
        main.post {
            if (released) return@post
            if (code == 3 && message != null) onFailure(message) else onStatus(code)
        }
    }

    fun release() {
        if (released) return
        released = true
        songJob?.cancel()
        scope.cancel()
        main.removeCallbacksAndMessages(null)
        (web.parent as? FrameLayout)?.removeView(web)
        runCatching {
            web.stopLoading()
            web.loadUrl("about:blank")
            web.clearHistory()
            web.removeJavascriptInterface("HanabiNative")
            web.destroy()
        }
    }

    private companion object {
        /** 快轮询结束后继续等词的总时长 / 间隔 / 催词节点。 */
        const val LATE_WAIT_MS = 45_000L
        const val LATE_POLL_MS = 1_200L
        const val LATE_KICK_MS = 3_000L
        val HOLD = "{\"k\":\"hold\"}"
        const val ACTIVE_ON = "{\"k\":\"active\",\"on\":true}"
        const val ACTIVE_OFF = "{\"k\":\"active\",\"on\":false}"
        // 旋转 / 分屏后画布被重建：让页面按新尺寸重排并立刻补一帧，暂停时也要补。
        const val RESIZE = "{\"k\":\"resize\"}"
        const val PAGE_READY_TIMEOUT_MS = 12_000L
        const val ASSET_HOST = "hanabi.local"
        const val PAGE_URL = "https://hanabi.local/hanabi-host.html"
        const val CLOCK_PUSH_MS = 120L
        /** 音频电平推送间隔：30Hz。20Hz 时一拍最短要 50ms 才被看见，快歌的鼓点会被抹平。 */
        const val AUDIO_PUSH_MS = 33L
        const val SILENT_AUDIO = "{\"k\":\"audio\",\"has\":false}"
        const val SEEK_DRIFT_MS = 700L
        const val SEEK_BACK_MS = 600L
        val POLL_DELAYS = longArrayOf(
            90L, 90L, 110L, 130L, 150L, 180L, 200L, 240L, 280L, 320L, 380L, 450L, 520L, 620L, 750L,
            900L, 1000L, 1200L, 1400L,
        )
    }
}

/** 页面回调走公开的顶层类，WebView 的 @JavascriptInterface 才认。 */
class HanabiJsBridge(
    private val status: (Int) -> Unit,
    private val failure: (String) -> Unit,
    private val pageReady: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onStatus(code: Int) {
        main.post { status(code) }
    }

    @JavascriptInterface
    fun onError(message: String?) {
        main.post { failure(message.orEmpty().take(200)) }
    }

    @JavascriptInterface
    fun onPing(ready: String) {
        if (ready == "true") main.post { pageReady() }
    }
}

@Composable
internal fun HanabiLyrics(
    bridge: FoliaBridge,
    playback: PlaybackSnapshot,
    options: HanabiOptions,
    active: Boolean,
    modifier: Modifier = Modifier,
    onStatus: (Int) -> Unit = {},
    onFailure: (String) -> Unit = {},
) {
    val owner = remember(playback.trackId, playback.provider, playback.onlineId, playback.path) { playback.artSource()?.owner }
    var lease by remember { mutableStateOf<LyricStagePool.StageLease?>(null) }
    AndroidView(
        factory = { context ->
            // 池里已有的就是这个键的那块舞台：搬过来接着用，不再重建 WebView。
            val held = LyricStagePool.obtain(context, LyricStagePool.HANABI) {
                HanabiLyricsView(context, bridge)
            }
            val view = held.view as HanabiLyricsView
            lease = held
            view.onStatus = onStatus
            view.onFailure = onFailure
            // 复用回来的舞台已经画好了，把上一次的真实状态补报一次（post 到下一轮，不写组合期状态）。
            view.replayStage()
            view
        },
        modifier = modifier,
        onRelease = { view ->
            val held = lease
            lease = null
            if (held != null) {
                LyricStagePool.release(held) {
                    view.onStatus = {}
                    view.onFailure = {}
                    view.detachStage()
                }
            }
        },
        update = { created ->
            val held = lease
            if (held != null && LyricStagePool.isCurrent(held)) {
                created.update(owner, playback, options, active)
            }
        },
    )
}
