package top.izuna.yuling.motion

import android.os.Build
import android.view.HapticFeedbackConstants

/*
 * 以下三个控件按「夏夏的AI灵感 · 动效源码库」（MIT）的原版画布坐标重写：
 *  - JellySwitch        第 26 期 02 果冻弹跳开关（564 × 276 原坐标）
 *  - LiquidProgressBar  第 27 期 01 液态玻璃管进度条（840 × 128 原坐标）
 *  - StreamRing         第 30 期 02 流光圆环（环 r=241 / 盘 r=292 原坐标）
 * 绘制数值、渐变停靠点、缓动与弹簧参数均取自原 effect.js。
 */

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.LinearEasing
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private const val TAU = (Math.PI * 2).toFloat()
private const val HALF_PI = (Math.PI / 2).toFloat()

private fun clamp01(x: Float) = if (x < 0f) 0f else if (x > 1f) 1f else x

private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    val d = if (abs(e1 - e0) < 1e-9f) 1e-9f else e1 - e0
    val u = clamp01((x - e0) / d)
    return u * u * (3f - 2f * u)
}

/** 原片同源解析弹簧：1 - e^(-ζωt)(cos(ωd·t) + ζω/ωd·sin(ωd·t)) */
private fun springEval(dt: Float, stiffness: Float = 310f, damping: Float = 15.5f): Float {
    if (dt <= 0f) return 0f
    val w0 = sqrt(stiffness)
    val zeta = damping / (2f * sqrt(stiffness))
    if (zeta >= 1f) {
        val env = exp(-w0 * dt)
        return 1f - env * (1f + w0 * dt)
    }
    val wd = w0 * sqrt(1f - zeta * zeta)
    val env = exp(-zeta * w0 * dt)
    return 1f - env * (cos(wd * dt) + (zeta * w0 / wd) * sin(wd * dt))
}

private fun hash1(n: Float): Float {
    val s = sin(n * 127.1f + 311.7f) * 43758.5453f
    return s - floor(s)
}

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

/** 带精确停靠点的线性渐变（原片 addColorStop 的等价写法） */
private fun lin(stops: List<Pair<Float, Color>>, start: Offset, end: Offset): Brush =
    Brush.linearGradient(*stops.toTypedArray(), start = start, end = end)

private fun mixColor(c1: Color, c2: Color, t: Float) = Color(
    red = mix(c1.red, c2.red, t),
    green = mix(c1.green, c2.green, t),
    blue = mix(c1.blue, c2.blue, t),
    alpha = mix(c1.alpha, c2.alpha, t),
)

/* ============================ 26 期 02 · 果冻弹跳开关 ============================ */

private const val JELLY_TW = 564f
private const val JELLY_TH = 276f
private const val JELLY_TR = 138f
private const val JELLY_BLOB_R = 98f
private const val JELLY_FLIGHT = 0.095f

/**
 * 果冻弹跳开关，落在 Material 开关的尺寸（52 × 26dp）。
 * 交互与无障碍语义不变：toggleable + Role.Switch + onCheckedChange。
 */
@Composable
fun JellySwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val pos = remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    val vel = remember { mutableFloatStateOf(0f) }
    val hit = remember { mutableFloatStateOf(-1f) }
    val interaction = remember { MutableInteractionSource() }

    LaunchedEffect(checked) {
        val start = pos.floatValue
        val target = if (checked) 1f else 0f
        if (abs(start - target) < 0.001f) {
            pos.floatValue = target
            vel.floatValue = 0f
            hit.floatValue = -1f
            return@LaunchedEffect
        }
        val dir = if (target > start) 1f else -1f
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - begin) / 1_000_000_000f
            val e = springEval(dt)
            val eNext = springEval(dt + 0.014f)
            pos.floatValue = start + (target - start) * e
            vel.floatValue = (eNext - e) / 0.014f * dir
            hit.floatValue = if (dt >= JELLY_FLIGHT) dt - JELLY_FLIGHT else -1f
            if (dt > 0.9f) {
                pos.floatValue = target
                vel.floatValue = 0f
                hit.floatValue = -1f
                break
            }
        }
    }

    Canvas(
        modifier = modifier
            .size(52.dp, 26.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { onCheckedChange?.invoke(it) },
                interactionSource = interaction,
                indication = null,
            ),
    ) {
        val p = pos.floatValue
        val v = vel.floatValue
        val hitDt = hit.floatValue
        val k = size.width / JELLY_TW

        val speedStretch = min(0.36f, abs(v) * 0.068f)
        var sx = 1f + speedStretch
        var sy = 1f / (1f + speedStretch * 0.78f)
        var bubbleLag = -v.coerceIn(-26f, 26f) * 4.5f

        if (hitDt >= 0f) {
            val ramp = smoothstep(0f, 0.032f, hitDt)
            val jig = exp(-hitDt * 6.5f) * cos(hitDt * 30f) * ramp
            sx -= 0.28f * jig
            sy += 0.28f * jig
            bubbleLag += 20f * jig * (if (v >= 0f) 1f else -1f)
        }

        val colT = smoothstep(0.18f, 0.92f, clamp01(p))
        val base = Color(
            red = lerp(255f, 32f, colT) / 255f,
            green = lerp(88f, 214f, colT) / 255f,
            blue = lerp(132f, 156f, colT) / 255f,
        )
        val deep = Color(
            red = lerp(214f, 14f, colT) / 255f,
            green = lerp(42f, 158f, colT) / 255f,
            blue = lerp(88f, 114f, colT) / 255f,
        )
        val hi = Color(
            red = lerp(255f, 165f, colT) / 255f,
            green = lerp(195f, 255f, colT) / 255f,
            blue = lerp(212f, 232f, colT) / 255f,
        )

        translate(size.width / 2f, size.height / 2f) {
            scale(k, k, pivot = Offset.Zero) {
                drawJellyTray(base, hi)
                val bx = lerp(-JELLY_TW / 2f + 138f, JELLY_TW / 2f - 144f, p.coerceIn(-0.02f, 1.02f))
                translate(bx, 0f) { drawJellyBlob(base, deep, hi, sx, sy, bubbleLag) }
            }
        }
    }
}

private fun DrawScope.drawJellyTray(base: Color, hi: Color) {
    val halfW = JELLY_TW / 2f
    val halfH = JELLY_TH / 2f
    // 原片 46px 高斯投影，DrawScope 无模糊，用三层递减透明度近似。
    for (i in 0..2) {
        val grow = 6f * (i + 1)
        drawRoundRect(
            color = Color.Black.copy(alpha = 0.05f),
            topLeft = Offset(-halfW - grow, -halfH - grow + 22f),
            size = Size(JELLY_TW + grow * 2, JELLY_TH + grow * 2),
            cornerRadius = CornerRadius(JELLY_TR + grow),
        )
    }
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(Color.White.copy(alpha = 0.92f), hi.copy(alpha = 0.45f)),
            start = Offset(0f, -halfH),
            end = Offset(0f, halfH),
        ),
        topLeft = Offset(-halfW, -halfH),
        size = Size(JELLY_TW, JELLY_TH),
        cornerRadius = CornerRadius(JELLY_TR),
    )
    drawRoundRect(
        brush = Brush.linearGradient(
            colors = listOf(base.copy(alpha = 0.16f), Color.White.copy(alpha = 0.55f)),
            start = Offset(0f, -halfH),
            end = Offset(0f, halfH),
        ),
        topLeft = Offset(-halfW + 12f, -halfH + 12f),
        size = Size(JELLY_TW - 24f, JELLY_TH - 24f),
        cornerRadius = CornerRadius(JELLY_TR - 12f),
    )
    drawRoundRect(
        color = Color.White.copy(alpha = 0.9f),
        topLeft = Offset(-halfW + 12f, -halfH + 12f),
        size = Size(JELLY_TW - 24f, JELLY_TH - 24f),
        cornerRadius = CornerRadius(JELLY_TR - 12f),
        style = Stroke(width = 3f),
    )
}

private fun DrawScope.drawJellyBlob(
    base: Color,
    deep: Color,
    hi: Color,
    sx: Float,
    sy: Float,
    bubbleLag: Float,
) {
    val r = JELLY_BLOB_R
    val n = 64

    // 投影（近似原 34px 阴影）
    for (g in 0..2) {
        val grow = 7f * (g + 1)
        val shadow = Path()
        for (j in 0..n) {
            val a = (j.toFloat() / n) * TAU
            val px = cos(a) * (r * sx + grow)
            val py = sin(a) * (r * sy + grow) + 16f
            if (j == 0) shadow.moveTo(px, py) else shadow.lineTo(px, py)
        }
        shadow.close()
        drawPath(shadow, base.copy(alpha = 0.05f))
    }

    val path = Path()
    for (i in 0..n) {
        val a = (i.toFloat() / n) * TAU
        val px = cos(a) * r * sx
        val py = sin(a) * r * sy
        if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
    }
    path.close()
    drawPath(
        path = path,
        brush = Brush.radialGradient(
            colors = listOf(
                hi.copy(alpha = 0.96f),
                base.copy(alpha = 0.92f),
                deep.copy(alpha = 0.94f),
                hi.copy(alpha = 0.82f),
            ),
            center = Offset(-28f * sx, -34f * sy),
            radius = r * 1.25f,
        ),
    )

    val bubbles = floatArrayOf(
        -34f, -18f, 10f,
        24f, 26f, 13f,
        -12f, 36f, 7f,
        38f, -14f, 8f,
        -42f, 18f, 6f,
        6f, -32f, 5f,
    )
    var i = 0
    while (i < bubbles.size) {
        val idx = (i / 3).toFloat()
        val ox = bubbles[i] * sx + bubbleLag * (0.7f + 0.1f * idx)
        val oy = bubbles[i + 1] * sy
        val br = bubbles[i + 2]
        drawCircle(Color.White.copy(alpha = 0.42f), br, Offset(ox, oy))
        drawCircle(Color.White.copy(alpha = 0.88f), br * 0.32f, Offset(ox - br * 0.3f, oy - br * 0.3f))
        i += 3
    }

    withTransform({ scale(sx, sy, pivot = Offset.Zero) }) {
        drawOval(
            brush = Brush.linearGradient(
                colors = listOf(Color.White.copy(alpha = 0.92f), Color.White.copy(alpha = 0.06f)),
                start = Offset(0f, -68f),
                end = Offset(0f, -24f),
            ),
            topLeft = Offset(-70f, -65f),
            size = Size(88f, 38f),
        )
        drawOval(
            color = Color.White.copy(alpha = 0.34f),
            topLeft = Offset(12f, 43f),
            size = Size(52f, 18f),
        )
    }
}

/* ======================== 26 期 04 · 液态玻璃开关 ======================== */
/*
 * 原版 drawSw_glass 的 mini 分支：580 × 264 的玻璃胶囊（圆角 132），
 * 内部一颗 248 × 216 的玻璃球（圆角 108），球随数值在 24 边距内滑动；
 * 拨动时按速度横向拉长、纵向压扁，松手回弹。轨道是青→白→品红的斜向渐变，
 * 球体是径向渐变（白 92% → 青 42% → 品类 34% → 白 75%）加青蓝辉光。
 */
private const val GLASS_TW = 580f
private const val GLASS_TH = 264f

@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val pos = remember { mutableFloatStateOf(if (checked) 1f else 0f) }
    val vel = remember { mutableFloatStateOf(0f) }
    val interaction = remember { MutableInteractionSource() }

    LaunchedEffect(checked) {
        val start = pos.floatValue
        val target = if (checked) 1f else 0f
        if (abs(start - target) < 0.001f) {
            pos.floatValue = target
            vel.floatValue = 0f
            return@LaunchedEffect
        }
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - begin) / 1_000_000_000f
            val e = springEval(dt, 320f, 22f)
            val eNext = springEval(dt + 0.016f, 320f, 22f)
            pos.floatValue = start + (target - start) * e
            vel.floatValue = abs(eNext - e) / 0.016f
            if (dt > 1.0f) {
                pos.floatValue = target
                vel.floatValue = 0f
                break
            }
        }
    }

    Canvas(
        modifier = modifier
            .size(52.dp, 24.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { onCheckedChange?.invoke(it) },
                interactionSource = interaction,
                indication = null,
            ),
    ) {
        val k = size.width / GLASS_TW
        val on = clamp01(pos.floatValue)
        val speed = vel.floatValue
        translate(size.width / 2f, size.height / 2f) {
            scale(k, k, pivot = Offset.Zero) {
                val tw = GLASS_TW
                val th = GLASS_TH
                val tr = th / 2f
                // 速度拉长：横向最多 +68，纵向最多 −26（原版 68 / 26）
                val dropW = 248f + min(68f, speed * 95f)
                val dropH = 216f - min(26f, speed * 32f)
                val dropCx = lerp(-tw / 2f + 24f + dropW / 2f, tw / 2f - 24f - dropW / 2f, pos.floatValue.coerceIn(-0.03f, 1.03f))
                val top = -th / 2f

                // ---- 轨道：冷色玻璃。青 → 近白 → 淡紫，越开色越实 ----
                drawRoundRect(
                    brush = Brush.linearGradient(
                        listOf(
                            Color(0xFF7FE6FF).copy(alpha = 0.34f + 0.26f * on),
                            Color.White.copy(alpha = 0.16f + 0.12f * on),
                            Color(0xFFB98CFF).copy(alpha = 0.26f + 0.20f * on),
                        ),
                        start = Offset(-tw / 2f, top),
                        end = Offset(tw / 2f, -top),
                    ),
                    topLeft = Offset(-tw / 2f, top),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(tr),
                )
                // 轨道底部压深一点，做出玻璃的厚度
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.62f to Color.Transparent,
                        1f to Color(0xFF1E5C86).copy(alpha = 0.16f),
                    ),
                    topLeft = Offset(-tw / 2f, top),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(tr),
                )
                // 外圈冷光
                for (i in 1..2) {
                    val g = 4f * i
                    drawRoundRect(
                        color = Color(0xFF7FE6FF).copy(alpha = 0.10f / i),
                        topLeft = Offset(-tw / 2f - g, top - g),
                        size = Size(tw + g * 2f, th + g * 2f),
                        cornerRadius = CornerRadius(tr + g),
                        style = Stroke(3f),
                    )
                }
                // 描边：外侧淡暗线定边界，内侧白线做玻璃壁
                drawRoundRect(
                    color = Color.Black.copy(alpha = 0.05f),
                    topLeft = Offset(-tw / 2f, top),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(tr),
                    style = Stroke(3.4f),
                )
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.62f),
                    topLeft = Offset(-tw / 2f + 3.4f, top + 3.4f),
                    size = Size(tw - 6.8f, th - 6.8f),
                    cornerRadius = CornerRadius(tr - 3.4f),
                    style = Stroke(3f),
                )
                // 轨道顶部的一道窄高光
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = 0.55f),
                        1f to Color.Transparent,
                    ),
                    topLeft = Offset(-tw / 2f + tr * 0.9f, top + 6f),
                    size = Size(tw - tr * 1.8f, th * 0.34f),
                    cornerRadius = CornerRadius(th * 0.17f),
                )

                // ---- 玻璃球 ----
                // 外辉光
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x4D6EF0FF), Color(0x1A6EF0FF), Color.Transparent),
                        center = Offset(dropCx, 0f),
                        radius = dropW * 0.78f,
                    ),
                    radius = dropW * 0.78f,
                    center = Offset(dropCx, 0f),
                )
                val knobRect = Offset(dropCx - dropW / 2f, -dropH / 2f)
                val knobSize = Size(dropW, dropH)
                val knobR = CornerRadius(dropH / 2f)
                // 球体：冷白高光 → 冰蓝 → 边缘略深（模拟球体边缘的密度）
                drawRoundRect(
                    brush = Brush.radialGradient(
                        0f to Color(0xF2FFFFFF),
                        0.34f to Color(0xCCE4FAFF),
                        0.62f to Color(0x8CB8EBFF),
                        0.86f to Color(0x66307FB4),
                        1f to Color(0x99DCF6FF),
                        center = Offset(dropCx - dropW * 0.14f, -dropH * 0.22f),
                        radius = dropW * 0.62f,
                    ),
                    topLeft = knobRect,
                    size = knobSize,
                    cornerRadius = knobR,
                )
                // 色散：左边偏暖、右边偏青的两道极细弧线（原版 fringing）
                drawRoundRect(
                    color = Color(0x59FF6FB0),
                    topLeft = Offset(knobRect.x + 1.6f, knobRect.y + 1.6f),
                    size = Size(knobSize.width - 3.2f, knobSize.height - 3.2f),
                    cornerRadius = CornerRadius(knobR.x - 1.6f),
                    style = Stroke(1.6f),
                )
                drawRoundRect(
                    color = Color(0x6680F0FF),
                    topLeft = Offset(knobRect.x + 4.6f, knobRect.y + 4.6f),
                    size = Size(knobSize.width - 9.2f, knobSize.height - 9.2f),
                    cornerRadius = CornerRadius(knobR.x - 4.6f),
                    style = Stroke(1.6f),
                )
                // 玻璃壁：白色描边 + 底部回弹的亮边
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.85f),
                    topLeft = knobRect,
                    size = knobSize,
                    cornerRadius = knobR,
                    style = Stroke(3f),
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.55f to Color(0x33FFFFFF),
                        1f to Color(0xB3FFFFFF),
                    ),
                    topLeft = Offset(knobRect.x + 5f, knobRect.y + 5f),
                    size = Size(knobSize.width - 10f, knobSize.height - 10f),
                    cornerRadius = CornerRadius(knobR.x - 5f),
                    style = Stroke(5f),
                )
                // 左上角的高光月牙（玻璃球最抓眼的一笔）
                rotate(-18f, pivot = Offset(dropCx, 0f)) {
                    drawArc(
                        color = Color.White.copy(alpha = 0.92f),
                        startAngle = 196f,
                        sweepAngle = 96f,
                        useCenter = false,
                        topLeft = Offset(dropCx - dropW * 0.40f, -dropH * 0.40f),
                        size = Size(dropW * 0.80f, dropH * 0.80f),
                        style = Stroke(9f, cap = StrokeCap.Round),
                    )
                }
            }
        }
    }
}

/* ============================ 27 期 01 · 液态玻璃管进度条 ============================ */

private const val TUBE_W = 840f
private const val TUBE_H = 128f

/**
 * 液态玻璃管进度条。progress 为 null 时液柱呼吸循环（对应原片未给出比例的等待态）。
 */
@Composable
fun LiquidProgressBar(
    progress: Float?,
    modifier: Modifier = Modifier,
) {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.floatValue = (now - begin) / 1_000_000_000f
        }
    }
    Canvas(modifier) {
        val t = clock.floatValue
        // 管身两侧还有端盖（+16）和黄铜进水嘴（-34），按整幅艺术宽度算缩放，
        // 否则按管身宽度铺满时，左端被画布切平、右端盖会飘在管身外。
        val artLeft = -TUBE_W / 2f - 34f
        val artRight = TUBE_W / 2f + 16f
        val artW = artRight - artLeft
        val artCentre = (artLeft + artRight) / 2f
        val k = min(size.width / artW, size.height / TUBE_H)
        // 管体是围着原点画的，必须平移到画布中心；按（画布−管长）/2 平移会让整根管子
        // 往上、往左偏半个身位，压到上面的标题上。
        translate(size.width / 2f - artCentre * k, size.height / 2f) {
            scale(k, k, pivot = Offset.Zero) {
                drawLiquidTube(
                    p = if (progress == null) 0.34f + 0.24f * sin(t * 1.35f) else clamp01(progress),
                    t = t,
                    done = progress != null && progress >= 0.999f,
                )
            }
        }
    }
}

private fun DrawScope.drawLiquidTube(p: Float, t: Float, done: Boolean) {
    val bw = TUBE_W
    val bh = TUBE_H
    val r = bh / 2f
    val pad = 11f
    val iw = bw - pad * 2
    val ih = bh - pad * 2
    val ir = ih / 2f

    drawRoundRect(
        brush = lin(
            listOf(0f to Color(0xFFCFE1F2), 0.48f to Color(0xFFEEF6FD), 1f to Color(0xFFC7DBEE)),
            Offset(0f, -bh / 2f),
            Offset(0f, bh / 2f),
        ),
        topLeft = Offset(-bw / 2f, -bh / 2f),
        size = Size(bw, bh),
        cornerRadius = CornerRadius(r),
    )

    val fillW = (p * iw).coerceAtLeast(0f)
    val frontX = -iw / 2f + fillW
    val sloshAmp = (1f - pow6(p)) * 13f

    if (fillW > 2f) {
        val clip = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(-iw / 2f, -ih / 2f, iw / 2f, ih / 2f),
                    cornerRadius = CornerRadius(ir),
                ),
            )
        }
        clipPath(clip) {
            // 后层海蓝浪波
            val back = Path()
            back.moveTo(-iw / 2f - 4f, ih / 2f + 4f)
            back.lineTo(-iw / 2f - 4f, -ih / 2f - 4f)
            var sy = -ih / 2f
            while (sy <= ih / 2f) {
                back.lineTo(frontX + 9f + sin(sy * 0.085f - t * 15f) * sloshAmp * 0.85f, sy)
                sy += 5f
            }
            back.lineTo(-iw / 2f - 4f, ih / 2f + 4f)
            back.close()
            drawPath(back, Color(0x850076E6.toInt()))

            // 前层青绿流光液柱
            val front = Path()
            front.moveTo(-iw / 2f - 4f, ih / 2f + 4f)
            front.lineTo(-iw / 2f - 4f, -ih / 2f - 4f)
            sy = -ih / 2f
            while (sy <= ih / 2f) {
                front.lineTo(frontX + sin(sy * 0.095f + t * 18f + 1.1f) * sloshAmp, sy)
                sy += 5f
            }
            front.lineTo(-iw / 2f - 4f, ih / 2f + 4f)
            front.close()
            drawPath(
                front,
                lin(
                    listOf(0f to Color(0xFF006CFF), 0.52f to Color(0xFF00C4EC), 1f to Color(0xFF12F4BE)),
                    Offset(-iw / 2f, 0f),
                    Offset(iw / 2f, 0f),
                ),
            )

            // 浪峰高光缘
            if (p < 0.992f) {
                val edge = Path()
                sy = -ih / 2f
                var first = true
                while (sy <= ih / 2f) {
                    val wx = frontX + sin(sy * 0.095f + t * 18f + 1.1f) * sloshAmp
                    if (first) {
                        edge.moveTo(wx, sy)
                        first = false
                    } else {
                        edge.lineTo(wx, sy)
                    }
                    sy += 5f
                }
                drawPath(edge, Color(0xD1EBFFFF.toInt()), style = Stroke(width = 4f))
            }

            // 左端进水射流
            if (p < 0.98f) {
                val jet = min(fillW, 130f)
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xB8DCFFFF.toInt()), Color(0x00DCFFFF)),
                        start = Offset(-iw / 2f, 0f),
                        end = Offset(-iw / 2f + jet, 0f),
                    ),
                    topLeft = Offset(-iw / 2f, -9f),
                    size = Size(jet, 18f),
                )
            }

            // 24 颗上升气泡
            for (i in 0 until 24) {
                val fi = i.toFloat()
                val bxNorm = hash1(fi * 7f + 1f) * 0.94f
                if (bxNorm > p - 0.015f) continue
                val bx = -iw / 2f + bxNorm * iw + sin(t * 5.5f + i) * 5f
                val byCycle = (hash1(fi * 11f + 3f) + t * (0.48f + hash1(fi) * 0.38f)) % 1f
                val by = ih / 2f - byCycle * ih
                val br = 2.4f + hash1(fi * 5f) * 5.0f
                drawCircle(Color.White.copy(alpha = 0.42f), br, Offset(bx, by))
                drawCircle(Color.White.copy(alpha = 0.90f), br * 0.36f, Offset(bx - br * 0.3f, by - br * 0.3f))
            }
        }
    }

    // 管壁刻度
    for (i in 0..20) {
        val u = i / 20f
        val kx = lerp(-iw / 2f + 44f, iw / 2f - 44f, u)
        val major = i % 5 == 0
        val tickH = if (major) 20f else 10f
        drawLine(
            color = if (u <= p) Color.White.copy(alpha = 0.72f) else Color(0x472A4A6E),
            start = Offset(kx, ih / 2f - tickH - 4f),
            end = Offset(kx, ih / 2f - 4f),
            strokeWidth = if (major) 2.2f else 1.3f,
        )
    }

    // 顶部镜面反光带
    drawRoundRect(
        brush = lin(
            listOf(
                0f to Color.White.copy(alpha = 0.90f),
                0.55f to Color.White.copy(alpha = 0.25f),
                1f to Color.White.copy(alpha = 0f),
            ),
            Offset(0f, -ih / 2f),
            Offset(0f, -ih / 2f + 30f),
        ),
        topLeft = Offset(-iw / 2f + 12f, -ih / 2f + 4f),
        size = Size(iw - 24f, 26f),
        cornerRadius = CornerRadius(13f),
    )

    // 玻璃厚壁描边
    drawRoundRect(
        color = Color.White.copy(alpha = 0.94f),
        topLeft = Offset(-bw / 2f, -bh / 2f),
        size = Size(bw, bh),
        cornerRadius = CornerRadius(r),
        style = Stroke(width = 3.4f),
    )
    drawRoundRect(
        color = Color(0x575288BA),
        topLeft = Offset(-bw / 2f + 2.5f, -bh / 2f + 2.5f),
        size = Size(bw - 5f, bh - 5f),
        cornerRadius = CornerRadius(r - 2.5f),
        style = Stroke(width = 1.6f),
    )

    // 两端 O 型圈、铝端盖
    for (side in intArrayOf(-1, 1)) {
        val sealX = if (side < 0) -bw / 2f + 18f else bw / 2f - 26f
        drawRoundRect(
            color = Color(0xFF2A3442),
            topLeft = Offset(sealX, -bh / 2f + 10f),
            size = Size(8f, bh - 20f),
            cornerRadius = CornerRadius(4f),
        )
        val capX = if (side < 0) -bw / 2f - 16f else bw / 2f - 20f
        drawRoundRect(
            brush = lin(
                listOf(
                    0f to Color(0xFFCFD9E6), 0.28f to Color(0xFFFFFFFF),
                    0.68f to Color(0xFF95A6B6), 1f to Color(0xFFC4D2E0),
                ),
                Offset(0f, -bh / 2f + 6f),
                Offset(0f, bh / 2f - 6f),
            ),
            topLeft = Offset(capX, -bh / 2f + 6f),
            size = Size(36f, bh - 12f),
            cornerRadius = CornerRadius(10f),
        )
        drawRoundRect(
            color = Color(0x6B3A5068),
            topLeft = Offset(capX, -bh / 2f + 6f),
            size = Size(36f, bh - 12f),
            cornerRadius = CornerRadius(10f),
            style = Stroke(width = 1.5f),
        )
        var ky = -bh / 2f + 18f
        while (ky <= bh / 2f - 18f) {
            drawLine(
                color = Color(0x40465C76),
                start = Offset(capX + 8f, ky),
                end = Offset(capX + 28f, ky),
                strokeWidth = 1.4f,
            )
            ky += 10f
        }
    }
    // 左侧黄铜进水管嘴
    drawRoundRect(
        brush = lin(
            listOf(0f to Color(0xFFF5CE7A), 0.5f to Color(0xFFC48A2C), 1f to Color(0xFF855614)),
            Offset(0f, -18f),
            Offset(0f, 18f),
        ),
        topLeft = Offset(-bw / 2f - 34f, -18f),
        size = Size(20f, 36f),
        cornerRadius = CornerRadius(5f),
    )

    if (done) {
        // 满压瞬间的青绿顶帽（原 dtDone>0 分支）
        drawRoundRect(
            color = Color(0xFF0EE6BC),
            topLeft = Offset(bw / 2f - 55f, -bh / 2f - 30f),
            size = Size(26f, 11f),
            cornerRadius = CornerRadius(5.5f),
        )
    }
}

private fun pow6(x: Float): Float = x * x * x * x * x * x

/* ============================ 30 期 02 · 流光圆环 ============================ */

private const val RING_R = 241f
private const val DISC_R = 292f

/** 流光圆环：44dp 级加载指示，占位与尺寸对齐原 CircularProgressIndicator。 */
@Composable
fun StreamRing(modifier: Modifier = Modifier) {
    val clock = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.floatValue = (now - begin) / 1_000_000_000f
        }
    }
    Canvas(modifier) {
        val t = clock.floatValue
        val k = size.minDimension / 2f / DISC_R
        // 原片以画布左上角为原点绘制，这里先把原点挪到中心，否则整圈会偏到右下角外溢。
        translate(size.width / 2f, size.height / 2f) {
        scale(k, k, pivot = Offset.Zero) {
            // 底盘
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF343044), Color(0xFF1A1926), Color(0xFF100F17)),
                    center = Offset(0f, -120f),
                    radius = DISC_R,
                ),
                radius = DISC_R,
            )
            // 暗槽 + 底轨
            drawCircle(Color(0xFF0C0D19), RING_R, style = Stroke(width = 49f))
            drawCircle(Color(0xFF272C3A), RING_R, style = Stroke(width = 39f))

            // 进度弧：原片一圈 1.875s，三段 0.18 / 0.49 / 0.33 推进后归零再来
            val cycle = 1.875f
            val phase = (t % cycle) / cycle
            val s = phase * 4f
            val u = 0.018f + 0.982f * (
                0.18f * onCurve(s, 1f, 0.9f) +
                    0.49f * onCurve(s, 2f, 0.84f) +
                    0.33f * onCurve(s, 3f, 0.79f)
                )
            val sweep = 360f * clamp01(u)
            rotate(-90f, pivot = Offset.Zero) {
                drawArc(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color(0xFFFF633E),
                            Color(0xFFFFC058),
                            Color(0xFFFFF6B4),
                            Color(0xFFFFC44A),
                            Color(0xFFFF6043),
                        ),
                        center = Offset.Zero,
                    ),
                    startAngle = 0f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(-RING_R, -RING_R),
                    size = Size(RING_R * 2, RING_R * 2),
                    style = Stroke(width = 36f, cap = StrokeCap.Round),
                )
                drawArc(
                    color = Color(0x74FFF7CA),
                    startAngle = 0f,
                    sweepAngle = sweep,
                    useCenter = false,
                    topLeft = Offset(-RING_R - 11f, -RING_R - 11f),
                    size = Size((RING_R + 11f) * 2, (RING_R + 11f) * 2),
                    style = Stroke(width = 3f),
                )
            }

            // 60 格刻度（5 格一组加粗）
            for (i in 0 until 60) {
                val b = -HALF_PI + TAU * i / 60f
                val inner = 274f
                val outer = if (i % 5 == 0) 288f else 280f
                drawLine(
                    color = if (i / 60f < u) Color(0xFFFFD699) else Color(0xFF575468),
                    start = Offset(cos(b) * inner, sin(b) * inner),
                    end = Offset(cos(b) * outer, sin(b) * outer),
                    strokeWidth = if (i % 5 == 0) 3.1f else 2.1f,
                )
            }

            // 弧端高光点
            val ha = -HALF_PI + TAU * u
            val hx = cos(ha) * RING_R
            val hy = sin(ha) * RING_R
            drawCircle(Color(0x57FFAF4D), 77f, Offset(hx, hy))
            drawCircle(Color(0xFFFFFAFA.toInt()), 14f, Offset(hx, hy))
        }
        }
    }
}

private fun onCurve(s: Float, at: Float, span: Float): Float =
    smoothstep(at - span, at, s) * (1f - smoothstep(at, at + span * 0.4f, s))

/* ====================== 33 期 · 磁吸档位（横向五档磁吸滑块） ====================== */

private const val SNAP_SPAN = 310f      // 原片有效滑程
private const val SNAP_UNIT_H = 90f     // 画布高（滑轨以下留给刻度文字）

/**
 * 磁吸档位。原片 drawSL05_MagneticDetent 的画布坐标：滑轨 310 × 8、五个档位点、
 * 36 × 50 的握柄（内含三根 2.1 宽的指示条）、命中时 0.34s 的扩散环。
 * 手指拖动时在档位附近有 0.09 的吸附带，松手弹到最近的档位。
 */
@Composable
fun MagnetSnapSlider(
    index: Int,
    labels: List<String>,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    labelColor: Color = Color(0xB3DCE4F8),
    activeLabelColor: Color = Color.White,
    contentDescription: String? = null,
) {
    val steps = (labels.size - 1).coerceAtLeast(1)
    val pos = remember { mutableFloatStateOf(index.toFloat() / steps) }
    val raw = remember { mutableFloatStateOf(pos.floatValue) }
    val dragging = remember { mutableStateOf(false) }
    val hitIndex = remember { mutableIntStateOf(-1) }
    val hitAge = remember { mutableFloatStateOf(9f) }
    val hitTick = remember { mutableIntStateOf(0) }
    val measurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()

    // 外部改档（比如从别处恢复设置）时跟随，拖拽中不打断手指。
    LaunchedEffect(index) {
        val target = index.toFloat() / steps
        if (!dragging.value && abs(target - pos.floatValue) > 0.001f) {
            val from = pos.floatValue
            val begin = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = (now - begin) / 1_000_000_000f
                pos.floatValue = from + (target - from) * springEval(dt, 320f, 17f)
                if (dt > 0.42f) { pos.floatValue = target; break }
            }
        }
    }

    LaunchedEffect(hitTick.intValue) {
        if (hitTick.intValue == 0) return@LaunchedEffect
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            hitAge.floatValue = (now - begin) / 1_000_000_000f
            if (hitAge.floatValue > 0.34f) break
        }
        hitAge.floatValue = 9f
    }

    Canvas(
        modifier
            // 宽度跟着卡片内容走：写死 200dp 会顶出卡片右边界，握柄在末档被切掉一半。
            .fillMaxWidth()
            .height(62.dp)
            .clipToBounds()
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(index.toFloat(), 0f..steps.toFloat())
                setProgress { want ->
                    val next = want.roundToInt().coerceIn(0, steps)
                    if (next != index) onSelect(next)
                    true
                }
            }
            .pointerInput(steps) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging.value = true
                        raw.floatValue = pos.floatValue
                    },
                    onDragEnd = {
                        dragging.value = false
                        val target = (raw.floatValue * steps).roundToInt().coerceIn(0, steps)
                        val targetU = target.toFloat() / steps
                        scope.launch {
                            val from = pos.floatValue
                            val begin = withFrameNanos { it }
                            while (true) {
                                val now = withFrameNanos { it }
                                val dt = (now - begin) / 1_000_000_000f
                                pos.floatValue = from + (targetU - from) * springEval(dt, 320f, 17f)
                                if (dt > 0.42f) { pos.floatValue = targetU; break }
                            }
                            hitIndex.intValue = target
                            hitTick.intValue++
                            onSelect(target)
                        }
                    },
                    onDragCancel = { dragging.value = false },
                ) { change, delta ->
                    change.consume()
                    raw.floatValue = clamp01(raw.floatValue + delta / size.width.toFloat())
                    // 档位附近有吸附带：越靠近吸得越紧，手感与原片一致。
                    val nearest = (raw.floatValue * steps).roundToInt().toFloat() / steps
                    val dist = abs(raw.floatValue - nearest)
                    val pull = if (dist < 0.09f) (1f - dist / 0.09f) * 0.45f else 0f
                    pos.floatValue = lerp(raw.floatValue, nearest, pull)
                }
            }
    ) {
        // 左右各留 12dp：握柄（半宽 18 单位）在两端时不至于被画布边缘切掉。
        val inset = 12.dp.toPx()
        val span = (size.width - inset * 2f).coerceAtLeast(1f)
        val u = span / SNAP_SPAN
        val oy = 30f * u           // 滑轨落在画布 y=0 的位置
        val cx = size.width / 2f   // 原点挪到画布中心，否则整条轨会向左溢出半个宽度
        val half = SNAP_SPAN / 2f
        val tx = lerp(-half, half, clamp01(pos.floatValue)) * u
        val current = (pos.floatValue * steps).roundToInt().coerceIn(0, steps)

        translate(cx, oy) {
            // 握柄后的青色雾光
            drawOval(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0x3860E0FF), Color(0x2260E0FF), Color(0x0960E0FF), Color(0x0060E0FF),
                    ),
                    center = Offset(tx, 0f),
                    radius = 125f * u,
                ),
                topLeft = Offset(tx - 125f * u, -68f * u),
                size = Size(250f * u, 136f * u),
            )

            // 滑轨底 + 已滑过的一段（#38BDF8 → #818CF8）
            drawRoundRect(
                color = Color(0x1FFFFFFF),
                topLeft = Offset(-half * u, -4f * u),
                size = Size(SNAP_SPAN * u, 8f * u),
                cornerRadius = CornerRadius(4f * u, 4f * u),
            )
            val fillW = (tx + half * u).coerceAtLeast(8f * u)
            drawRoundRect(
                brush = lin(
                    listOf(0f to Color(0xFF38BDF8), 1f to Color(0xFF818CF8)),
                    Offset(-half * u, 0f), Offset(half * u, 0f),
                ),
                topLeft = Offset(-half * u, -4f * u),
                size = Size(fillW, 8f * u),
                cornerRadius = CornerRadius(4f * u, 4f * u),
            )

            // 五个档位点 + 命中扩散环
            val age = hitAge.floatValue
            for (i in 0..steps) {
                val sx = lerp(-half, half, i.toFloat() / steps) * u
                val passed = i <= current
                val isCur = i == current
                drawCircle(
                    color = if (passed) Color(0xFF7DD3FC) else Color(0xFF262A38),
                    radius = (if (isCur) 8f else 5.5f) * u,
                    center = Offset(sx, 0f),
                )
                drawCircle(
                    color = if (passed) Color.White else Color(0x38FFFFFF),
                    radius = (if (isCur) 8f else 5.5f) * u,
                    center = Offset(sx, 0f),
                    style = Stroke(width = 1.4f * u),
                )
                if (i == hitIndex.intValue && age in 0f..0.34f) {
                    val rp = age / 0.34f
                    drawCircle(
                        color = Color(0xC77DD3FC).copy(alpha = (1f - rp) * 0.78f),
                        radius = (14f + rp * 34f) * u,
                        center = Offset(sx, 0f),
                        style = Stroke(width = (2.2f * (1f - rp) + 0.5f) * u),
                    )
                }
            }

            // 刻度文字
            for (i in 0..steps) {
                val sx = lerp(-half, half, i.toFloat() / steps) * u
                val isCur = i == current
                val style = TextStyle(
                    color = if (isCur) activeLabelColor else labelColor,
                    // 画布宽度随卡片变化，字号给个下限，免得 4 个字的音质名缩成看不清。
                    fontSize = ((if (isCur) 18.5f else 16f) * u)
                        .coerceAtLeast(if (isCur) 10.dp.toPx() else 9.dp.toPx()).toSp(),
                    fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium,
                    fontFamily = FontFamily.Monospace,
                )
                val lay = measurer.measure(labels.getOrElse(i) { "" }, style)
                // 这一段仍在 translate(cx, oy) 里，坐标都是相对画布中心的。
                val lx = when (i) {
                    0 -> -cx
                    steps -> cx - lay.size.width
                    else -> sx - lay.size.width / 2f
                }
                drawText(lay, topLeft = Offset(lx, 44f * u - lay.size.height / 2f))
            }

            // 握柄：接触时纵向压扁、横向撑开（原片 0.072 / 0.073）
            val contact = if (dragging.value) 1f else 0f
            translate(tx, 0f) {
                scale(1f - 0.072f * contact, 1f + 0.073f * contact, pivot = Offset.Zero) {
                    drawRoundRect(
                        color = Color(0x54048CFB),
                        topLeft = Offset(-18f * u, -24f * u),
                        size = Size(36f * u, 50f * u),
                        cornerRadius = CornerRadius(13f * u, 13f * u),
                    )
                    drawRoundRect(
                        brush = lin(
                            listOf(
                                0f to Color(0xFFF6FFFF), 0.33f to Color(0xFFCCEDFF),
                                0.66f to Color(0xFF689FCD), 1f to Color(0xFFD3EFFF),
                            ),
                            Offset(-18f * u, -24f * u), Offset(18f * u, 24f * u),
                        ),
                        topLeft = Offset(-18f * u, -25f * u),
                        size = Size(36f * u, 50f * u),
                        cornerRadius = CornerRadius(13f * u, 13f * u),
                    )
                    drawRoundRect(
                        color = Color(0xEDF6FEFF),
                        topLeft = Offset(-18f * u, -25f * u),
                        size = Size(36f * u, 50f * u),
                        cornerRadius = CornerRadius(13f * u, 13f * u),
                        style = Stroke(width = 0.93f * u),
                    )
                    drawRoundRect(
                        brush = lin(
                            listOf(0f to Color.White, 1f to Color(0xFFE2F5FF)),
                            Offset(0f, -23f * u), Offset(0f, 23f * u),
                        ),
                        topLeft = Offset(-15f * u, -23f * u),
                        size = Size(30f * u, 44f * u),
                        cornerRadius = CornerRadius(10f * u, 10f * u),
                    )
                    drawRoundRect(
                        color = Color(0xD3FFFFFF),
                        topLeft = Offset(-15f * u, -23f * u),
                        size = Size(30f * u, 44f * u),
                        cornerRadius = CornerRadius(10f * u, 10f * u),
                        style = Stroke(width = 0.8f * u),
                    )
                    for (d in -1..1) {
                        val barH = 18f - 4f * abs(d)
                        drawRoundRect(
                            color = Color(0xFF1584B6),
                            topLeft = Offset((4.8f * d - 1.05f) * u, (-9.6f + 2f * abs(d)) * u),
                            size = Size(2.1f * u, barH * u),
                            cornerRadius = CornerRadius(1.05f * u, 1.05f * u),
                        )
                    }
                }
            }
        }
    }
}

/* ===================== 21 期 · 心动反馈（全息描边胶囊 + 心跳爆发） ===================== */

private val LIKE_PALETTE = listOf(
    Color(0xFFFFBF71), Color(0xFFFF6792), Color(0xFFAC70FC), Color(0xFF5F94FF),
    Color(0xFF6CEBF6), Color(0xFFF9E6AE), Color(0xFFFFBF71),
)

private fun spectrumAt(u: Float): Color {
    val m = ((u % 1f) + 1f) % 1f
    val p = m * 6f
    val i = p.toInt().coerceIn(0, 5)
    return mixColor(LIKE_PALETTE[i], LIKE_PALETTE[i + 1], smoothstep(0f, 1f, p - i))
}

private fun spectrumStops(angleShift: Float): Array<Pair<Float, Color>> =
    Array(13) { j -> (j / 12f) to spectrumAt(j / 12f + angleShift) }

/** 全局「心动反馈」触发点：收藏成功时 fire 一次，胶囊浮在屏幕正中。 */
object LikeBurst {
    internal val revision = mutableIntStateOf(0)
    internal val value = mutableIntStateOf(0)

    fun fire(count: Int) {
        value.intValue = count
        revision.intValue++
    }
}

@Composable
fun LikeBurstLayer(modifier: Modifier = Modifier, yOffset: Dp = 0.dp) {
    val rev by LikeBurst.revision
    if (rev == 0) return
    var alive by remember(rev) { mutableStateOf(true) }
    LaunchedEffect(rev) {
        delay(1800)
        alive = false
    }
    if (!alive) return
    Box(modifier, contentAlignment = Alignment.Center) {
        LikeBurstPill(count = LikeBurst.value.intValue, modifier = Modifier.offset(y = yOffset))
    }
}

/**
 * 原片 like()：210 × 71、圆角 35 的全息玻璃胶囊，心形 35 号；
 * 命中时胶囊 1+0.032/1+0.055 抖动、心口一圈 0.42s 光谱环、12 颗火星 0.48s 散开。
 */
@Composable
fun LikeBurstPill(count: Int, modifier: Modifier = Modifier) {
    val age = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        val begin = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            age.floatValue = (now - begin) / 1_000_000_000f
            if (age.floatValue > 1.8f) break
        }
    }
    val a = age.floatValue
    val enter = smoothstep(0f, 0.15f, a)
    val leave = 1f - smoothstep(1.30f, 1.66f, a)
    val hit = if (a < 1.2f) exp(-a * 7.4f) * sin(a * 17f) else 0f
    val grow = 0.88f + 0.12f * springEval(a, 320f, 18f)

    Box(
        modifier
            .size(262.dp, 132.dp)
            .graphicsLayer {
                scaleX = grow * (1f + 0.032f * hit)
                scaleY = grow * (1f + 0.055f * hit)
                alpha = (enter * leave).coerceIn(0f, 1f)
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val u = size.width / 262f
            val w = 210f * u
            val h = 71f * u
            val r = 35f * u
            val left = -w / 2f
            val top = -h / 2f
            val power = 0.92f
            val phase = 0.07f
            val hue = 0.037f * a

            translate(size.width / 2f, size.height / 2f) {
                // 背后的弥散光
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            spectrumAt(phase + hue + 0.17f).copy(alpha = 0.13f + 0.16f * power),
                            spectrumAt(phase + hue + 0.17f).copy(alpha = 0.05f),
                            Color.Transparent,
                        ),
                        center = Offset(-w * 0.16f, 0f),
                        radius = w * 0.5f,
                    ),
                    topLeft = Offset(-w * 0.66f, -h * 0.53f - 8f * u),
                    size = Size(w * 1.0f, (h * 1.06f + 16f * u)),
                )

                // 外发光：13 / 7 / 3.4 三层光谱描边
                val glowLayers = listOf(13f to 0.024f, 7f to 0.055f, 3.4f to 0.11f)
                for ((lw, alpha) in glowLayers) {
                    drawRoundRect(
                        brush = Brush.sweepGradient(
                            *spectrumStops(0.1f + phase + 0.23f * a),
                            center = Offset.Zero,
                        ),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        cornerRadius = CornerRadius(r, r),
                        style = Stroke(width = lw * u * (0.55f + power)),
                        alpha = alpha * (0.55f + power),
                    )
                }

                // 玻璃底：深灰斜向渐变
                drawRoundRect(
                    brush = lin(
                        listOf(
                            0f to Color(0xFF222227), 0.22f to Color(0xFF19191E),
                            0.58f to Color(0xFF111115), 1f to Color(0xFF08090C),
                        ),
                        Offset(left, top), Offset(left + w * 0.23f, top + h * 0.56f),
                    ),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(r, r),
                )
                // 玻璃内部的两团色雾
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            spectrumAt(0.79f + phase * 0.13f).copy(alpha = 0.085f + 0.035f * power),
                            Color.Transparent,
                        ),
                        center = Offset(-w * 0.2f, -h * 0.48f),
                        radius = w * 0.4f,
                    ),
                    topLeft = Offset(-w * 0.55f, -h * 0.74f),
                    size = Size(w * 0.7f, h * 0.55f),
                )
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            spectrumAt(0.34f + phase * 0.16f).copy(alpha = 0.06f + 0.028f * power),
                            Color.Transparent,
                        ),
                        center = Offset(w * 0.4f, h * 0.44f),
                        radius = w * 0.3f,
                    ),
                    topLeft = Offset(w * 0.12f, h * 0.06f),
                    size = Size(w * 0.56f, h * 0.7f),
                )

                // 内圈细边
                drawRoundRect(
                    color = Color(0xFFECEEFF).copy(alpha = 0.12f),
                    topLeft = Offset(left + 0.8f * u, top + 0.8f * u),
                    size = Size(w - 1.6f * u, h - 1.6f * u),
                    cornerRadius = CornerRadius(r - 0.8f * u, r - 0.8f * u),
                    style = Stroke(width = 1.25f * u),
                )
                // 主描边：随时间流动的光谱
                drawRoundRect(
                    brush = Brush.sweepGradient(
                        *spectrumStops(0.1f + phase + 0.23f * a + 0.23f * a),
                        center = Offset.Zero,
                    ),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = (1.11f + 0.36f * power) * u),
                    alpha = (0.28f + 0.52f * power).coerceIn(0f, 1f),
                )

                // 心口爆发环
                if (a < 0.42f) {
                    val p = clamp01(a / 0.42f)
                    val rr = (11f + 13f * (1f - (1f - p) * (1f - p))) * u
                    drawCircle(
                        brush = Brush.sweepGradient(*spectrumStops(-0.28f), center = Offset(-60f * u, 0f)),
                        radius = rr,
                        center = Offset(-60f * u, 0f),
                        style = Stroke(width = 1.65f * u),
                        alpha = Math.pow((1f - p).toDouble(), 1.6).toFloat() * 0.94f,
                    )
                }

                // 心形：填充态用四段渐变的实心
                val hs = 35f / 24f * (1f + 0.24f * hit)
                val heart = Path().apply {
                    moveTo(0f, 8f * hs)
                    cubicTo(-13f * hs, -1f * hs, -8f * hs, -11f * hs, -2f * hs, -6f * hs)
                    lineTo(0f, -4f * hs)
                    lineTo(2f * hs, -6f * hs)
                    cubicTo(9f * hs, -11f * hs, 13f * hs, -1f * hs, 0f, 8f * hs)
                    close()
                }
                translate(-60f * u, 0f) {
                    drawPath(
                        heart,
                        brush = lin(
                            listOf(
                                0f to Color(0xFFFFA486), 0.32f to Color(0xFFFA83A9),
                                0.65f to Color(0xFFB2A0F6), 1f to Color(0xFF82E6FB),
                            ),
                            Offset(-4f * hs, -8f * hs), Offset(6f * hs, 8f * hs),
                        ),
                    )
                }

                // 12 颗火星
                if (a < 0.48f) {
                    val k = a / 0.48f
                    for (i in 0 until 12) {
                        val angle = TAU * i / 12f - 0.45f
                        val reach = 16f + (i % 3) * 3.5f + 15f * (1f - (1f - k) * (1f - k))
                        drawCircle(
                            color = spectrumAt(i / 12f - 0.08f).copy(alpha = 1f - k),
                            radius = (if (i % 3 == 0) 2.15f else 1.45f) * (1f - k) * u,
                            center = Offset(-60f * u + reach * cos(angle) * u, reach * sin(angle) * u + 4f * k * k * u),
                        )
                    }
                }
            }
        }

        // 计数：原片在心形右侧 15 单位处，26 号字
        Text(
            text = String.format(java.util.Locale.ROOT, "%,d", count),
            style = TextStyle(
                color = Color(0xFFF1F1F3),
                fontSize = 26.sp,
                fontWeight = FontWeight(550),
                fontFamily = FontFamily.SansSerif,
            ),
            modifier = Modifier.align(Alignment.Center).offset(x = 15.dp),
            maxLines = 1,
            softWrap = false,
        )
    }
}

/*
 * 第 32 期 01「亮度滑杆」（浮光 UI · 冰川配色）——按原版 effect.js 的 cqw 比例重写。
 * 胶囊 332 : 86；左内边距 5.1%、右 7.1%；太阳 12.5%、间距 3.5%、读数固定 13.1%；
 * 刻度 49 根，基准高 4.8%，每 6 根 +1.7%，滑柄附近再叠 4.2%·exp(-d²·0.26)；
 * 已过 α .93 / 未过 α .27；滑柄 1.26% × 10.1% 白条带辉光；
 * 玻璃底 #09070B + 77%/99% 冰川背光（rgb 44,200,240）+ 常驻流光；
 * 原版那层玻璃是 WebGL 实时流动的（Glass 的 phase / speed / mirror），这里用
 * 「实色椭圆 + 高斯模糊 + 一条横扫柔光」还原流动感，也避免径向渐变在深底上出色阶硬边。
 */
private val GLOW_BASE = Color(0xFF09070B)
private val GLOW_RGB = Color(0xFF2CC8F0)
private val GLOW_INK = Color(0xFFFFF9FE)
private const val GLOW_ASPECT = 332f / 86f

/** 圆角取 min(h/2, 0.115w)，与原版 --ag-radius 一致（比标准胶囊略扁一点）。 */
private val GlowPill = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(
            RoundRect(
                0f, 0f, size.width, size.height,
                CornerRadius(min(size.height / 2f, 0.115f * size.width)),
            ),
        )
}

@Composable
fun GlowSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxValue: Float = 30f,
    defaultValue: Float = 20f,
    readout: String? = null,
    contentDescription: String? = null,
) {
    var local by remember { mutableFloatStateOf(value.coerceIn(0f, 1f)) }
    var widthPx by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(value) {
        val v = value.coerceIn(0f, 1f)
        if (abs(v - local) > 0.0002f) local = v
    }

    val view = LocalView.current
    fun tick() {
        val code = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK
        else HapticFeedbackConstants.CLOCK_TICK
        view.performHapticFeedback(code)
    }
    // 0..1 → 按 0.1 档量化（增强强度本身就是 0~30 的一位小数）
    fun commit(f: Float) {
        val c = f.coerceIn(0f, 1f)
        val stepped = ((c * maxValue * 10f).roundToInt() / 10f) / maxValue
        if ((stepped * 10f).toInt() != (local * 10f).toInt()) tick()
        if (abs(stepped - local) > 0.00001f) {
            local = stepped
            onValueChange(stepped)
        }
    }

    fun levelLeft(w: Float) = 0.051f * w + 0.125f * w + 0.035f * w
    fun levelWidth(w: Float) = w - 0.051f * w - 0.125f * w - 0.035f * w * 2f - 0.131f * w - 0.071f * w
    fun fracAt(w: Float, x: Float): Float {
        val lw = levelWidth(w)
        if (lw <= 0f) return local
        return ((x - levelLeft(w)) / lw).coerceIn(0f, 1f)
    }

    // 背光常驻，不做明暗起伏（原版是「一直在动的光」，不是一暗一亮）
    val flow by rememberInfiniteTransition(label = "glowFlow").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(5600, easing = LinearEasing), RepeatMode.Restart),
        label = "glowFlowX",
    )
    // 蓝光本身要流动：整片光池慢速左右漂移
    val drift by rememberInfiniteTransition(label = "glowDrift").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(7200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glowDriftX",
    )
    val measurer = rememberTextMeasurer()

    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(GLOW_ASPECT)
            .onSizeChanged { widthPx = it.width.toFloat() }
            .graphicsLayer { alpha = if (enabled) 1f else 0.48f }
            .semantics {
                if (contentDescription != null) this.contentDescription = contentDescription
                progressBarRangeInfo = ProgressBarRangeInfo(local, 0f..1f)
                // 智能强度下 enabled=false；无障碍的 setProgress 仍会被调用，不能绕过禁用态改数值。
                setProgress { want -> if (!enabled) return@setProgress false; commit(want); true }
            }
            // 左侧喇叭：点一下回到默认值（不按点击位置跳数）
            .pointerInput(enabled, widthPx, defaultValue) {
                if (!enabled || widthPx <= 0f) return@pointerInput
                val iconEdge = 0.051f * widthPx + 0.125f * widthPx + 0.0175f * widthPx
                detectTapGestures { off ->
                    if (off.x <= iconEdge) commit((defaultValue / maxValue).coerceIn(0f, 1f))
                }
            }
            // 轨道只认拖动：点一下不会跳到别处，避免误触把强度一按就顶到满格
            .pointerInput(enabled, widthPx) {
                if (!enabled || widthPx <= 0f) return@pointerInput
                val w = widthPx
                val iconEdge = 0.051f * w + 0.125f * w + 0.0175f * w
                detectHorizontalDragGestures(
                    onDragStart = { off -> if (off.x > iconEdge) commit(fracAt(w, off.x)) },
                    onHorizontalDrag = { change, _ ->
                        if (change.position.x > iconEdge) commit(fracAt(w, change.position.x))
                    },
                )
            },
    ) {
        Box(
            Modifier.matchParentSize()
                .shadow(9.dp, GlowPill, ambientColor = GLOW_RGB, spotColor = GLOW_RGB)
                .clip(GlowPill),
        ) {
            Canvas(Modifier.matchParentSize()) { drawRect(GLOW_BASE) }

            // 常驻的青蓝背光：实色椭圆交给高斯模糊软化，比径向渐变更接近原版玻璃
            Box(
                Modifier.matchParentSize()
                    .blur(12.dp, BlurredEdgeTreatment.Rectangle)
                    // 只平移这一层：模糊结果被缓存，蓝光流动也不掉帧
                    .graphicsLayer { translationX = (drift - 0.5f) * size.width * 0.36f },
            ) {
                Canvas(Modifier.matchParentSize()) {
                    val w = size.width
                    val h = size.height
                    // 底部主光池：横向铺宽，整片随 drift 漂移；渐变从透明起步，顶边不留接缝
                    drawOval(
                        brush = Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.38f to GLOW_RGB.copy(alpha = 0.60f),
                            0.74f to GLOW_RGB.copy(alpha = 0.95f),
                            1f to GLOW_RGB.copy(alpha = 0.95f),
                        ),
                        topLeft = Offset(-0.35f * w, 0.26f * h),
                        size = Size(1.62f * w, 1.16f * h),
                    )
                    // 偏左的一团，让漂移时看起来是整片液态在推
                    drawOval(
                        color = GLOW_RGB.copy(alpha = 0.45f),
                        topLeft = Offset(-0.05f * w, 0.62f * h),
                        size = Size(0.75f * w, 0.85f * h),
                    )
                    // 右上的一点浮光
                    drawOval(
                        color = GLOW_RGB.copy(alpha = 0.18f),
                        topLeft = Offset(0.60f * w, -0.70f * h),
                        size = Size(0.72f * w, 0.95f * h),
                    )
                }
            }

            // 流动的玻璃高光：两条相位错开的斜向柔光带不停扫过，任何时刻都有光在动
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                rotate(10f, pivot = Offset(w / 2f, h / 2f)) {
                    val bandW = 0.34f * w
                    for (k in 0 until 2) {
                        val ph = (flow + k * 0.5f) % 1f
                        val cx = (-0.65f + 1.7f * ph) * w
                        drawRect(
                            brush = Brush.horizontalGradient(
                                listOf(Color.Transparent, Color.White.copy(alpha = 0.09f), Color.Transparent),
                                startX = cx - bandW / 2f,
                                endX = cx + bandW / 2f,
                            ),
                            topLeft = Offset(0f, -0.3f * h),
                            size = Size(w, 1.6f * h),
                        )
                    }
                }
            }

            // 描边 + 内发光
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val r = CornerRadius(min(h / 2f, 0.115f * w))
                drawRoundRect(
                    color = Color(0x33FFE6F5),
                    topLeft = Offset(0.5f, 0.5f), size = Size(w - 1f, h - 1f), cornerRadius = r,
                    style = Stroke(1f),
                )
                for (i in 0..1) {
                    val inset = 1.5f + i * 2.5f
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.05f),
                        topLeft = Offset(inset, inset),
                        size = Size(w - inset * 2f, h - inset * 2f),
                        cornerRadius = CornerRadius((r.x - inset).coerceAtLeast(0f)),
                        style = Stroke(2.2f),
                    )
                }
            }
        }

        // 前景：太阳 / 刻度 / 滑柄 / 读数
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) return@Canvas
            val frac = local
            val cy = h / 2f
            val padL = 0.051f * w
            val sunD = 0.125f * w
            val iconEdge = 0.076f * w
            val sunCx = padL + sunD / 2f
            // 原版这颗是「太阳」（它是亮度控件）；用在这里是低频增压强度，换成喇叭才不别扭。
            // 24 空间里画：喇叭箱体 + 两道声波，透明度仍随数值 0.52→0.99。
            run {
                val u = iconEdge / 24f
                val tint = GLOW_INK.copy(alpha = 0.52f + 0.47f * frac)
                fun px(x: Float) = sunCx - 12f * u + x * u
                fun py(y: Float) = cy - 12f * u + y * u
                val horn = Path().apply {
                    moveTo(px(3.2f), py(9.2f))
                    lineTo(px(6.4f), py(9.2f))
                    lineTo(px(10.2f), py(5.2f))
                    lineTo(px(10.2f), py(18.8f))
                    lineTo(px(6.4f), py(14.8f))
                    lineTo(px(3.2f), py(14.8f))
                    close()
                }
                drawPath(horn, tint)
                for (r in listOf(4.6f, 7.6f)) {
                    drawArc(
                        color = tint,
                        startAngle = -52f,
                        sweepAngle = 104f,
                        useCenter = false,
                        topLeft = Offset(px(10.2f) - r * u, cy - r * u),
                        size = Size(r * u * 2f, r * u * 2f),
                        style = Stroke(1.7f * u, cap = StrokeCap.Round),
                    )
                }
            }

            val levelL = levelLeft(w)
            val levelW = levelWidth(w)
            // 49 根刻度
            val tickW = (0.0046f * w).coerceAtLeast(1.1f)
            for (i in 0..48) {
                val d = i - 48f * frac
                val th = 0.048f * w + (if (i % 6 == 0) 0.017f * w else 0f) + 0.042f * w * exp(-d * d * 0.26f)
                val x = levelL + levelW * i / 48f
                drawRoundRect(
                    color = GLOW_INK.copy(alpha = if (d < 0f) 0.93f else 0.27f),
                    topLeft = Offset(x - tickW / 2f, cy - th / 2f),
                    size = Size(tickW, th),
                    cornerRadius = CornerRadius(tickW / 2f),
                )
            }

            // 滑柄：白条 + 辉光
            val hx = levelL + levelW * frac
            val hh = 0.101f * w
            val hw = 0.0126f * w
            drawCircle(
                brush = Brush.radialGradient(
                    0f to Color.White.copy(alpha = 0.55f),
                    0.45f to Color.White.copy(alpha = 0.18f),
                    1f to Color.Transparent,
                    center = Offset(hx, cy), radius = 0.085f * w,
                ),
                radius = 0.085f * w, center = Offset(hx, cy),
            )
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(hx - hw / 2f, cy - hh / 2f),
                size = Size(hw, hh),
                cornerRadius = CornerRadius(hw / 2f),
            )

            // 读数：默认按 maxValue 读实际数值（0~30 就是“24.5”这种），智能强度时换成“自动”
            val label = readout ?: if (maxValue >= 100f) {
                (local * 100f).roundToInt().toString() + "%"
            } else {
                val r = (local * maxValue * 10f).roundToInt() / 10f
                if (r == floor(r)) r.toInt().toString() else r.toString()
            }
            val lay = measurer.measure(
                label,
                TextStyle(
                    color = GLOW_INK,
                    fontSize = (0.0452f * w).toSp(),
                    fontWeight = FontWeight.Normal,
                    fontFamily = FontFamily.Monospace,
                ),
            )
            drawText(lay, topLeft = Offset(w - 0.071f * w - lay.size.width, cy - lay.size.height / 2f))
        }
    }
}
