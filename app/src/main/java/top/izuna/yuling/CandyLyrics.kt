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
import androidx.compose.runtime.LaunchedEffect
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

/** 「糖果派对」的可调项，键名与糖果引擎的 Zilux2 设置一一对应。 */
internal data class CandyOptions(
    val flightSpeed: Float = 0.8f,
    val depth: Float = 1f,
    val spring: Float = 1f,
    val beat: Float = 1f,
    val transparent: Boolean = false,
    val renderScale: Float = 1f,
)

/**
 * 糖果飞行的 WebView 宿主。歌词与时钟都由这里推下去，引擎自己按 rAF 插值，
 * 所以每帧不需要跨 JNI；页面只认 [CandyHost.apply] 一个入口。
 */
@SuppressLint("SetJavaScriptEnabled")
internal class CandyLyricsView(context: Context, private val bridge: FoliaBridge) : FrameLayout(context) {

    var onStatus: (Int) -> Unit = {}
    var onFailure: (String) -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var audioJob: Job? = null
    @Volatile private var playerPlaying = false
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val web: WebView = WebView(context)
    private var pageReady = false
    private var released = false
    private var pendingSong: String? = null
    private var lastOptions: CandyOptions? = null
    private var lastActive: Boolean? = null
    private var songOwner: ArtworkOwner? = null
    private var songJob: Job? = null
    private var lastClockAt = 0L
    private var lastStatus = -1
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
    private var expectingLyrics = false
    /**
     * 页面上是不是还挂着能画的歌。舞台被挂回池里时 WebView 不会自己清场，
     * 靠这个标记在「确实回到无曲目」时补一次清场，而不是在每次离场时都清 ——
     * 离场就清会让页面报无词，把状态打成 2，回来后遮罩撤不掉。
     */
    private var pageHasSong = false


    /** 页面把状态与错误回抛给 Compose，界面文案仍由原生的那套提示负责。 */
    private val nativeBridge = CandyJsBridge(
        status = { code ->
            if (!released) {
                // 注意只置 renderedOnce：expectingLyrics 属于「这首词的拉取」，
                // 只能在 loadLines 自己结束时清。页面报就绪不代表词到了。
                if (code == 1) renderedOnce = true
                // 还在等这一首的词时，页面自己报的「无词」不算数，不然切歌会闪一下「暂无歌词」。
                val ignored = code == 2 && expectingLyrics
                if (!ignored && code != lastStatus) {
                    lastStatus = code
                    onStatus(code)
                }
            }
        },
        failure = { message ->
            if (!released) {
                lastFailure = message
                onFailure(message)
                if (lastStatus != 3) { lastStatus = 3; onStatus(3) }
            }
        },
        scriptError = { message ->
            // window.onerror / unhandledrejection 会把任何一次零星脚本异常送进来。
            // 画面只要已经出过帧，引擎就是好的：这种错误只留痕，不能把整个舞台判失败，
            // 否则一次偶发异常就永久黑屏，用户只能退出重进。
            if (!released) {
                lastFailure = message
                if (!renderedOnce) {
                    onFailure(message)
                    if (lastStatus != 3) { lastStatus = 3; onStatus(3) }
                }
            }
        },
        pageReady = {
            if (!released && !pageReady) {
                pageReady = true
                pendingSong?.let(::push)
                lastOptions?.let { push(optionsJson(it)) }
                lastActive?.let { push(if (it) ACTIVE_ON else ACTIVE_OFF) }
                // 不重放上一次的 clock：时钟是易失状态，几分钟前的旧位置会被页面当成「现在」，
                // 先闪一下再等下一次推送纠正。歌曲本身已经带了 pos，够用了。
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
                // 系统回收了渲染进程：整个页面等于没了，重新载入并重新握手，别留一块死画面。
                if (released) return true
                pageReady = false
                renderedOnce = false
                runCatching { view.loadUrl(PAGE_URL) }
                return true
            }
        }
        web.addJavascriptInterface(nativeBridge, "CandyNative")
        addView(web, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        web.loadUrl(PAGE_URL)
        // 页面迟迟不握手（WebView 坏了、资源没读到）也要给个结论，不能一直转圈。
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
        web.evaluateJavascript("window.CandyHost&&window.CandyHost.ping?window.CandyHost.ping():0", null)
        main.postDelayed({ pingPage() }, 120)
    }

    private fun assetResponse(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url ?: return null
        if (!url.host.equals(ASSET_HOST, ignoreCase = true)) return null
        val path = url.path.orEmpty().trimStart('/')
        if (path.isEmpty() || path.contains("..")) return null
        return try {
            val bytes = context.assets.open("candy/$path").use { it.readBytes() }
            WebResourceResponse(
                mimeOf(path), "UTF-8", 200, "OK",
                mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(bytes),
            )
        } catch (error: IOException) {
            WebResourceResponse(
                "text/plain", "UTF-8", 404, "Not Found",
                emptyMap(), ByteArrayInputStream(ByteArray(0)),
            )
        }
    }

    private fun mimeOf(path: String): String = when {
        path.endsWith(".html") -> "text/html"
        path.endsWith(".mjs") || path.endsWith(".js") -> "text/javascript"
        path.endsWith(".json") -> "application/json"
        path.endsWith(".css") -> "text/css"
        path.endsWith(".bin") || path.endsWith(".gz") -> "application/octet-stream"
        else -> "application/octet-stream"
    }

    private fun push(payload: String) {
        if (released || !pageReady) return
        val quoted = JSONObject.quote(payload)
        web.evaluateJavascript("window.CandyHost&&window.CandyHost.apply($quoted)", null)
    }

    fun update(owner: ArtworkOwner?, snapshot: PlaybackSnapshot, options: CandyOptions, active: Boolean) {
        if (released) return
        // 第二个条件：舞台离场时 songOwner 被置空，但页面上的歌还在。此时再进「无曲目」
        // 状态，owner 与 songOwner 都是 null，光比相等不会进场，上一首的词就一直挂着。
        if (owner != songOwner || (owner == null && pageHasSong)) {
            val previous = songOwner
            songOwner = owner
            songJob?.cancel()
            expectingLyrics = false
            pendingSong = null
            clockRaw = -1L; clockRawAt = 0L; clockSent = -1L
            // 先冻住上一帧：新歌词没到之前不空窗、也不让旧歌继续往前走。
            if (previous != null && owner != null && renderedOnce && pageReady) push(HOLD)
            if (owner == null) {
                // 这里必须同步 lastStatus：页面自己也会报状态，去重是按 lastStatus 比的，
                // 不漏记的话「无封面歌 → 有封面歌」会一直卡在「暂无歌词」，因为新页面报的 1 被当成重复挡掉。
                lastStatus = 2
                onStatus(2)
                if (pageHasSong) {
                    clearSong()
                    pageHasSong = false
                } else pendingSong = null
            } else loadLines(owner, snapshot)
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

    /** 明确让引擎清场：没歌的时候上一首的最后一帧会一直贴着屏幕。 */
    private fun clearSong() {
        pendingSong = null
        push(JSONObject().apply {
            put("k", "song")
            put("key", "none")
            put("title", "")
            put("artist", "")
            put("dur", 0L)
            put("pos", 0L)
            put("lines", JSONArray())
        }.toString())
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
        // 上限必须盖过一整轮快照（250ms）：原来卡在 200ms，每轮最后 50ms 位置就停住不再长，
        // 页面算出来永远是「画面超前 50ms」，整首歌系统性偏慢半拍。
        val age = if (playing && clockRawAt != 0L) (now - clockRawAt).coerceIn(0L, 260L) else 0L
        val position = (raw + age).coerceAtLeast(0L)
        // 真正的跳转（拖动进度条、切段）才让画面硬切，普通抖动交给页面自己的平滑时钟吸收。
        val seek = clockSent >= 0 && abs(position - clockSent) > SEEK_DRIFT_MS
        clockSent = position
        val payload = JSONObject().apply {
            put("k", "clock")
            put("pos", position)
            put("playing", playing)
            if (seek) put("seek", true)
        }.toString()
        push(payload)
    }

    private fun optionsJson(options: CandyOptions): String = JSONObject().apply {
        put("k", "opt")
        put("flightSpeed", options.flightSpeed.toDouble())
        put("depth", options.depth.toDouble())
        put("spring", options.spring.toDouble())
        put("beat", options.beat.toDouble())
        put("transparent", options.transparent)
        put("scale", options.renderScale.toDouble())
    }.toString()

    /**
     * 词级时间来自当前曲目的歌词，而歌词是异步落的：先请一次，再按 [POLL_DELAYS] 轮询。
     * 轮询只认「歌词确实属于这首曲子」（曲目 id 对上），否则切歌瞬间会读到上一首的词。
     */
    private fun loadLines(owner: ArtworkOwner, snapshot: PlaybackSnapshot) {
        val key = cacheKey(owner)
        synchronized(LYRIC_CACHE) { LYRIC_CACHE[key] }?.let { lines ->
            publishSong(owner, snapshot, lines)
            return
        }
        if (!renderedOnce) onStatus(0)
        expectingLyrics = true
        songJob = scope.launch {
            withContext(Dispatchers.IO) {
                runCatching { if (owner.song.isNotBlank()) bridge.selectMonet(owner.id, owner.provider, owner.song) }
            }
            var lines: List<MonetTickerLine> = emptyList()
            var cleared = false
            var waited = 0L
            for (delayMs in POLL_DELAYS) {
                val ready = withContext(Dispatchers.IO) {
                    val id = runCatching { bridge.currentLyricsTrackId() }.getOrNull()
                    // id 对不上 = 歌词还停在上一首，读它是错的
                    if (id == null || id != owner.id) null
                    else runCatching { bridge.currentLyricsLines() }.getOrDefault(emptyList())
                }
                if (!ready.isNullOrEmpty()) { lines = ready; break }
                delay(delayMs)
                waited += delayMs
                // 屏幕上已经有画面时，别让上一首的最后一帧僵太久：先淡出成空场，词到了一样会补上。
                if (!cleared && renderedOnce && waited >= SOFT_WAIT_MS) {
                    cleared = true
                    if (!released && songOwner == owner) publishSong(owner, freshSnapshot(snapshot, owner), emptyList(), silent = true)
                }
                if (!renderedOnce && waited >= COLD_WAIT_MS) break
            }
            if (released || songOwner != owner) return@launch
            expectingLyrics = false
            if (lines.isNotEmpty()) {
                synchronized(LYRIC_CACHE) { LYRIC_CACHE[key] = lines }
                publishSong(owner, freshSnapshot(snapshot, owner), lines)
                return@launch
            }
            if (cleared) {
                // 等了这么久还是没有词，才明确告诉界面「暂无歌词」，避免切歌时闪一下。
                onStatus(2)
            } else {
                publishSong(owner, freshSnapshot(snapshot, owner), emptyList())
            }
            // 慢网取词能拖十几秒。这里不放弃：每 1.2 秒再看一眼，
            // 中途催两次重取，取到了就把词补上 —— 否则整首歌就一直空着，看着就是「漏歌词」。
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
                val late_ = withContext(Dispatchers.IO) {
                    val id = runCatching { bridge.currentLyricsTrackId() }.getOrNull()
                    if (id != owner.id) emptyList()
                    else runCatching { bridge.currentLyricsLines() }.getOrDefault(emptyList())
                }
                if (late_.isNotEmpty() && !released && songOwner == owner) {
                    synchronized(LYRIC_CACHE) { LYRIC_CACHE[key] = late_ }
                    publishSong(owner, freshSnapshot(snapshot, owner), late_)
                    return@launch
                }
            }
        }
    }

    /** 拉词可能要几秒，出画时按此刻的真实播放位置锚定，别用切歌那一瞬间的旧位置。 */
    private suspend fun freshSnapshot(fallback: PlaybackSnapshot, owner: ArtworkOwner): PlaybackSnapshot =
        withContext(Dispatchers.IO) { runCatching { bridge.status() }.getOrNull() }
            ?.takeIf { it.trackId == owner.id }
            ?: fallback

    private fun cacheKey(owner: ArtworkOwner) = "${songKey(owner)}|${owner.localFile}"

    private fun songKey(owner: ArtworkOwner) = "${owner.id}|${owner.provider}|${owner.song}"

    private fun publishSong(
        owner: ArtworkOwner,
        snapshot: PlaybackSnapshot,
        lines: List<MonetTickerLine>,
        silent: Boolean = false,
    ) {
        val pos = (snapshot.positionSeconds * 1000.0).takeIf { it.isFinite() }?.roundToLong() ?: 0L
        val key = songKey(owner)
        val payload = songJson(owner, snapshot, lines, pos.coerceAtLeast(0L))
        if (payload == null) {
            pendingSong = null
            pageHasSong = false
            // 明确让引擎清场，别让上一首的词继续挂在屏幕上。
            push(JSONObject().apply {
                put("k", "song")
                put("key", key)
                put("title", snapshot.title)
                put("artist", snapshot.artist)
                put("dur", 0L)
                put("pos", pos)
                put("lines", JSONArray())
            }.toString())
            if (!silent) onStatus(2)
            return
        }
        pendingSong = payload
        pageHasSong = true
        push(payload)
        // 宿主侧自己把状态拉回正常：不能指望页面回调 —— 页面在整个生命周期里
        // 只在第一次出帧时报过 1，之后靠 setSong 补报；只要那一条没送到，
        // 「无可用歌词」的遮罩就会盖住已经在画的糖果。这里兜一道底。
        if (lastStatus != 1) {
            lastStatus = 1
            onStatus(1)
        }
    }

    private data class Word(val text: String, val a: Long, val b: Long)

    private fun songJson(
        owner: ArtworkOwner,
        snapshot: PlaybackSnapshot,
        lines: List<MonetTickerLine>,
        positionMs: Long,
    ): String? {
        val payload = JSONArray()
        // 先剔掉空行：间奏的空行如果还留在 nextStart 里，上一句的行尾会被截到空行的位置，
        // 最后几个字刚到点、行就结束 —— 用户看到的就是「字没演完画面就走了」。
        val valid = lines.filter { it.text.isNotBlank() }
        for ((lineIndex, line) in valid.withIndex()) {
            val nextStart = valid.getOrNull(lineIndex + 1)?.startMs ?: Long.MAX_VALUE
            val lineEnd = lineEndOf(line, nextStart)
            val words = wordsOf(line, lineEnd)
            if (words.isEmpty()) continue
            // 一句一行、词交给引擎：拆句 / 入场 / 镜头全归引擎编排，宿主不再自己拆。
            // 曾经在这里按估算宽度拆句，结果引擎在句子中间就换镜头，后半句的字还没入场画面就走了 ——
            // 那就是用户说的「漏字」。文字一律用整句原文，words 只负责时间（引擎对不上就按均分兜底）。
            // 起点用第一个词的起点、行尾用 lineEnd，和 wordsOf 同一套口径，词不会跨进下一句。
            // 但不能直接拿词起点当行起点：词级时间戳整体偏晚（第三方歌词常见）时，这一行会被推后
            // 上千毫秒才入场，看着就是「前奏唱完了词还没出来」。取两者更早的那个。
            payload.put(JSONObject().apply {
                put("t", minOf(line.startMs, words.first().a).coerceAtLeast(0L))
                put("e", lineEnd)
                put("s", line.text.trim())
                line.translation?.takeIf { it.isNotBlank() }?.let { put("tr", it) }
                put("w", JSONArray().apply {
                    for (word in words) {
                        put(JSONObject().apply {
                            put("s", word.text)
                            put("a", word.a.coerceAtLeast(0L))
                            put("b", max(word.a + 1L, word.b))
                        })
                    }
                })
            })
        }
        if (payload.length() == 0) return null
        val duration = snapshot.durationSeconds
        return JSONObject().apply {
            put("k", "song")
            put("key", songKey(owner))
            put("title", snapshot.title)
            put("artist", snapshot.artist)
            put("dur", if (duration.isFinite() && duration > 0) (duration * 1000).roundToLong() else 0L)
            put("pos", positionMs)
            put("lines", payload)
        }.toString()
    }

    /**
     * 一句的行尾，只此一份口径：
     * 自然长度是「最后一个词唱完」或 lineEndMs，但绝不越过下一句的起点 —— 否则这一句的词会跨进下一句。
     * 同起点的两句（nextStart == startMs）也不能退回「不限长」，那样词会飞到很远。
     */
    private fun lineEndOf(line: MonetTickerLine, nextStart: Long): Long {
        val natural = max(line.startMs + 300L, max(line.endMs, line.lineEndMs))
        val capped = if (nextStart > line.startMs) minOf(natural, nextStart - 1L) else natural
        return capped.coerceAtLeast(line.startMs + 20L)
    }

    /**
     * 逐词时间来自歌词；没有词级时间就按字数均分，保证逐字飞入不丢。
     * 最后统一交给 [LyricTiming.normalize]：起点单调、终点不越行尾 —— 快歌不会把后半句推到下一句。
     */
    private fun wordsOf(line: MonetTickerLine, lineEnd: Long): List<Word> {
        val codePoints = line.text.codePoints().toArray()
        if (codePoints.isEmpty()) return emptyList()
        val startMs = line.startMs
        val endMs = lineEnd
        val spans = ArrayList<TimedWord>()
        var cursor = 0
        for (index in line.wordTimes.indices) {
            val raw = line.wordEnds.getOrNull(index) ?: continue
            // 快歌 / 词级时间戳重复时 wordEnds 会不递增甚至越界，老逻辑直接跳过 → 整词字符丢失。
            val wordEnd = max(raw, cursor + 1).coerceAtMost(codePoints.size)
            if (wordEnd <= cursor) continue
            val word = String(codePoints, cursor, wordEnd - cursor)
            cursor = wordEnd
            val wordStart = line.wordTimes[index].coerceIn(startMs, endMs)
            val next = line.wordTimes.getOrNull(index + 1) ?: endMs
            // 空白本身必须留下：宿主靠 wordBeforeSpace 还原英文词间距。
            // 以前这里直接 continue，把空格词扔掉，于是 "Way Back Home" 变成 "WayBackHome"。
            if (word.isBlank()) {
                spans += TimedWord(" ", wordStart, next.coerceIn(wordStart, endMs))
                continue
            }
            spans += TimedWord(word, wordStart, next.coerceIn(wordStart, endMs))
        }
        // 兜底：词级时间只覆盖前半句时，把剩余字符补成一个词（起点接在已有时刻后面）。
        if (cursor < codePoints.size) {
            val tail = String(codePoints, cursor, codePoints.size - cursor)
            val tailStart = (spans.lastOrNull()?.b ?: startMs).coerceIn(startMs, endMs)
            spans += TimedWord(tail, tailStart, endMs)
        }
        if (spans.isEmpty()) {
            // 完全没有词级时间：按字数均分，绝不超出行尾。
            val step = ((endMs - startMs) / codePoints.size).coerceAtLeast(1L)
            var at = startMs
            for (point in codePoints) {
                spans += TimedWord(String(Character.toChars(point)), at, at + step)
                at += step
            }
        }
        return LyricTiming.normalize(spans, startMs, endMs).map { Word(it.text, it.a, it.b) }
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
        expectingLyrics = false
        // 这里不再立刻清场：离场时清场会让页面报「无词」，把状态打成 2，
        // 而页面在整个生命周期里只报过那一次 1，回来后遮罩就永远撤不掉。
        // 页面上的歌留着，由 update() 在「确实回到无曲目」时再清（pageHasSong 负责记账）。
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
            web.removeJavascriptInterface("CandyNative")
            web.destroy()
        }
    }

    private companion object {
        val HOLD = "{\"k\":\"hold\"}"
        const val ACTIVE_ON = "{\"k\":\"active\",\"on\":true}"
        const val ACTIVE_OFF = "{\"k\":\"active\",\"on\":false}"
        // 旋转 / 分屏后画布被重建：让页面按新尺寸重排并立刻补一帧，暂停时也要补。
        const val RESIZE = "{\"k\":\"resize\"}"
        const val PAGE_READY_TIMEOUT_MS = 10_000L
        const val ASSET_HOST = "candy.local"
        const val PAGE_URL = "https://candy.local/candy-host.html"
        const val CLOCK_PUSH_MS = 120L
        /** 音频电平推送间隔：30Hz。20Hz 时一拍最短要 50ms 才被看见，快歌的鼓点会被抹平。 */
        const val AUDIO_PUSH_MS = 33L
        const val SILENT_AUDIO = "{\"k\":\"audio\",\"has\":false}"
        const val SEEK_DRIFT_MS = 700L
        // 后退跳转要认，但不能把抓帧抖动当跳转：600ms 以内一律当作时延。
        const val SEEK_BACK_MS = 600L
        const val SOFT_WAIT_MS = 1_600L
        const val COLD_WAIT_MS = 4_500L
        /** 快轮询结束后继续等词的总时长 / 间隔 / 催词节点。 */
        const val LATE_WAIT_MS = 45_000L
        const val LATE_POLL_MS = 1_200L
        const val LATE_KICK_MS = 3_000L
        val LYRIC_CACHE = object : LinkedHashMap<String, List<MonetTickerLine>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MonetTickerLine>>?) = size > 10
        }
        val POLL_DELAYS = longArrayOf(
            90L, 90L, 110L, 130L, 150L, 180L, 200L, 240L, 280L, 320L, 380L, 450L, 520L, 620L, 750L,
            900L, 1000L, 1200L, 1400L,
        )
    }
}

@Composable
internal fun CandyLyrics(
    bridge: FoliaBridge,
    playback: PlaybackSnapshot,
    options: CandyOptions,
    active: Boolean,
    modifier: Modifier = Modifier,
    onStatus: (Int) -> Unit = {},
    onFailure: (String) -> Unit = {},
) {
    var view by remember { mutableStateOf<CandyLyricsView?>(null) }
    var lease by remember { mutableStateOf<LyricStagePool.StageLease?>(null) }
    AndroidView(
        factory = { context ->
            // 池里已有的就是这个键的那块舞台：搬过来接着用，不再重建 WebView。
            val held = LyricStagePool.obtain(context, LyricStagePool.CANDY) {
                CandyLyricsView(context, bridge)
            }
            val created = held.view as CandyLyricsView
            lease = held
            created.onStatus = onStatus
            created.onFailure = onFailure
            view = created
            created
        },
        modifier = modifier,
        onRelease = { created ->
            val held = lease
            lease = null
            if (held != null) {
                LyricStagePool.release(held) {
                    created.onStatus = {}
                    created.onFailure = {}
                    created.detachStage()
                }
            }
            if (view === created) view = null
        },
        update = { created ->
            // 舞台已经被后来的宿主搬走时，旧页面不再推送状态（否则会把新宿主推成黑屏）。
            val held = lease
            if (held != null && LyricStagePool.isCurrent(held)) {
                created.onStatus = onStatus
                created.onFailure = onFailure
                created.update(playback.artSource()?.owner, playback, options, active)
            }
        },
    )
    DisposableEffect(Unit) {
        // 舞台不在这里销毁：退出只挂回池里，下一次进来接着用。
        onDispose { view = null }
    }
    LaunchedEffect(view) {
        // 复用回来的舞台已经画好了，把上一次的真实状态补报一次。
        view?.replayStage()
    }
}


/**
 * WebView 的 JS 桥。必须是 public 顶层类 + public 方法：注入对象的类不可见时，
 * WebView 用反射调用 @JavascriptInterface 会拿不到访问权限。回调统一回主线程。
 */
class CandyJsBridge(
    private val status: (Int) -> Unit,
    private val failure: (String) -> Unit,
    private val scriptError: (String) -> Unit,
    private val pageReady: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onStatus(code: Int) {
        main.post { status(code) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        main.post { scriptError(message.take(200)) }
    }

    @JavascriptInterface
    fun onPing(state: String) {
        main.post { pageReady() }
    }
}
