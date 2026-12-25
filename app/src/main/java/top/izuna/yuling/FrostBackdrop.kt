package top.izuna.yuling

import androidx.compose.material3.MaterialTheme
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class LegacyBlur(val bitmap: ImageBitmap, val sourceWidth: Int, val sourceHeight: Int)

/**
 * Compose adaptation of SalamPlayer's ordinary frost path:
 * ProgressiveBlurSourceCache retains the display list, ProgressiveBottomBlurRenderer
 * limits sampling to the strip + overscan at 0.5 scale, and HardwareRendererCompat
 * applies a CLAMP Gaussian blur. No liquid-glass shader or CPU bitmap readback.
 */
internal class FrostBackdrop(val source: GraphicsLayer) {
    var position by mutableStateOf(Offset.Zero)
    val revision = mutableLongStateOf(0L)
    var recorded = false
    private var readers by mutableIntStateOf(0)
    private var lastCaptureNanos = 0L
    private var lastPublishedNanos = 0L
    @Volatile var live = true
    val needed get() = readers > 0
    // API 26–30 的两档真实底图：液态玻璃开启时接近清晰（1/2 采样 + 轻雾），
    // 关闭时才是原版高斯毛玻璃（1/8 采样 + 重模糊）。两者共用同一次页面快照。
    var legacyLensBlur by mutableStateOf<LegacyBlur?>(null)
        private set
    var legacyFrostBlur by mutableStateOf<LegacyBlur?>(null)
        private set
    val legacyReady get() = legacyLensBlur != null && legacyFrostBlur != null
    private var lastLegacyCaptureNanos = 0L
    private var legacyCaptureBusy = false
    private val captureIntervalNanos = when {
        Build.VERSION.SDK_INT >= 32 -> 100_000_000L
        Build.VERSION.SDK_INT == 31 -> 150_000_000L
        else -> 450_000_000L
    }

    @Composable
    fun observe() {
        DisposableEffect(this) {
            readers++
            onDispose { readers-- }
        }
    }

    /** True when the source should be snapshotted for the glass panes (6.7 fps on API 31). */
    fun shouldCapture(now: Long = System.nanoTime()): Boolean {
        if (!live || !needed) return false
        if (lastCaptureNanos != 0L && now - lastCaptureNanos < captureIntervalNanos) return false
        lastCaptureNanos = now
        return true
    }

    fun markCaptured() {
        // Publishing from source drawing must not make that drawing observe its own clock.
        Snapshot.withoutReadObservation { revision.longValue += 1 }
    }

    /**
     * Android 12 以下没有 RenderEffect，用 GraphicsLayer 页面快照 + CPU 盒式模糊生成两档真实底图：
     * - 液态玻璃开：1/2 采样、1 轮 radius=1 轻雾，背景文字仍可辨认，靠染色/压暗/镜面高光出玻璃感；
     * - 液态玻璃关：1/8 采样、3 轮 radius=7 重高斯毛玻璃，挡住背景文字。
     * 两档共用一次快照，约每 500ms 刷新一次并在 Default 线程计算，避免拖慢老设备主线程。
     */
    suspend fun refreshLegacyBlur() {
        if (Build.VERSION.SDK_INT >= 31) return
        if (legacyCaptureBusy || !live || !needed || !recorded || source.isReleased) return
        val now = System.nanoTime()
        if (lastLegacyCaptureNanos != 0L && now - lastLegacyCaptureNanos < 500_000_000L) return
        lastLegacyCaptureNanos = now
        legacyCaptureBusy = true
        try {
            val shot = runCatching { source.toImageBitmap() }.getOrNull() ?: return
            val sw = shot.width
            val sh = shot.height
            if (sw <= 0 || sh <= 0) return
            val pair = withContext(Dispatchers.Default) {
                runCatching {
                    val sourceBitmap = shot.asAndroidBitmap()
                    val software = if (sourceBitmap.config == Bitmap.Config.HARDWARE) {
                        sourceBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    } else sourceBitmap
                    try {
                        val lens = scaleBitmap(software, sw, sh, 0.5f).let { boxBlur(it, 1, passes = 1) }
                        val frost = scaleBitmap(software, sw, sh, 0.125f).let { boxBlur(it, 7, passes = 3) }
                        lens to frost
                    } finally {
                        if (software !== sourceBitmap) software.recycle()
                        if (!sourceBitmap.isRecycled) sourceBitmap.recycle()
                    }
                }.getOrNull()
            } ?: return
            legacyLensBlur = LegacyBlur(pair.first.asImageBitmap(), sw, sh)
            legacyFrostBlur = LegacyBlur(pair.second.asImageBitmap(), sw, sh)
        } finally {
            legacyCaptureBusy = false
        }
    }

    /** Kept for spatial-wall/lyrics surfaces that publish their own presented frames. */
    fun sourceFramePresented() {
        if (!live || !needed) return
        val now = System.nanoTime()
        if (lastPublishedNanos != 0L && now - lastPublishedNanos < 100_000_000L) return
        lastPublishedNanos = now
        markCaptured()
    }
}

@Composable
internal fun rememberFrostBackdrop(): FrostBackdrop {
    val source = rememberGraphicsLayer()
    return remember(source) { FrostBackdrop(source) }
}

/** Keep the source and frosted player as siblings, so no previous glass enters the source. */
internal fun Modifier.frostSource(backdrop: FrostBackdrop, enabled: Boolean = true): Modifier {
    if (Build.VERSION.SDK_INT < 26) return this
    val layered = if (enabled) {
        graphicsLayer().onGloballyPositioned { backdrop.position = it.positionInRoot() }
    } else {
        this
    }
    return layered.drawWithContent {
        if (enabled && backdrop.needed && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
            if (backdrop.shouldCapture()) {
                // Only snapshot the page at ~6.7 fps on API 31. Between snapshots draw the page
                // straight to the window; re-recording a full-screen display list every frame
                // (as the old path did even though revisions were throttled) was wasted work.
                backdrop.source.record { this@drawWithContent.drawContent() }
                backdrop.recorded = true
                backdrop.markCaptured()
            }
            // 不能在这里 drawLayer(source)：源录制层与内容同帧绘制，回放上一帧会让快速滚动时画面抖动。
            drawContent()
        } else {
            backdrop.recorded = false
            drawContent()
        }
    }
}

/** Draw the blurred neighborhood at [zoom] around [center] (in filtered-layer sample pixels). */
private fun DrawScope.drawBlurredBackdrop(
    filtered: GraphicsLayer,
    overscan: Float,
    sx: Float,
    sy: Float,
    zoom: Float,
    center: Offset,
) {
    translate(-overscan, -overscan) {
        scale(1f / sx, 1f / sy, Offset.Zero) {
            if (zoom > 1.0001f) {
                scale(zoom, zoom, center) { drawLayer(filtered) }
            } else {
                drawLayer(filtered)
            }
        }
    }
}


/** Draw a pre-blurred, downscaled full-page snapshot into the panel's overscanned neighborhood. */
private fun DrawScope.drawLegacyBlur(
    blur: LegacyBlur,
    relative: Offset,
    overscan: Float,
    width: Float,
    height: Float,
) {
    val bmp = blur.bitmap
    val sourceW = blur.sourceWidth.toFloat()
    val sourceH = blur.sourceHeight.toFloat()
    if (sourceW <= 0f || sourceH <= 0f) return
    val fx = bmp.width / sourceW
    val fy = bmp.height / sourceH
    val reqLeft = relative.x - overscan
    val reqTop = relative.y - overscan
    val visLeft = maxOf(0f, reqLeft)
    val visTop = maxOf(0f, reqTop)
    val visRight = minOf(sourceW, reqLeft + width)
    val visBottom = minOf(sourceH, reqTop + height)
    if (visRight <= visLeft || visBottom <= visTop) return
    val srcLeft = (visLeft * fx).roundToInt().coerceIn(0, bmp.width - 1)
    val srcTop = (visTop * fy).roundToInt().coerceIn(0, bmp.height - 1)
    val srcRight = (visRight * fx).roundToInt().coerceIn(srcLeft + 1, bmp.width)
    val srcBottom = (visBottom * fy).roundToInt().coerceIn(srcTop + 1, bmp.height)
    val dstLeft = (-overscan + (visLeft - reqLeft)).roundToInt()
    val dstTop = (-overscan + (visTop - reqTop)).roundToInt()
    val dstW = (visRight - visLeft).roundToInt().coerceAtLeast(1)
    val dstH = (visBottom - visTop).roundToInt().coerceAtLeast(1)
    drawImage(
        image = bmp,
        srcOffset = IntOffset(srcLeft, srcTop),
        srcSize = IntSize(srcRight - srcLeft, srcBottom - srcTop),
        dstOffset = IntOffset(dstLeft, dstTop),
        dstSize = IntSize(dstW, dstH),
        filterQuality = FilterQuality.Low,
    )
}

private fun scaleBitmap(src: Bitmap, sw: Int, sh: Int, factor: Float): Bitmap {
    val tw = (sw * factor).roundToInt().coerceAtLeast(1)
    val th = (sh * factor).roundToInt().coerceAtLeast(1)
    val small = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(small)
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(src, null, android.graphics.Rect(0, 0, tw, th), paint)
    return small
}

private fun boxBlur(src: Bitmap, radius: Int, passes: Int = 3): Bitmap {
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val temp = IntArray(w * h)
    repeat(passes) {
        blurPass(pixels, temp, w, h, radius, horizontal = true)
        blurPass(temp, pixels, w, h, radius, horizontal = false)
    }
    src.recycle()
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        it.setPixels(pixels, 0, w, 0, 0, w, h)
    }
}

private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, radius: Int, horizontal: Boolean) {
    val span = radius * 2 + 1
    val outer = if (horizontal) h else w
    val inner = if (horizontal) w else h
    for (o in 0 until outer) {
        var sa = 0; var sr = 0; var sg = 0; var sb = 0
        fun offset(i: Int) = if (horizontal) o * w + i else i * w + o
        for (i in -radius..radius) {
            val p = src[offset(i.coerceIn(0, inner - 1))]
            sa += (p ushr 24) and 0xff
            sr += (p ushr 16) and 0xff
            sg += (p ushr 8) and 0xff
            sb += p and 0xff
        }
        for (i in 0 until inner) {
            dst[offset(i)] = ((sa / span) shl 24) or ((sr / span) shl 16) or ((sg / span) shl 8) or (sb / span)
            val out = src[offset((i - radius).coerceIn(0, inner - 1))]
            val inn = src[offset((i + radius + 1).coerceIn(0, inner - 1))]
            sa += ((inn ushr 24) and 0xff) - ((out ushr 24) and 0xff)
            sr += ((inn ushr 16) and 0xff) - ((out ushr 16) and 0xff)
            sg += ((inn ushr 8) and 0xff) - ((out ushr 8) and 0xff)
            sb += (inn and 0xff) - (out and 0xff)
        }
    }
}

/**
 * [lens] switches the glass to liquid-glass optics: a clear 1.4 dp blur and a light
 * translucent tint over the dimmed page. The pane is optically flat: no nested edge
 * magnification or duplicated backdrop pass, which used to slice background text into stepped
 * ghost copies along the border and made the pane read as stacked photo frames. The specular
 * sheen and a single crisp rim live in [liquidGlassFinish]. [refracting] is kept for source
 * compatibility; the flat lens needs no extra edge passes while morphing.
 */
@Composable
internal fun Modifier.frostedBackdrop(
    backdrop: FrostBackdrop,
    dark: Boolean,
    lens: Boolean = false,
    cornerRadiusPx: Float = 0f,
    refracting: Boolean = true,
    // 水滴镜片：受按压/速度驱动放大背景采样，形成轻微的水珠凸透镜折射；面板默认 1f 保持平面。
    lensZoom: Float = 1f,
): Modifier {
    backdrop.observe()
    val filtered = rememberGraphicsLayer()
    var position by remember { mutableStateOf(Offset.Zero) }
    val ground = MaterialTheme.colorScheme.background
    // Liquid glass stays genuinely transparent: only a light tint and a slight darkening so the
    // page behind remains readable through the glass instead of turning into an opaque card.
    // Match the density of the 18 % page scrim: the pane must show the same dimmed page behind
    // it as its surroundings, otherwise a pane over a blank area reads as an opaque white card.
    val phone = LocalDeviceLayout.current == DeviceLayout.PHONE
    // 平板沿用用户认可的清晰通透配方；手机屏幕小、面板几乎满屏且容易被歌词穿透，
    // 增加少量面纱（tint + shade）与 2.4dp 去噪模糊，保证前景文字可读、玻璃仍有层次。
    val tint = MaterialTheme.colorScheme.surfaceContainer.copy(
        alpha = when {
            // 关闭液态玻璃（普通毛玻璃）：手机面板接近全屏，底色略加厚，避免背景文字透出。
            !lens -> if (phone) (if (dark) .76f else .68f) else (if (dark) .70f else .63f)
            phone -> if (dark) .12f else .18f
            else -> if (dark) .03f else .02f
        }
    )
    val shade = Color.Black.copy(
        alpha = when {
            !lens -> 0f
            phone -> if (dark) .26f else .10f
            else -> if (dark) .14f else .11f
        }
    )
    // Android 12 以下没有 RenderEffect 背景模糊，无法真正采样并模糊下层页面。
    // 这时如果仍用半透明底色（尤其关闭液态玻璃时的 82%），底下的文字会直接清晰透出。
    // 对低版本设备改用高不透明度的毛玻璃回退：关闭液态玻璃时接近实底，
    // 开启液态玻璃时也压住背景文字，避免文字与面板内容重叠。
    val hardwareBlurSupported = Build.VERSION.SDK_INT >= 31
    if (!hardwareBlurSupported) {
        LaunchedEffect(backdrop) {
            while (isActive) {
                if (backdrop.needed) backdrop.refreshLegacyBlur()
                delay(if (backdrop.legacyReady) 450 else 90)
            }
        }
    }
    val fallback = MaterialTheme.colorScheme.surfaceContainer.copy(
        alpha = when {
            !hardwareBlurSupported && !lens -> if (phone) .985f else .975f
            !hardwareBlurSupported -> if (phone) .96f else .94f
            lens -> if (phone) .48f else .34f
            else -> .82f
        }
    )
    return onGloballyPositioned { position = it.positionInRoot() }.drawWithCache {
        // Clear lens: only a hair of blur so reflected background text stays legible. The
        // neighborhood is captured at 75 % instead of half resolution; the old 50 % + 4 dp blur
        // made the text behind the glass look visibly out of focus on device.
        // 液态玻璃：平板 1.4dp / 手机 2.4dp 清晰薄雾；关闭液态玻璃：恢复原版高斯毛玻璃，
        // 手机面板更大更满，模糊半径加厚到 28dp，确保背景文字不会清晰透出。
        val blurRadius = (if (lens) (if (phone) 2.4.dp else 1.4.dp) else (if (phone) 28.dp else 20.dp)).toPx()
        val overscan = maxOf(28.dp.toPx(), blurRadius * 2.5f)
        val width = size.width + overscan * 2
        val height = size.height + overscan * 2
        val sampleScale = .75f
        val sample = IntSize(maxOf(1, (width * sampleScale).roundToInt()), maxOf(1, (height * sampleScale).roundToInt()))
        val sx = sample.width / width
        val sy = sample.height / height
        val relative = position - backdrop.position
        val supported = hardwareBlurSupported
        if (supported) filtered.renderEffect = BlurEffect(blurRadius * minOf(sx, sy), blurRadius * minOf(sx, sy), TileMode.Clamp)
        val glassW = size.width
        val glassH = size.height
        val lensCenter = Offset((overscan + glassW * 0.5f) * sx, (overscan + glassH * 0.5f) * sy)
        var recordedRevision = Long.MIN_VALUE
        onDrawWithContent {
            val revision = backdrop.revision.longValue
            // 液态玻璃开启时只走轻雾，保留底层内容可辨认；关闭时才用重高斯毛玻璃。
            val legacy = if (lens) backdrop.legacyLensBlur else backdrop.legacyFrostBlur
            if (supported && backdrop.live && backdrop.recorded && !backdrop.source.isReleased && drawContext.canvas.nativeCanvas.isHardwareAccelerated) {
                if (recordedRevision != revision) {
                    // This offscreen target is only the pill's neighborhood, never the screen.
                    filtered.record(size = sample) {
                        drawRect(ground)
                        scale(sx, sy, Offset.Zero) {
                            translate(overscan - relative.x, overscan - relative.y) {
                                drawLayer(backdrop.source)
                            }
                        }
                    }
                    recordedRevision = revision
                }
                // Flat lens: one blurred pass only. Multi-ring magnification created staircase ghosts.
                // 水滴控件会传入 1f–1.15f 的 lensZoom，让镜片下的背景像隔着水珠一样轻轻放大。
                drawBlurredBackdrop(filtered, overscan, sx, sy, lensZoom.coerceIn(0.9f, 1.22f), lensCenter)
                drawRect(shade)
                drawRect(tint)
            } else if (!supported && legacy != null) {
                // Android 12 以下：真实快照 + 与高版本相同的玻璃染色/压暗；开启液态玻璃用轻雾底图，
                // 关闭时用重模糊底图，不再把开启液态玻璃也糊成一团。
                drawRect(ground)
                drawLegacyBlur(legacy, relative, overscan, width, height)
                drawRect(shade)
                drawRect(tint)
            } else {
                drawRect(fallback)
            }
            // Player text, artwork and controls are drawn after the frost, at full resolution.
            drawContent()
        }
    }
}
