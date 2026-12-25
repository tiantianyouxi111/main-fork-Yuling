package top.izuna.yuling

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.lab.hv.LyricFocusOverlayView
import com.lab.hv.NowPlayingLyricsTickerView
import com.lab.hv.util.AppStrings
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.MonetOptions
import top.izuna.yuling.bridge.MonetTickerLine
import top.izuna.yuling.bridge.NebbiaOptions
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.TransportState
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** How far the reported clock may stray from ordinary playback before it counts as a seek. */
private const val SEEK_DRIFT_MS = 700L

/**
 * Rainbow lyric palette for the Monet style: red, orange, yellow, green, cyan, blue, purple.
 * Every visible character of a line steps to the next colour, so a single line cycles through
 * the whole palette. The cursor is kept per song and carried across song changes with the
 * previous song's visible character count, so the next song continues where it stopped instead
 * of restarting at red. Only the process keeps this state; a fresh launch starts at red.
 */
internal object MonetRainbow {
    val palette: IntArray = intArrayOf(
        0xFFE53935.toInt(),
        0xFFF57C00.toInt(),
        0xFFD9A400.toInt(),
        0xFF2E9E5B.toInt(),
        0xFF0097A7.toInt(),
        0xFF1E7FE0.toInt(),
        0xFF8E44AD.toInt(),
    )
    private val songs = HashMap<String, Int>()
    private var lastKey: String? = null
    private var next = 0

    private fun keyOf(owner: ArtworkOwner): String =
        "${owner.id}|${owner.provider}|${owner.song}|${owner.localFile}"

    /** Base palette index for this song; advances the shared cursor the first time a song is seen. */
    @Synchronized
    fun baseFor(owner: ArtworkOwner?, lineCount: Int, visibleGlyphCount: Int, perChar: Boolean): Int {
        if (owner == null || visibleGlyphCount <= 0) return 0
        val step = if (perChar) visibleGlyphCount else lineCount.coerceAtLeast(1)
        val key = keyOf(owner)
        val seen = songs[key]
        if (seen != null) {
            if (lastKey == key) next = (seen + step) % palette.size
            return seen
        }
        val base = next % palette.size
        if (songs.size >= 512) {
            songs.clear()
            lastKey = null
        }
        songs[key] = base
        lastKey = key
        next = (base + step) % palette.size
        return base
    }

    /** Counts the characters that are actually drawn: same rule as the ticker's glyph colours. */
    fun visibleGlyphCount(text: String): Int {
        var count = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) count++
            i += Character.charCount(cp)
        }
        return count
    }
}

/** Both children share the poster's pixel coordinate system. The ticker owns only the lyric rail. */
internal class MonetPosterView(context: Context, bridge: FoliaBridge) : FrameLayout(context) {
    val poster = MonetView(context, bridge)

    /** 自定义歌词颜色：已唱、未唱各一色，只换歌词行，歌名歌手仍是主题色。 */
    fun applyLyricColor(activeHex: String, pendingHex: String) {
        val active = parseLyricColor(activeHex) ?: 0
        val pending = parseLyricColor(pendingHex) ?: 0
        if (customLyricColor == active && customPendingColor == pending) return
        customLyricColor = active
        customPendingColor = pending
        ticker?.setCustomLyricColor(active, pending)
    }

    /** 画布下面垫了自定义背景时，让 Rust 把纸色清成全透明。 */
    fun paperTransparent(on: Boolean) = poster.paperTransparent(on)

    /** 自定义背景：把 Kotlin 磨好砂的一帧交给原生铺在画布最底下。 */
    fun backdropFrame(width: Int, height: Int, pixels: ByteArray) = poster.backdropFrame(width, height, pixels)

    fun clearBackdrop() = poster.backdropFrame(0, 0, ByteArray(0))
    private val transitionSnapshot = ImageView(context).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        alpha = 0f
        visibility = View.GONE
        isClickable = false
        isFocusable = false
    }
    // Full-stage transparent layer sandwiched between the poster and the lyric ticker. The
    // Monet focus burst lives in the blank right half of the stage, outside the ticker's bounds.
    private val focusOverlay = LyricFocusOverlayView(context).apply {
        visibility = View.INVISIBLE
        setDrawer { canvas -> ticker?.drawFocusOverlay(canvas) }
    }
    private var snapshotBitmap: Bitmap? = null
    private var ticker: NowPlayingLyricsTickerView? = null
    /** 紫金歌词：只有莫奈并且用户开了开关才把字色换成岚紫/谷金。 */
    private var duoToneLyrics = false
    private var customLyricColor = 0
    private var customPendingColor = 0
    /** 底部往上飘的浮尘：莫奈歌词页的选择项，颜色跟光丝浮光走。 */
    private val dust = LyricDustLayer(context)
    private var particleDrift = false
    private var tickerShown = false
    private var rainbowEnabled = false
    private var rainbowPerChar = true
    private var rainbowBase = 0
    private var bounds: List<Float>? = null
    private var owner: ArtworkOwner? = null
    private var style = "monet"
    private var dark = false
    private var active = false
    private var playing = false
    private var position = 0L
    private var clockStampUptime = 0L
    private var rowGeneration = 0L
    private var rowsReady = false
    private var rowsFailed = false
    private var posterStatus = 0
    private var viewport = LyricsViewport()
    // FLIP only the retained rail's presentation. Text is measured once at the final
    // width; Rust springs carry position/velocity through another resize mid-flight.
    private val railMotion = Array(5) { doubleArrayOf(0.0, 0.0) }
    private val railTarget = DoubleArray(5)
    private val railClip = android.graphics.Rect()
    private var railInitialized = false
    // A lyric tap or a progress jump must snap the rail once, never ease it for seconds.
    private var seekSnapPending = false
    private var railAnimating = false
    private var railFrameTime = 0L
    private val railClock get() = android.view.Choreographer.getInstance()
    private val railFrame = object : android.view.Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            // dt 必须夹住：掉一帧、GC 卡一下或切回前台时 now-railFrameTime 可能是几百毫秒，
            // 弹簧用这么大的步长走一步会直接过冲，那块歌词就整体上下弹一下——正是"整块抖"。
            // 上限按 40fps 给，慢一点也比过冲强；下限防 0。
            val dt = if (railFrameTime == 0L) 1.0 / 120.0
                     else ((now - railFrameTime) / 1e9).coerceIn(1.0 / 240.0, 1.0 / 40.0)
            railFrameTime = now
            var moving = false
            for (i in 0..4) moving = MotionKernel.travel(railMotion[i], railTarget[i], dt, 14.0, true) || moving
            railAnimating = moving
            applyRailTransform()
            if (moving) railClock.postFrameCallback(this)
        }
    }

    private fun applyRailTransform() {
        ticker?.apply {
            pivotX = 0f; pivotY = 0f
            // Preserve glyph proportions. The viewport changes independently of font
            // scale; stretching a portrait-height rail into landscape distorts text.
            val fontScale = (railMotion[4][0]/railTarget[4].coerceAtLeast(1.0)).toFloat().coerceAtLeast(.01f)
            // 收尾时 1.0x 常常是 0.99998 这种值。只要不是整 1，View 就会走一遍变换矩阵，整块
            // 字形每帧重新采样——看着就是字在原地抖。足够接近就落回精确的 1 / 0。
            val settledScale = if (Math.abs(fontScale - 1f) < 0.002f) 1f else fontScale
            val tx = (railMotion[0][0]-railTarget[0]).toFloat().let { if (Math.abs(it) < 0.5f) 0f else it }
            val ty = (railMotion[1][0]-railTarget[1]).toFloat().let { if (Math.abs(it) < 0.5f) 0f else it }
            translationX = tx
            translationY = ty
            scaleX = settledScale
            scaleY = settledScale
            railClip.set(0, 0, (railMotion[2][0]/fontScale).roundToInt().coerceAtLeast(1),
                (railMotion[3][0]/fontScale).roundToInt().coerceAtLeast(1))
            clipBounds = if (railAnimating) railClip else null
            if (!railAnimating) {
                translationX=0f; translationY=0f; scaleX=1f; scaleY=1f
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (railInitialized && rowsReady && !railAnimating) {
            railAnimating=true; railFrameTime=0L
            railClock.postFrameCallback(railFrame)
        }
    }

    override fun onDetachedFromWindow() {
        railClock.removeFrameCallback(railFrame)
        railAnimating = false
        super.onDetachedFromWindow()
    }
    var report: (Int) -> Unit = {}

    init {
        AppStrings.init(context)
        addView(poster, LayoutParams(-1, -1))
        addView(transitionSnapshot, LayoutParams(-1, -1))
        // 浮尘压在频谱之上、歌词之下：小粒子不会挡字。
        addView(dust, LayoutParams(-1, -1))
        addView(focusOverlay, LayoutParams(-1, -1))
        poster.onRail = { geometry, lines ->
            if (geometry != null) bounds = geometry
            if (lines != null) replaceRows(lines) else geometry?.let { placeTicker() }
        }
        poster.report = {
            posterStatus = it
            publish()
        }
        poster.onPortraitVerticalTouch = { event ->
            val view = ticker
            if (style == "monet" && !viewport.landscape && rowsReady && view != null && view.visibility == View.VISIBLE) {
                val copy = android.view.MotionEvent.obtain(event)
                copy.offsetLocation(-view.left.toFloat(), -view.top.toFloat())
                val handled = view.onTouchEvent(copy)
                copy.recycle()
                handled
            } else {
                false
            }
        }
    }

    private fun replaceRows(lines: List<MonetTickerLine>) {
        resetTicker()
        if (lines.isEmpty()) return
        rainbowBase = MonetRainbow.baseFor(
            owner,
            lines.size,
            lines.sumOf { MonetRainbow.visibleGlyphCount(it.text) },
            rainbowPerChar,
        )
        val prepareStarted = android.os.SystemClock.uptimeMillis()
        android.util.Log.i("FoliaLyrics", "Preparing ${lines.size} received lyric lines")
        // Keep the original row pools, spring chain and parse executor across songs.
        val view = ticker ?: NowPlayingLyricsTickerView(context).also {
            ticker = it
            it.setFocusOverlayView(focusOverlay)
            it.visibility = View.INVISIBLE
            it.applyDarkMode(dark)
            // Portrait lyric rows are large and close together; keep waiting lines crisp instead
            // of applying the landscape depth blur that made them unreadable.
            it.setLyricsDepthBlurEnabled(viewport.landscape)
            it.setCustomLyricColor(customLyricColor, customPendingColor)
            it.setOnLyricSeekListener { ms -> seekSnapPending = true; poster.seek(ms) }
            it.setOnBlankTapListener { poster.onBackgroundTap() }
            addView(it, LayoutParams(0, 0))
        }
        placeTicker()
        view.setPlaybackState(position, playing && active, true)
        val generation = rowGeneration
        view.setOnLyricsErrorListener {
            if (generation == rowGeneration) {
                view.setOnRowsReadyListener(null)
                rowsReady = false
                rowsFailed = true
                poster.setTickerReady(false)
                publish()
            }
        }
        view.setOnRowsReadyListener {
            if (generation == rowGeneration && !view.isLyricsParsePending && view.hasPreparedRows()) {
                view.setOnRowsReadyListener(null)
                view.setPlaybackState(position, playing && active, true)
                view.prepareForRevealFrame {
                    if (generation == rowGeneration && !rowsFailed) {
                        rowsReady = true
                        android.util.Log.i("FoliaLyrics", "Lyric rows ready in ${android.os.SystemClock.uptimeMillis() - prepareStarted} ms")
                        poster.setTickerReady(true)
                        publish()
                    }
                }
            }
        }
        view.setMonetRainbow(rainbowEnabled, MonetRainbow.palette, rainbowBase, rainbowPerChar)
        view.setMonetLines(lines)
    }

    private fun placeTicker() {
        val view = ticker ?: return
        val rect = bounds ?: return
        if (rect.size != 6) return
        val params = LayoutParams(rect[2].roundToInt().coerceAtLeast(1), rect[3].roundToInt().coerceAtLeast(1))
        params.leftMargin = rect[0].roundToInt()
        params.topMargin = rect[1].roundToInt()
        params.gravity = android.view.Gravity.LEFT or android.view.Gravity.TOP
        // 这份 bounds 是 Rust 每帧测量出来的浮点值，会带着零点几像素的抖动。以前这里按 double
        // 精确比较，只要有一位小数变了就算"动了"：于是每 250 ms 一次的轮询都会重新赋一次
        // layoutParams（整块重排）并重启弹簧动画。动画期间又对整块歌词做非 1.0 的缩放，字形每帧
        // 重新采样，看上去就是文字在原地抖。现在按「整数位置 + 0.5px 字号」判等。
        val lyricPx = Math.round(rect[4] * 2.0) / 2.0
        val targets = doubleArrayOf(params.leftMargin.toDouble(), params.topMargin.toDouble(),
            params.width.toDouble(), params.height.toDouble(), lyricPx)
        var changed = false
        for (i in 0..3) {
            if (Math.abs(targets[i] - railTarget[i]) > 0.001) changed = true
        }
        for (i in 0..3) {
            railTarget[i] = targets[i]
            if (!railInitialized || !rowsReady) { railMotion[i][0] = targets[i]; railMotion[i][1] = 0.0 }
        }
        // 字号绝不进弹簧：以前它是 railMotion[4]，字号一变（哪怕只有 0.5px）整块歌词就会被
        // scale 一次，字形每帧重新采样——低端机上就是"整块文字在原地抖"。字号交给
        // setMonetTextSize 直接重排版，这里只把弹簧的分子分母同时对齐，让 fontScale 恒为 1。
        railTarget[4] = targets[4]
        railMotion[4][0] = targets[4]
        railMotion[4][1] = 0.0
        railInitialized = true
        if (changed) view.layoutParams = params
        if (changed && rowsReady && !railAnimating) {
            railAnimating = true
            railFrameTime = 0L
            railClock.postFrameCallback(railFrame)
        }
        applyRailTransform()
        view.setMonetTextSize(rect[4], rect[5], viewport.landscape)
    }

    fun update(song: ArtworkOwner?, snapshot: PlaybackSnapshot, night: Boolean, style: String, options: MonetOptions, nebbia: NebbiaOptions, visible: Boolean, viewport: LyricsViewport, perCharRainbow: Boolean = true, customBackground: Boolean = false, frameRate: Int = 60, drift: Boolean = false) {
        this.viewport = viewport
        ticker?.setLyricsDepthBlurEnabled(viewport.landscape)
        val changed = owner != song
        val styleChanged = this.style != style
        if (changed) {
            resetTicker()
            owner = song
            bounds = null
            posterStatus = 0
            rainbowBase = 0
        }
        if (styleChanged) {
            val previousStyle = this.style
            if (visible && width > 0 && height > 0) {
                captureStyleTransition(previousStyle)
            }
            this.style = style
            if (style == "monet" && !rowsReady) {
                bounds = null
            }
        }
        if (dark != night) {
            dark = night
            ticker?.applyDarkMode(night)
        }
        val nextRainbow = style == "monet" && options.rainbowLyrics
        if (rainbowEnabled != nextRainbow || rainbowPerChar != perCharRainbow) {
            rainbowEnabled = nextRainbow
            rainbowPerChar = perCharRainbow
            ticker?.setMonetRainbow(rainbowEnabled, MonetRainbow.palette, rainbowBase, rainbowPerChar)
        }
        val nextPlaying = snapshot.state == TransportState.PLAYING && !snapshot.loading
        // The lyric clock keeps interpolating while the output only buffers, so a starved stream
        // no longer freezes the lines between polls.
        val lyricPlaying = snapshot.state == TransportState.PLAYING
        val nextPosition = (snapshot.positionSeconds * 1000).roundToLong()
        // Two consecutive polls are ~250 ms apart, so ordinary playback always moves the clock by
        // about that much: comparing raw deltas treated *every* poll as a seek and re-snapped the
        // rail four times a second, which killed the scroll animator and left the lines stuck.
        // Project the last reading forward by the elapsed wall time instead, and only a real seek
        // (a tap on a line, a jump) breaks that expectation.
        val nowUptime = android.os.SystemClock.uptimeMillis()
        val projected = if (clockStampUptime == 0L) nextPosition else position + (nowUptime - clockStampUptime)
        val jumped = clockStampUptime != 0L && abs(nextPosition - projected) > SEEK_DRIFT_MS
        val snap = seekSnapPending || jumped
        if (snap) seekSnapPending = false
        clockStampUptime = nowUptime
        val clockChanged = position != nextPosition || lyricPlaying != playing || active != visible
        active = visible
        playing = nextPlaying
        position = nextPosition
        publish()
        if (style == "monet" && clockChanged && rowsReady && active) {
            if (snap) ticker?.snapToPosition(position, lyricPlaying)
            else ticker?.setPlaybackState(position, lyricPlaying)
        }
        particleDrift = drift
        placeDust()
        poster.update(song, night, playing, style, options, nebbia, visible, viewport, customBackground, frameRate)
    }

    /** 浮尘只在莫奈歌词页、开关打开、页面可见时出来；暂停就停在半空不往回跳。 */
    private fun placeDust() {
        dust.applyPalette(FoliaApp.from(context).displaySettings.silkPalette, dark)
        val on = style == "monet" && particleDrift && active
        if (dust.visibility != if (on) View.VISIBLE else View.GONE) {
            dust.visibility = if (on) View.VISIBLE else View.GONE
        }
        dust.setDrifting(on && playing)
    }

    private fun publish() {
        val monetMode = style == "monet"
        val shown = monetMode && rowsReady && posterStatus == 1 && active
        ticker?.let { view ->
            if (tickerShown != shown) {
                tickerShown = shown
                view.animate().cancel()
                if (shown) {
                    view.setTickerEnabled(true)
                    view.setPlaybackState(position, playing, true)
                    view.alpha = 0f
                    view.visibility = View.VISIBLE
                    view.animate()
                        .alpha(1f)
                        .setDuration(180L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
                        .start()
                } else {
                    view.setTickerEnabled(false)
                    if (view.visibility == View.VISIBLE && active) {
                        view.animate()
                            .alpha(0f)
                            .setDuration(140L)
                            .setInterpolator(android.view.animation.AccelerateInterpolator(1.2f))
                            .withEndAction {
                                if (!tickerShown) view.visibility = View.INVISIBLE
                            }
                            .start()
                    } else {
                        view.alpha = 0f
                        view.visibility = View.INVISIBLE
                    }
                }
            }
        }
        val overlayVisible = shown
        val overlayTarget = if (overlayVisible) View.VISIBLE else View.INVISIBLE
        if (focusOverlay.visibility != overlayTarget) {
            focusOverlay.visibility = overlayTarget
            focusOverlay.invalidate()
        }
        report(when {
            !monetMode -> posterStatus
            posterStatus == 1 && rowsFailed -> 5
            posterStatus == 1 && !rowsReady -> 0
            else -> posterStatus
        })
    }

    private fun resetTicker() {
        rowGeneration++
        rowsReady = false
        rowsFailed = false
        tickerShown = false
        clockStampUptime = 0L
        focusOverlay.visibility = View.INVISIBLE
        focusOverlay.invalidate()
        poster.setTickerReady(false)
        ticker?.let { view ->
            view.animate().cancel()
            view.setOnRowsReadyListener(null)
            view.setOnLyricsErrorListener(null)
            view.setTickerEnabled(false)
            view.cancelPendingLyricsWork()
            view.alpha = 0f
            view.visibility = View.INVISIBLE
        }
    }

    fun retryLyrics() {
        resetTicker()
        posterStatus = 0
        publish()
        poster.retryLyrics()
    }

    private fun captureStyleTransition(outgoingStyle: String) {
        val snapW = (width / 2).coerceAtLeast(1)
        val snapH = (height / 2).coerceAtLeast(1)
        val bmp = try {
            poster.getBitmap(snapW, snapH)
        } catch (_: Exception) {
            null
        } ?: return
        if (outgoingStyle == "monet") {
            ticker?.takeIf { it.visibility == View.VISIBLE && it.alpha > 0.01f && it.width > 0 && it.height > 0 }?.let { view ->
                val canvas = Canvas(bmp)
                canvas.save()
                canvas.scale(snapW.toFloat() / width.toFloat(), snapH.toFloat() / height.toFloat())
                canvas.translate(view.left.toFloat() + view.translationX, view.top.toFloat() + view.translationY)
                view.draw(canvas)
                canvas.restore()
            }
        }
        transitionSnapshot.animate().cancel()
        val old = snapshotBitmap
        snapshotBitmap = bmp
        transitionSnapshot.setImageBitmap(bmp)
        old?.takeIf { !it.isRecycled }?.recycle()
        transitionSnapshot.bringToFront()
        transitionSnapshot.alpha = 1f
        transitionSnapshot.scaleX = 1f
        transitionSnapshot.scaleY = 1f
        transitionSnapshot.visibility = View.VISIBLE
        transitionSnapshot.animate()
            .alpha(0f)
            .scaleX(1.03f)
            .scaleY(1.03f)
            .setStartDelay(48L)
            .setDuration(360L)
            .setInterpolator(PathInterpolator(0.22f, 1f, 0.36f, 1f))
            .withEndAction {
                transitionSnapshot.visibility = View.GONE
                transitionSnapshot.setImageDrawable(null)
                snapshotBitmap?.takeIf { !it.isRecycled }?.recycle()
                snapshotBitmap = null
            }
            .start()
    }

    fun release() {
        transitionSnapshot.animate().cancel()
        transitionSnapshot.setImageDrawable(null)
        snapshotBitmap?.takeIf { !it.isRecycled }?.recycle()
        snapshotBitmap = null
        railClock.removeFrameCallback(railFrame)
        railAnimating = false
        resetTicker()
        ticker?.let(::removeView)
        ticker = null
        poster.release()
    }
}
