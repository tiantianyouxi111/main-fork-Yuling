package top.izuna.yuling

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.view.Choreographer
import android.view.View
import kotlin.math.min
import kotlin.random.Random

/**
 * 莫奈歌词页底部的氛围：底边一层很淡的上扬光，加上从频谱那条线上方慢慢升起来的圆形浮尘。
 * 浮尘最高只到屏幕 48% 高度（歌词区中部那条线以下），飘到那儿正好淡完散掉；配色取光丝浮光。
 */
internal class LyricDustLayer(context: Context) : View(context) {
    private class Mote {
        var base = 0f
        var x = 0f
        var y = 0f
        var life = 0f
        var span = 1f
        var rise = 0f
        var sway = 0f
        var phase = 0f
        var radius = 1f
        var gain = 1f
        var tint = 0
    }

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val motes = Array(48) { Mote() }
    private val random = Random(System.nanoTime())
    private var colors = silkPaletteArgb(3)
    private var dark = true
    private var drifting = false
    private var running = false
    private var seeded = false
    private var lastNanos = 0L
    private var paletteIndex = -1

    /** 底边那层氛围光，尺寸或配色变了才重建。 */
    private var ambient: Paint? = null
    private var ambientHeight = 0f
    private var ambientKey = -1

    private val tick = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!drifting) { running = false; return }
            val last = lastNanos
            lastNanos = frameTimeNanos
            if (last != 0L) advance(min((frameTimeNanos - last) / 1_000_000_000f, 0.05f))
            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun applyPalette(index: Int, night: Boolean) {
        if (index == paletteIndex && night == dark) return
        paletteIndex = index
        colors = silkPaletteArgb(index)
        dark = night
        ambient = null
        ambientKey = -1
        invalidate()
    }

    fun setDrifting(on: Boolean) {
        if (drifting == on) return
        drifting = on
        if (!on) {
            running = false
            Choreographer.getInstance().removeFrameCallback(tick)
            return
        }
        if (!seeded && width > 0 && height > 0) {
            seedMotes()
            seeded = true
        }
        lastNanos = 0L
        if (!running) {
            running = true
            Choreographer.getInstance().postFrameCallback(tick)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        seeded = false
        ambient = null
        ambientKey = -1
        if (drifting && w > 0 && h > 0) {
            seedMotes()
            seeded = true
        }
    }

    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(tick)
        super.onDetachedFromWindow()
    }

    private fun seedMotes() {
        for (mote in motes) spawn(mote, staggered = true)
    }

    private fun spawn(mote: Mote, staggered: Boolean) {
        val h = height.toFloat()
        val ceiling = h * CEILING
        mote.base = random.nextFloat() * width
        mote.x = mote.base
        // 起点压着底部频谱上方一点点。
        mote.y = h * (0.92f + random.nextFloat() * 0.06f)
        mote.span = 3.6f + random.nextFloat() * 2.8f
        mote.life = if (staggered) random.nextFloat() * mote.span else 0f
        // 速度按“这辈子刚好飘到天花板”算，所以永远升不过那条线。
        val travel = (mote.y - ceiling).coerceAtLeast(10f * density)
        mote.rise = travel / mote.span
        mote.sway = (2.5f + random.nextFloat() * 5.5f) * density
        mote.phase = random.nextFloat() * 6.2832f
        // 统一的干净小圆点，不做长短不一的条。
        mote.radius = (1.0f + random.nextFloat() * 0.55f) * density
        mote.gain = 0.55f + random.nextFloat() * 0.45f
        mote.tint = random.nextInt(4)
    }

    private fun advance(dt: Float) {
        if (width <= 0 || height <= 0) return
        for (mote in motes) {
            mote.life += dt
            if (mote.life >= mote.span) {
                spawn(mote, staggered = false)
                continue
            }
            mote.y -= mote.rise * dt
            mote.phase += dt * 1.15f
            mote.x = mote.base + kotlin.math.sin(mote.phase.toDouble()).toFloat() * mote.sway
        }
    }

    /** 底边一层柔光：往下渐亮，最低一档压得很低，只当氛围不抢频谱。 */
    private fun ambientPaint(): Paint? {
        val h = height.toFloat()
        if (h <= 0f || colors.isEmpty()) return null
        val key = (h.toInt() shl 3) or (colors[0] xor colors[2])
        if (ambient != null && ambientKey == key) return ambient
        val start = h * 0.74f
        val shader = LinearGradient(
            0f, start, 0f, h,
            intArrayOf(
                tint(colors[0], 0f),
                tint(colors[(1).coerceAtMost(colors.size - 1)], if (dark) 0.05f else 0.035f),
                tint(colors[(2).coerceAtMost(colors.size - 1)], if (dark) 0.13f else 0.09f),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader }
        ambient = p
        ambientKey = key
        ambientHeight = start
        return p
    }

    private fun tint(color: Int, alpha: Float): Int =
        Color.argb((alpha.coerceIn(0f, 1f) * 255f).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    override fun onDraw(canvas: Canvas) {
        if (!seeded || colors.isEmpty()) return
        ambientPaint()?.let { canvas.drawRect(0f, ambientHeight, width.toFloat(), height.toFloat(), it) }
        val base = if (dark) 0.92f else 0.66f
        for (mote in motes) {
            val t = (mote.life / mote.span).coerceIn(0f, 1f)
            // 前 18% 淡入，最后 40% 散掉。
            val fade = min(min(t / 0.18f, 1f), (1f - t) / 0.40f).coerceIn(0f, 1f)
            if (fade <= 0.01f) continue
            paint.color = colors[mote.tint % colors.size]
            paint.alpha = (fade * mote.gain * base * 255f).toInt().coerceIn(0, 255)
            canvas.drawCircle(mote.x, mote.y, mote.radius, paint)
        }
    }

    private companion object {
        /** 浮尘最高点：屏幕高度的这个比例，正好停在歌词区中部那条线以下。 */
        const val CEILING = 0.48f
    }
}
