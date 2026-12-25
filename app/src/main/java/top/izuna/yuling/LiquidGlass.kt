package top.izuna.yuling

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import top.izuna.yuling.spatial.SpatialNative
import kotlin.math.roundToInt

/**
 * Rust-rendered liquid-glass overlay. One fixed 64 x 64 ARGB texture is reused for every pane
 * and stretched to its destination. The earlier aspect-bucketed texture recreated Bitmaps and
 * IntArrays and restarted the JNI loop every time a panel morphed to a new bucket; a fixed
 * texture keeps the updater alive across open/close animations with zero per-frame allocation.
 * CPU cost is one tiny JNI call per visible pane at 8 fps on API <= 31 (HarmonyOS 3 / MatePad
 * SE) and 12.5 fps elsewhere.
 */
private const val LIQUID_TEX = 64

@Composable
internal fun Modifier.liquidGlassSurface(
    enabled: Boolean,
    dark: Boolean,
    cornerRadiusPx: Float,
    seed: Float,
    neutral: Boolean = false,
): Modifier {
    if (!enabled) return this
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // neutral: 水滴镜片使用纯白高光，避免在浅色面板底部出现蓝色色散/暗边。
    val accent = if (neutral) 0xFFFFFF else MaterialTheme.colorScheme.primary.toArgb() and 0xFFFFFF
    val bitmap = remember { Bitmap.createBitmap(LIQUID_TEX, LIQUID_TEX, Bitmap.Config.ARGB_8888) }
    val pixels = remember { IntArray(LIQUID_TEX * LIQUID_TEX) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val tick = remember { mutableIntStateOf(0) }
    val startedAt = remember { System.nanoTime() }
    LaunchedEffect(enabled, dark, accent, neutral, bitmap, pixels, seed) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val interval = if (Build.VERSION.SDK_INT <= 31) 120L else 80L
            while (isActive) {
                val frameStart = System.nanoTime()
                val time = ((frameStart - startedAt) / 1_000_000_000.0).toFloat() + seed
                // The Rust kernel ignores radius for this light-only body; pass 0.
                if (SpatialNative.liquidGlassRender(pixels, LIQUID_TEX, LIQUID_TEX, 0f, time, dark, accent)) {
                    bitmap.setPixels(pixels, 0, LIQUID_TEX, 0, 0, LIQUID_TEX, LIQUID_TEX)
                    tick.intValue++
                }
                val spent = ((System.nanoTime() - frameStart) / 1_000_000L).toInt()
                delay((interval - spent).coerceAtLeast(8L))
            }
        }
    }
    return this.drawBehind {
        if (!enabled) return@drawBehind
        tick.intValue
        drawImage(
            image = image,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(LIQUID_TEX, LIQUID_TEX),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(
                size.width.roundToInt().coerceAtLeast(1),
                size.height.roundToInt().coerceAtLeast(1),
            ),
            filterQuality = FilterQuality.Low,
        )
    }
}
/**
 * Full-resolution mirror finish layered over the frosted/lensed backdrop and under the text.
 * It is a vector pass (no bitmap, no per-frame CPU work) and deliberately draws the things that
 * make a pane read as clear glass even over a plain white page:
 *  - a bright top gloss plus a diagonal window reflection across the pane;
 *  - one crisp white -> accent rim so the silhouette stays visible on light backgrounds;
 *  - a flat pane finish: no stacked outer contour, dispersion line or bottom thickness band.
 */
@Composable
internal fun Modifier.liquidGlassFinish(dark: Boolean, cornerRadiusPx: Float, neutral: Boolean = false): Modifier {
    // neutral: 水滴镜片专用，去掉右下角的强调色蓝光与蓝色描边，改为纯白镜面收边。
    val accent = if (neutral) Color.White else MaterialTheme.colorScheme.primary
    // 手机小屏上面板比例更大、边缘更少，高光/轮廓略提亮让玻璃层次更明确；平板保持原配比。
    val boost = if (LocalDeviceLayout.current == DeviceLayout.PHONE) 1.22f else 1f
    fun lit(alpha: Float) = (alpha * boost).coerceAtMost(.95f)
    return drawWithCache {
        if (size.width < 3f || size.height < 3f) {
            onDrawBehind { }
        } else {
            val w = size.width
            val h = size.height
            val rr = cornerRadiusPx.coerceIn(0f, minOf(w, h) * 0.5f)
            val clip = Path().apply {
                addRoundRect(RoundRect(Rect(0f, 0f, w, h), CornerRadius(rr, rr)))
            }
            val white = Color.White
            val gloss = Brush.verticalGradient(
                0f to white.copy(alpha = lit(if (dark) .16f else .34f)),
                0.10f to white.copy(alpha = lit(if (dark) .09f else .19f)),
                0.24f to white.copy(alpha = lit(if (dark) .025f else .05f)),
                0.36f to Color.Transparent,
                startY = 0f, endY = h,
            )
            val sheen = Brush.linearGradient(
                0.00f to Color.Transparent,
                0.15f to white.copy(alpha = lit(if (dark) .06f else .10f)),
                0.21f to white.copy(alpha = lit(if (dark) .20f else .38f)),
                0.25f to white.copy(alpha = lit(if (dark) .06f else .13f)),
                0.31f to Color.Transparent,
                0.43f to white.copy(alpha = lit(if (dark) .035f else .08f)),
                0.475f to white.copy(alpha = lit(if (dark) .11f else .22f)),
                0.515f to Color.Transparent,
                1f to Color.Transparent,
                start = Offset.Zero, end = Offset(w, h),
            )
            val accentGlow = if (neutral) {
                Brush.radialGradient(listOf(Color.Transparent, Color.Transparent), center = Offset.Zero, radius = 1f)
            } else {
                Brush.radialGradient(
                    listOf(
                        accent.copy(alpha = lit(if (dark) .14f else .09f)),
                        accent.copy(alpha = .02f),
                        Color.Transparent,
                    ),
                    center = Offset(w * .88f, h * .84f),
                    radius = maxOf(w, h) * .62f,
                )
            }
            // Flat finish: one crisp rim only. The earlier dark contour + chroma line + thick
            // rim stacked three outlines around the pane, which read as layered photo frames.
            val rimInset = 1.1.dp.toPx()
            val rimWidth = 1.35.dp.toPx().coerceAtMost(minOf(w, h) * .07f)
            val rimBrush = if (neutral) {
                Brush.linearGradient(
                    0.00f to white.copy(alpha = lit(if (dark) .74f else .90f)),
                    0.34f to white.copy(alpha = lit(if (dark) .26f else .46f)),
                    0.64f to white.copy(alpha = lit(if (dark) .08f else .12f)),
                    0.84f to white.copy(alpha = lit(if (dark) .26f else .42f)),
                    1.00f to white.copy(alpha = lit(if (dark) .46f else .62f)),
                    start = Offset.Zero, end = Offset(w, h),
                )
            } else {
                Brush.linearGradient(
                    0.00f to white.copy(alpha = lit(if (dark) .62f else .86f)),
                    0.32f to white.copy(alpha = lit(if (dark) .20f else .40f)),
                    0.56f to white.copy(alpha = lit(if (dark) .045f else .06f)),
                    0.82f to accent.copy(alpha = lit(if (dark) .28f else .32f)),
                    1.00f to accent.copy(alpha = lit(if (dark) .52f else .60f)),
                    start = Offset.Zero, end = Offset(w, h),
                )
            }
            onDrawBehind {
                clipPath(clip) {
                    drawRect(gloss)
                    drawRect(sheen)
                    drawRect(accentGlow)
                }
                // Single full-resolution white -> accent rim. No extra contour or dispersion
                // stroke: the silhouette stays a flat sheet of glass, not a stacked frame.
                drawRoundRect(
                    brush = rimBrush,
                    topLeft = Offset(rimInset, rimInset),
                    size = Size((w - rimInset * 2f).coerceAtLeast(0f), (h - rimInset * 2f).coerceAtLeast(0f)),
                    cornerRadius = CornerRadius((rr - rimInset).coerceAtLeast(0f), (rr - rimInset).coerceAtLeast(0f)),
                    style = Stroke(rimWidth),
                )
            }
        }
    }
}
