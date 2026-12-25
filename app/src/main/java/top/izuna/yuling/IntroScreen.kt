// Welcome screen: shown on first launch and again after every update.
// The icon slides in from the left, overshoots its centre a few times and lands with a squash;
// the copy unfolds line by line; "开始使用" breaks the page into grains that dissolve out of the centre.
package top.izuna.yuling

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.min

private val introPoints = listOf(
    "本地与在线曲库，收在同一个书架",
    "逐字歌词，跟着你唱到哪里",
    "队列可回溯，下载可批量，听歌有统计",
)

@Composable
internal fun IntroScreen(onDone: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val plainBg = colors.background
    val screenWidthDp = LocalConfiguration.current.screenWidthDp

    // the launcher artwork already arrives with its white rim stripped; just trim the transparent ring.
    // decoded + trimmed off the main thread so the first frame never stutters.
    val iconBitmap by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val src = BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                val w = src.width
                val h = src.height
                var l = w; var t = h; var r = -1; var b = -1
                val pixels = IntArray(w * h)
                src.getPixels(pixels, 0, w, 0, 0, w, h)
                for (y in 0 until h) for (x in 0 until w) {
                    if (pixels[y * w + x] ushr 24 > 20) {
                        if (x < l) l = x
                        if (x > r) r = x
                        if (y < t) t = y
                        if (y > b) b = y
                    }
                }
                if (r <= l || b <= t) src.asImageBitmap()
                else android.graphics.Bitmap.createBitmap(src, l, t, r - l + 1, b - t + 1).asImageBitmap()
            }.getOrNull()
        }
    }

    // 1 => off the left edge, 0 => centre. Keyframes make it swing past the centre and settle back.
    val slide = remember { Animatable(1f) }
    val settle = remember { Animatable(0.24f) }
    val unfold = remember { Animatable(0f) }
    var leaving by remember { mutableStateOf(false) }
    val wipe = remember { Animatable(0f) }
    val btnFade = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        coroutineScope {
            launch {
                slide.animateTo(0f, keyframes {
                    durationMillis = 2100
                    1f at 0
                    -0.13f at 780
                    0.075f at 1140
                    -0.042f at 1460
                    0.020f at 1740
                    0f at 2100
                })
            }
            launch {
                // grows from a speck on the way in, and keeps overshooting after it lands
                settle.animateTo(1f, keyframes {
                    durationMillis = 2200
                    0.24f at 0
                    0.62f at 620
                    1.18f at 1180
                    0.93f at 1560
                    1.06f at 1860
                    1f at 2200
                })
            }
            launch {
                delay(3000)
                unfold.animateTo(1f, tween(1500, easing = FastOutSlowInEasing))
            }
        }
    }
    LaunchedEffect(leaving) {
        if (leaving) {
            // the button (and its footnote) go first, then the water hits.
            btnFade.animateTo(0f, tween(420, easing = FastOutSlowInEasing))
            delay(120)
            wipe.animateTo(1f, tween(1500, easing = FastOutSlowInEasing))
            onDone()
        }
    }

    val pressSource = remember { MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = spring(dampingRatio = 0.35f, stiffness = Spring.StiffnessMediumLow),
        label = "introPress",
    )

    fun reveal(slice: Float): Float = ((unfold.value - slice) / 0.30f).coerceIn(0f, 1f)

    Surface(modifier = Modifier.fillMaxSize(), color = plainBg) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(plainBg, colors.primary.copy(alpha = 0.10f), plainBg)
                    )
                ),
        ) {
            // Dissolve: a ragged ring of grains expands from the centre. One clipped rect paints the
            // already-gone middle, then a few hundred small circles carry the ragged front — no
            // offscreen layer, no per-pixel clears, so this stays cheap on mid-range phones.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        drawContent()
                        val p = wipe.value
                        if (p <= 0f) return@drawWithContent
                        val w = size.width
                        val h = size.height
                        val cx = w / 2f
                        val cy = h / 2f
                        val far = hypot(cx, cy)
                        fun rnd(seed: Int): Float {
                            var x = (seed * 1103515245 + 12345) and 0x7fffffff
                            x = x xor (x ushr 16)
                            return (x % 9973) / 9973f
                        }
                        val cells = w / 30f
                        // Transparent charging-style ripples: three soft rings pushed out of the centre,
                        // each layered from wide-and-faint to thin-and-brighter, with dust riding the crest.
                        for (i in 0 until 3) {
                            val rp = p * 1.45f - i * 0.16f
                            if (rp <= 0.03f) continue
                            val rr = far * rp
                            val fade = (1.0f - rp * 0.85f).coerceIn(0f, 1f)
                            drawCircle(
                                color = colors.primary.copy(alpha = 0.055f * fade),
                                radius = rr,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = cells * 5.0f),
                            )
                            drawCircle(
                                color = colors.primary.copy(alpha = 0.09f * fade),
                                radius = rr,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = cells * 2.4f),
                            )
                            drawCircle(
                                color = colors.primary.copy(alpha = 0.16f * fade),
                                radius = rr,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = cells * 0.9f),
                            )
                            val n = ((6.2832f * rr / (cells * 1.9f)).toInt() + 14).coerceAtMost(420)
                            for (k in 0 until n) {
                                val a = (k + 0.7f * rnd(k * 41 + i * 733)) / n * 6.2832f
                                val rad = rr + (rnd(k * 89 + i * 23) - 0.35f) * cells * 3.2f
                                val gx = cx + kotlin.math.cos(a) * rad
                                val gy = cy + kotlin.math.sin(a) * rad
                                if (gx < 0f || gx > w || gy < 0f || gy > h) continue
                                if (rnd(k * 307 + i * 61) < 0.4f) continue
                                drawCircle(
                                    color = colors.primary.copy(alpha = (0.10f + 0.16f * rnd(k * 13 + i * 5)) * fade),
                                    radius = cells * (0.18f + 0.42f * rnd(k * 101 + i * 7)),
                                    center = Offset(gx, gy),
                                )
                            }
                        }
                    },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = (1f - wipe.value * 1.3f).coerceIn(0f, 1f) }
                        .safeDrawingPadding()
                        .padding(horizontal = 32.dp, vertical = 36.dp),
                    verticalArrangement = Arrangement.SpaceBetween,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(48.dp))
                        Box(
                            modifier = Modifier
                                .offset(x = (slide.value * -(screenWidthDp + 120)).dp)
                                .graphicsLayer {
                                    scaleX = settle.value
                                    scaleY = settle.value
                                    rotationZ = slide.value * -16f
                                }
                                .size(118.dp),
                        ) {
                            // flat shadow plate: far cheaper than an animated shadowElevation.
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .offset(y = 7.dp)
                                    .clip(RoundedCornerShape(38.dp))
                                    .background(Color.Black.copy(alpha = 0.10f)),
                            )
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(34.dp)),
                            ) {
                                iconBitmap?.let {
                                    Image(
                                        bitmap = it,
                                        contentDescription = null,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(30.dp))
                        Text(
                            "folia-xinxin",
                            color = colors.onSurface,
                            fontSize = 40.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.graphicsLayer {
                                alpha = reveal(0f)
                                translationY = (1f - reveal(0f)) * 18.dp.toPx()
                            },
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "每一首歌，都有落脚的地方。",
                            color = colors.onSurfaceVariant,
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.graphicsLayer {
                                alpha = reveal(0.10f)
                                translationY = (1f - reveal(0.10f)) * 18.dp.toPx()
                            },
                        )
                        Spacer(Modifier.height(40.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            introPoints.forEachIndexed { i, line ->
                                val a = reveal(0.24f + i * 0.16f)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.graphicsLayer {
                                        alpha = a
                                        translationY = (1f - a) * 22.dp.toPx()
                                    },
                                ) {
                                    Box(Modifier.size(6.dp).background(colors.primary, CircleShape))
                                    Text(line, color = colors.onSurface, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val fa = reveal(0.72f)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .graphicsLayer {
                                    alpha = fa * btnFade.value
                                    val shrink = 0.92f + 0.08f * btnFade.value
                                    scaleX = pressScale * shrink
                                    scaleY = pressScale * shrink
                                    translationY = (1f - fa) * 26.dp.toPx()
                                }
                                .background(colors.primary, RoundedCornerShape(50))
                                .clickable(
                                    interactionSource = pressSource,
                                    indication = null,
                                    enabled = fa > 0.9f && !leaving,
                                    role = Role.Button,
                                ) { leaving = true }
                                .padding(vertical = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("开始使用", color = colors.onPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        }
                        Text(
                            "没有网络，岛上也有歌。",
                            color = colors.onSurfaceVariant,
                            fontSize = 12.sp,
                            modifier = Modifier.fillMaxWidth().graphicsLayer { alpha = reveal(0.80f) * btnFade.value },
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}
