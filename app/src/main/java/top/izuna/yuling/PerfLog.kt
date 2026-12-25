// Settings -> Diagnostics: an on-device frame pacing log (per-second fps, jank share, worst frame).
package top.izuna.yuling

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Choreographer
import android.view.Display
import java.util.Locale

/** Context.getDisplay() 是 API 30 才有的；minSdk 26 的老机型改走 DisplayManager。 */
private fun displayRefreshRate(context: Context): Float {
    val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display
    } else {
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    }
    return display?.refreshRate ?: 0f
}

internal object PerfLog {
    private val lock = Any()
    private val ticker = Choreographer.FrameCallback { frameTimeNanos -> onFrame(frameTimeNanos) }

    private var running = false
    private var targetNs = 16_666_667L
    private var lastNs = 0L
    private var startedAt = 0L

    private var frames = 0L
    private var janks = 0L
    private var worstNs = 0L

    private var secondStart = 0L
    private var secondFrames = 0
    private var secondJanks = 0
    private var secondWorstNs = 0L

    private var lastFps = 0f
    private var lastJank = 0f
    private var lastWorstMs = 0f

    fun isRunning(): Boolean = synchronized(lock) { running }

    fun toggle(context: Context): Boolean {
        if (isRunning()) {
            stop()
            return false
        }
        start(context)
        return true
    }

    fun start(context: Context) {
        val rate = displayRefreshRate(context).takeIf { it > 1f } ?: 60f
        synchronized(lock) {
            if (running) return
            targetNs = (1_000_000_000f / rate).toLong().coerceAtLeast(4_000_000L)
            running = true
            lastNs = 0L
            frames = 0L
            janks = 0L
            worstNs = 0L
            secondFrames = 0
            secondJanks = 0
            secondWorstNs = 0L
            lastFps = 0f
            lastJank = 0f
            lastWorstMs = 0f
            startedAt = System.nanoTime()
            secondStart = startedAt
        }
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    fun stop() {
        synchronized(lock) { running = false }
        runCatching { Choreographer.getInstance().removeFrameCallback(ticker) }
    }

    private fun onFrame(frameTimeNanos: Long) {
        var again = false
        synchronized(lock) {
            if (!running) return
            if (lastNs != 0L) {
                val delta = (frameTimeNanos - lastNs).coerceAtLeast(0L)
                frames += 1
                secondFrames += 1
                if (delta > targetNs * 1.35) {
                    janks += 1
                    secondJanks += 1
                }
                if (delta > worstNs) worstNs = delta
                if (delta > secondWorstNs) secondWorstNs = delta
            }
            lastNs = frameTimeNanos
            val now = System.nanoTime()
            if (now - secondStart >= 1_000_000_000L) {
                val span = (now - secondStart) / 1e9f
                lastFps = secondFrames / span.coerceAtLeast(0.001f)
                lastJank = if (secondFrames > 0) secondJanks * 100f / secondFrames else 0f
                lastWorstMs = secondWorstNs / 1e6f
                secondFrames = 0
                secondJanks = 0
                secondWorstNs = 0L
                secondStart = now
            }
            again = running
        }
        if (again) Choreographer.getInstance().postFrameCallback(ticker)
    }

    /** Live one-second window, formatted for the settings row. */
    fun live(): String = synchronized(lock) {
        if (!running) return ""
        String.format(Locale.US, "当前 %.1f 帧 · 掉帧 %.1f%% · 最长 %.0f ms", lastFps, lastJank, lastWorstMs)
    }

    private fun targetFps(): Float = 1_000_000_000f / targetNs

    fun summary(context: Context): String {
        val body = synchronized(lock) {
            val seconds = (System.nanoTime() - startedAt) / 1e9f
            val total = frames.coerceAtLeast(1L)
            String.format(
                Locale.US,
                "目标 %.0f 帧（%.0f Hz）\n记录 %.1f 秒 / %d 帧\n平均 %.1f 帧 · 掉帧 %.2f%% · 最长 %.0f ms",
                targetFps(), targetFps(), seconds, frames,
                frames / seconds.coerceAtLeast(0.001f), janks * 100f / total, worstNs / 1e6f,
            )
        }
        val rate = displayRefreshRate(context)
        return buildString {
            append("folia-xinxin v").append(BuildConfig.VERSION_NAME).append(" · 性能日志\n")
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            append(" · Android ").append(Build.VERSION.RELEASE)
            if (rate > 1f) append(String.format(Locale.US, " · 屏幕 %.0f Hz", rate))
            append('\n').append(body)
        }
    }

    fun share(context: Context) {
        val text = summary(context)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "folia-xinxin性能日志 v${BuildConfig.VERSION_NAME}")
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "分享性能日志").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
