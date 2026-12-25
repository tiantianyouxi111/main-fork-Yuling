package top.izuna.yuling

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.izuna.yuling.spatial.sceneInk
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/**
 * 液态玻璃「水滴」控件（参考 yinzige/liquid-glass 的光学镜片与 Kyant0/AndroidLiquidGlass 的
 * 速度形变思路，用 Compose 重新实现，不引入外部依赖）：
 *  - 按下时镜片抬起、轻微放大，并通过 [FrostBackdrop] 放大水珠下的背景；
 *  - 跟手拖动时按速度沿运动方向拉长、垂直方向压扁，边缘保留弹性阻尼；
 *  - 水滴后方跟着一个欠阻尼的「拖尾水珠」，主水滴与拖尾之间用收腰的液态水桥连成一体，
 *    停手或吸附后拖尾被重新吸回主水滴；
 *  - 滑到新的选项时触发一次衰减的水波抖动（轻微缩放 + 摆动 + 位移）；
 *  - 镜片叠层使用中性银白玻璃：不再有强调色蓝边/蓝色水光，只保留纯白高光与水桥折射。
 *
 * 设置左侧栏目用竖向 [LiquidGlassSectionRail]，设备布局/资料库界面用横向 [LiquidGlassSegmentedControl]。
 */

private const val DROP_STIFFNESS = 430f
private const val DROP_DAMPING = 24f
private const val DROP_EDGE_LIMIT = 0.16f
private const val TRAIL_MAX_SEPARATION = 1.05f
private const val TRAIL_STIFFNESS = 62f
private const val TRAIL_DAMPING = 11.5f
private const val WOBBLE_DURATION = 0.62f
private const val WOBBLE_FREQ = 8.5f
private const val BRIDGE_ALONG_STRETCH = 0.14f
private const val BRIDGE_CROSS_STRETCH = 0.06f

private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t.coerceIn(0f, 1f)

private fun alongScale(stretch: Float): Float = 1f + BRIDGE_ALONG_STRETCH * stretch

private fun crossScale(stretch: Float): Float = 1f - BRIDGE_CROSS_STRETCH * stretch

private fun rubberBand(raw: Float, first: Float, last: Float): Float {
    return when {
        raw < first -> first - DROP_EDGE_LIMIT * (first - raw) / (DROP_EDGE_LIMIT * 1.8f + (first - raw))
        raw > last -> last + DROP_EDGE_LIMIT * (raw - last) / (DROP_EDGE_LIMIT * 1.8f + (raw - last))
        else -> raw
    }
}

private fun tickHaptic(view: View) {
    val code = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
    view.performHapticFeedback(code)
}

private fun CoroutineScope.launchDropSpring(
    initial: () -> Float,
    target: Float,
    initialVelocity: Float,
    stiffness: Float,
    damping: Float,
    onFrame: (Float) -> Unit,
    onArrive: (() -> Unit)? = null,
): Job {
    return launch {
        var x = initial()
        var v = initialVelocity
        var arrived = false
        var last = withFrameNanos { it }
        while (isActive) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            last = now
            val accel = -stiffness * (x - target) - damping * v
            v += accel * dt
            x += v * dt
            onFrame(x)
            if (!arrived && onArrive != null && abs(x - target) < 0.09f) {
                arrived = true
                onArrive()
            }
            if (abs(x - target) < 0.0012f && abs(v) < 0.012f) {
                onFrame(target)
                if (!arrived && onArrive != null) {
                    arrived = true
                    onArrive()
                }
                break
            }
        }
    }
}

/** 自定义 Path 裁剪形状：让液态水桥图层能被剪成「拖尾水珠 + 收腰水桥」轮廓。 */
private class PathShape(private val path: Path) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        return Outline.Generic(path)
    }
}

private class BridgeGeometry(
    val path: Path,
    val tailCenterAlong: Float,
    val tailHalfAlong: Float,
    val tailHalfCross: Float,
)

/**
 * 构造主水滴与拖尾之间的液态连接体。
 * 坐标：along 是运动方向（竖向栏目为 y，横向胶囊为 x），cross 是垂直于运动方向的坐标。
 * 主水滴和拖尾都是圆角胶囊；中间用三次贝塞尔收腰连接，距离越远腰越细、拖尾越小。
 */
private fun buildLiquidBridgePath(
    vertical: Boolean,
    headAlong: Float,
    tailAlong: Float,
    headAlongHalf: Float,
    headCrossHalf: Float,
    crossCenter: Float,
): BridgeGeometry? {
    val sepPx = abs(headAlong - tailAlong)
    if (sepPx < 0.5f || headAlongHalf <= 0f || headCrossHalf <= 0f) return null
    val direction = sign(headAlong - tailAlong)
    if (direction == 0f) return null

    val t = (sepPx / (headAlongHalf * 2.7f)).coerceIn(0f, 1f)
    val tailScale = mix(0.70f, 0.38f, t)
    val tailHalfCross = headCrossHalf * tailScale
    val tailHalfAlong = headAlongHalf * tailScale * 0.95f

    // 头部连接点略微缩进主水滴（约 12% 圆角半径），这样不会被看到接缝。
    val uA = sepPx - headAlongHalf + headCrossHalf * 0.12f
    val wA = headCrossHalf * 0.46f
    val uB = tailHalfAlong * 0.55f
    val wB = tailHalfCross * 0.80f

    val neckHalf = tailHalfCross * mix(0.72f, 0.30f, t)
    val c1u = mix(uA, uB, 0.32f)
    val c2u = mix(uA, uB, 0.68f)
    val c1w = mix(wA, neckHalf, 0.82f)
    val c2w = mix(wB, neckHalf, 0.82f)

    fun pt(alongOffset: Float, crossOffset: Float): Offset {
        val along = tailAlong + direction * alongOffset
        val cross = crossCenter + crossOffset
        return if (vertical) Offset(cross, along) else Offset(along, cross)
    }

    val aL = pt(uA, -wA)
    val aR = pt(uA, wA)
    val bL = pt(uB, -wB)
    val bR = pt(uB, wB)
    val c1L = pt(c1u, -c1w)
    val c1R = pt(c1u, c1w)
    val c2L = pt(c2u, -c2w)
    val c2R = pt(c2u, c2w)

    val bridge = Path().apply {
        moveTo(aL.x, aL.y)
        cubicTo(c1L.x, c1L.y, c2L.x, c2L.y, bL.x, bL.y)
        lineTo(bR.x, bR.y)
        cubicTo(c2R.x, c2R.y, c1R.x, c1R.y, aR.x, aR.y)
        close()
    }
    val tailRect = if (vertical) {
        Rect(
            left = crossCenter - tailHalfCross,
            top = tailAlong - tailHalfAlong,
            right = crossCenter + tailHalfCross,
            bottom = tailAlong + tailHalfAlong,
        )
    } else {
        Rect(
            left = tailAlong - tailHalfAlong,
            top = crossCenter - tailHalfCross,
            right = tailAlong + tailHalfAlong,
            bottom = crossCenter + tailHalfCross,
        )
    }
    val tailRadius = minOf(tailHalfCross, tailHalfAlong)
    val tail = Path().apply {
        addRoundRect(RoundRect(tailRect, CornerRadius(tailRadius, tailRadius)))
    }
    val union = Path.combine(PathOperation.Union, tail, bridge)
    return BridgeGeometry(union, tailAlong, tailHalfAlong, tailHalfCross)
}

private fun DrawScope.drawBridgeShadow(
    geometry: BridgeGeometry,
    dark: Boolean,
    alphaScale: Float = 1f,
) {
    val alpha = (if (dark) 0.17f else 0.075f) * alphaScale.coerceIn(0f, 1f)
    if (alpha <= 0.001f) return
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(0f, 1.8.dp.toPx())
    drawPath(
        path = geometry.path,
        color = Color.Black.copy(alpha = alpha),
    )
    canvas.restore()
}

/**
 * 液态水桥图层：只有主水滴和拖尾拉开距离时才出现。
 * 用 FrostBackdrop 的真实磨砂玻璃（同样采样设置面板后的页面）+ 纯白边缘与拖尾高光渲染，
 * 因此水桥与主水滴材质一致；滑近后淡出并被主水滴重新吸收。
 */
@Composable
private fun BoxScope.LiquidBridgeLayer(
    vertical: Boolean,
    dark: Boolean,
    frost: FrostBackdrop?,
    liquid: Boolean,
    press: Float,
    stretch: Float,
    softness: () -> Float,
    headAlong: () -> Float,
    tailAlong: () -> Float,
    headAlongLen: () -> Float,
    headCrossLen: () -> Float,
    crossCenter: () -> Float,
) {
    val head = headAlong()
    val tail = tailAlong()
    val sep = abs(head - tail)
    if (sep < 0.6f) return
    val geometry = buildLiquidBridgePath(
        vertical = vertical,
        headAlong = head,
        tailAlong = tail,
        headAlongHalf = headAlongLen() * alongScale(stretch) * 0.5f,
        headCrossHalf = headCrossLen() * crossScale(stretch) * 0.5f,
        crossCenter = crossCenter(),
    ) ?: return
    val density = LocalDensity.current
    val fade = with(density) { ((sep - 0.6f) / 5.dp.toPx()).coerceIn(0f, 1f) }
    if (fade <= 0f) return
    val path = geometry.path
    // 滑动阶段（softness→1）只显示指尖处的小水珠，水桥与拖尾水珠完全隐藏；
    // 到达新选项后 softness 回落，水桥层才重新可用（此时首尾已收拢，基本不可见）。
    Box(
        Modifier
            .matchParentSize()
            .graphicsLayer {
                alpha = fade * (1f - softness().coerceIn(0f, 1f))
            }
            .clip(PathShape(path)),
    ) {
        if (liquid && frost != null) {
            Box(
                Modifier.matchParentSize().frostedBackdrop(
                    backdrop = frost,
                    dark = dark,
                    lens = true,
                    cornerRadiusPx = 0f,
                )
            )
        }
        Canvas(Modifier.matchParentSize()) {
            // 中性水膜：只有白色高光与阴影，不使用强调色蓝。
            drawPath(path, Color.White.copy(alpha = (if (dark) 0.09f else 0.22f) + 0.04f * press))
            drawPath(
                path = path,
                color = Color.White.copy(alpha = (if (dark) 0.38f else 0.68f) + 0.12f * press),
                style = Stroke((1.1f + 0.45f * press).dp.toPx()),
            )
            val cCenter = crossCenter()
            val glintAlong = geometry.tailCenterAlong - geometry.tailHalfAlong * 0.20f
            val glintCross = cCenter - geometry.tailHalfCross * 0.22f
            val glintCenter = if (vertical) Offset(glintCross, glintAlong) else Offset(glintAlong, glintCross)
            val halfW = if (vertical) geometry.tailHalfCross * 0.58f else geometry.tailHalfAlong * 0.52f
            val halfH = if (vertical) geometry.tailHalfAlong * 0.46f else geometry.tailHalfCross * 0.56f
            drawOval(
                color = Color.White.copy(alpha = (if (dark) 0.30f else 0.58f) + 0.12f * press),
                topLeft = Offset(glintCenter.x - halfW, glintCenter.y - halfH),
                size = Size(halfW * 2f, halfH * 2f),
            )
        }
    }
}

/**
 * 竖向设置栏目：手指在「声音 / 播放 / 主页 …」之间滑动时，水滴镜片跟手移动、拖尾形成连体水桥，
 * 松手后吸附并在到达新选项时轻微抖动。外层 [CornerBubble] 是 verticalScroll；本控件在 Initial pass
 * 处理并消费指针，避免边滑栏目边滚页面。
 */
@Composable
internal fun LiquidGlassSectionRail(
    sections: List<Pair<String, String>>,
    selectedId: String,
    dark: Boolean,
    frost: FrostBackdrop?,
    phone: Boolean,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (sections.isEmpty()) return
    val app = FoliaApp.from(LocalContext.current)
    app.appearanceVersion
    val liquid = app.displaySettings.liquidGlassEnabled
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val itemH = if (phone) 38.dp else 44.dp
    val gap = if (phone) 4.dp else 6.dp
    val railW = if (phone) 58.dp else 72.dp
    val totalH = itemH * sections.size + gap * (sections.size - 1)
    val lastIndex = sections.size - 1
    val selectedIndex = sections.indexOfFirst { it.first == selectedId }.coerceAtLeast(0)

    // 关闭液态玻璃：恢复原版平面栏目标签，不绘制水滴/拖尾/水桥，也不拦截页面滚动。
    if (!liquid) {
        Column(
            modifier.width(railW).height(totalH).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            sections.forEach { (id, label) ->
                val active = id == selectedId
                val source = remember(id) { MutableInteractionSource() }
                val itemShape = RoundedCornerShape(if (phone) 12.dp else 14.dp)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(itemH)
                        .clip(itemShape)
                        .background(if (active) accent.copy(alpha = 0.13f) else Color.Transparent)
                        .semantics {
                            role = Role.Tab
                            selected = active
                            contentDescription = label
                        }
                        .springPress()
                        .clickable(interactionSource = source, indication = null, role = Role.Tab) {
                            if (id != selectedId) onSelect(id)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (active) accent else ink.copy(alpha = 0.62f),
                        fontSize = if (phone) 13.sp else 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        lineHeight = if (phone) 18.sp else 20.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        return
    }

    val itemHPx = with(density) { itemH.toPx() }
    val pitchPx = with(density) { (itemH + gap).toPx() }
    val railWPx = with(density) { railW.toPx() }
    val restW = railWPx - with(density) { 10.dp.toPx() }
    val restH = itemHPx - with(density) { 4.dp.toPx() }
    val liftW = railWPx - with(density) { 2.dp.toPx() }
    val liftH = itemHPx + with(density) { 4.dp.toPx() }
    val wobbleShiftPx = with(density) { 0.65.dp.toPx() }

    var indicator by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var trail by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var pressed by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    var wobble by remember { mutableFloatStateOf(0f) }
    var wobbleTrigger by remember { mutableIntStateOf(0) }
    var ripple by remember { mutableFloatStateOf(1f) }
    var springJob by remember { mutableStateOf<Job?>(null) }
    val press by animateFloatAsState(
        targetValue = if (pressed || dragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 520f),
        label = "railDropletLift",
    )
    val focusIndex by remember(lastIndex) {
        derivedStateOf { indicator.roundToInt().coerceIn(0, lastIndex) }
    }
    val trailIndex by remember(lastIndex) {
        derivedStateOf { trail.roundToInt().coerceIn(0, lastIndex) }
    }
    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentSelect by rememberUpdatedState(onSelect)
    val currentSections by rememberUpdatedState(sections)

    fun indexAt(y: Float): Float = ((y - itemHPx * 0.5f) / pitchPx).coerceIn(-0.75f, lastIndex + 0.75f)

    fun cancelSpring() {
        springJob?.cancel()
    }

    fun springTo(
        target: Float,
        velocity: Float = 0f,
        stiffness: Float = DROP_STIFFNESS,
        damping: Float = DROP_DAMPING,
        arrive: (() -> Unit)? = null,
    ) {
        cancelSpring()
        springJob = scope.launchDropSpring(
            initial = { indicator },
            target = target,
            initialVelocity = velocity,
            stiffness = stiffness,
            damping = damping,
            onFrame = { indicator = it },
            onArrive = arrive,
        )
    }

    // 外部切换栏目（重置设置/无障碍点击）时同步水滴位置；自己松手触发的吸附不会重复启动。
    LaunchedEffect(selectedIndex) {
        if (!pressed && !dragging && springJob?.isActive != true && abs(indicator - selectedIndex) > 0.002f) {
            springTo(selectedIndex.toFloat(), arrive = { wobbleTrigger++ })
        }
    }

    // 速度拉长 + 拖尾水珠弹簧 + 到达时的轻微抖动 + 涟漪推进。
    LaunchedEffect(Unit) {
        var prev = indicator
        var smoothVelocity = 0f
        var trailVelocity = 0f
        var lastWobbleTrigger = wobbleTrigger
        var wobbleClock = WOBBLE_DURATION + 1f
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            last = now
            val current = indicator
            val instant = (current - prev) / dt
            prev = current
            smoothVelocity += (instant - smoothVelocity) * (1f - exp(-dt * 14f))
            val targetStretch = (abs(smoothVelocity) * 0.085f).coerceIn(0f, 1f)
            val nextStretch = stretch + (targetStretch - stretch) * (1f - exp(-dt * 12f))
            if (abs(nextStretch - stretch) > 0.001f) stretch = nextStretch
            else if (targetStretch < 0.001f && stretch < 0.004f && stretch != 0f) stretch = 0f

            // 拖尾水珠：滞后跟随主水滴；限制最大间距，避免长距离点击时拖出过长的尾巴。
            val gap = current - trail
            if (abs(gap) > TRAIL_MAX_SEPARATION) {
                trail = current - sign(gap) * TRAIL_MAX_SEPARATION
                trailVelocity = 0f
            } else {
                val trailAccel = (current - trail) * TRAIL_STIFFNESS - trailVelocity * TRAIL_DAMPING
                trailVelocity += trailAccel * dt
                trail += trailVelocity * dt
                if (abs(current - trail) < 0.0018f && abs(trailVelocity) < 0.008f) {
                    if (trail != current) trail = current
                    trailVelocity = 0f
                }
            }

            // 到达新选项后的衰减水波抖动：约 8.5Hz、0.62s 内快速消失。
            if (wobbleTrigger != lastWobbleTrigger) {
                lastWobbleTrigger = wobbleTrigger
                wobbleClock = 0f
            }
            if (wobbleClock < WOBBLE_DURATION) {
                wobbleClock += dt
                val remain = (1f - wobbleClock / WOBBLE_DURATION).coerceIn(0f, 1f)
                val env = exp(-wobbleClock * 7.4f) * remain
                val nextWobble = sin(wobbleClock * 2f * PI.toFloat() * WOBBLE_FREQ) * env
                if (abs(nextWobble) > 0.001f) wobble = nextWobble
                else if (wobble != 0f) wobble = 0f
            } else if (wobble != 0f) {
                wobble = 0f
            }

            if (ripple < 1f) ripple = (ripple + dt / 0.55f).coerceAtMost(1f)
        }
    }

    DisposableEffect(Unit) {
        onDispose { springJob?.cancel() }
    }

    Box(
        modifier
            .width(railW)
            .height(totalH)
            .selectableGroup()
            .pointerInput(sections, pitchPx, itemHPx) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    cancelSpring()
                    val startY = down.position.y
                    val downIndex = indexAt(startY).roundToInt().coerceIn(0, lastIndex)
                    pressed = true
                    ripple = 0f
                    var dragStarted = false
                    var lastTick = downIndex
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    // 手指按在任意栏目上时，镜片先"抬起"滑到指下的栏目，再跟手拖动。
                    springTo(downIndex.toFloat(), stiffness = 520f, damping = 30f)
                    var handledUp = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) {
                                val target = if (dragStarted) {
                                    rubberBand(indexAt(change.position.y), 0f, lastIndex.toFloat()).roundToInt().coerceIn(0, lastIndex)
                                } else downIndex
                                val vy = tracker.calculateVelocity().y / pitchPx
                                pressed = false
                                dragging = false
                                handledUp = true
                                val changed = target != currentSelected
                                if (changed) {
                                    ripple = 0f
                                    if (!dragStarted) tickHaptic(view)
                                    currentSelect(currentSections[target].first)
                                }
                                springTo(
                                    target = target.toFloat(),
                                    velocity = (vy * 0.22f).coerceIn(-2.2f, 2.2f),
                                    arrive = if (changed) { { wobbleTrigger++ } } else null,
                                )
                                break
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (!dragStarted && abs(change.position.y - startY) > viewConfiguration.touchSlop) {
                                cancelSpring()
                                dragStarted = true
                                dragging = true
                            }
                            if (dragStarted) {
                                indicator = rubberBand(indexAt(change.position.y), 0f, lastIndex.toFloat())
                                val near = indicator.roundToInt().coerceIn(0, lastIndex)
                                if (near != lastTick) {
                                    lastTick = near
                                    tickHaptic(view)
                                }
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } finally {
                        if (!handledUp) {
                            pressed = false
                            dragging = false
                            springTo(currentSelected.toFloat())
                        }
                    }
                }
            },
    ) {
        // 很淡的竖向玻璃滑轨，给水滴一个连续的滑动路径。
        Canvas(Modifier.matchParentSize()) {
            val inset = 5.dp.toPx()
            val trackW = (size.width - inset * 2f).coerceAtLeast(0f)
            if (trackW > 0f) {
                drawRoundRect(
                    color = if (dark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.032f),
                    topLeft = Offset(inset, 0f),
                    size = Size(trackW, size.height),
                    cornerRadius = CornerRadius(trackW * 0.5f, trackW * 0.5f),
                )
            }
        }

        // 水滴阴影、光晕与按压涟漪（影子跟随被拉伸后的胶囊长度）。
        Canvas(Modifier.matchParentSize()) {
            val pillW = mix(restW, liftW, press)
            val pillH = mix(restH, liftH, press)
            val cy = itemHPx * 0.5f + pitchPx * ((indicator + trail) * 0.5f)
            val extra = (abs(indicator - trail) * pitchPx).coerceAtMost(pillH * 2.4f)
            val visualAlong = alongScale(stretch) + extra / pillH
            val w = pillW * (crossScale(stretch) + 0.035f * min(1f, extra / pillH))
            val h = pillH * visualAlong
            val left = size.width * 0.5f - w * 0.5f
            val top = cy - h * 0.5f
            drawDropletField(dark, press, ripple, left, top, w, h)
        }

        val dropW = mix(restW, liftW, press)
        val dropH = mix(restH, liftH, press)

        // 水滴玻璃镜片本体：移动时沿滑动方向拉伸成连体的长胶囊，到位后回缩并抖动。
        val dropCx = railWPx * 0.5f
        DropletLens(
            widthPx = dropW,
            heightPx = dropH,
            dark = dark,
            frost = frost,
            liquid = liquid,
            press = press,
            stretch = stretch,
            vertical = true,
            seed = 3.7f,
            wobble = { wobble },
            alongExtra = { abs(indicator - trail) * pitchPx },
            modifier = Modifier.offset {
                // 指示器/抖动在 offset 的延迟读取中取值，跟手拖动时只重绘/重排，不让整列栏目每帧重组。
                // 移动时胶囊中心取「前端 indicator」与「尾端 trail」的中点，使前后两端分别贴合新/旧栏目。
                val dropCy = itemHPx * 0.5f + pitchPx * ((indicator + trail) * 0.5f) + wobble * wobbleShiftPx
                IntOffset(
                    x = (dropCx - dropW * 0.5f).roundToInt(),
                    y = (dropCy - dropH * 0.5f).roundToInt(),
                )
            },
        )

        // 栏目文字位于镜片之上，拖动过程中指下最近的栏目实时高亮。
        Column(Modifier.matchParentSize()) {
            sections.forEachIndexed { i, (id, label) ->
                val focused = i == focusIndex
                val active = focused || i == trailIndex
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(itemH)
                        .semantics {
                            role = Role.Tab
                            this.selected = i == selectedIndex
                            contentDescription = label
                            onClick(label = "选择$label") {
                                if (i != selectedIndex) onSelect(id)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (active) accent else ink.copy(alpha = 0.62f),
                        fontSize = if (phone) 13.sp else 14.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        lineHeight = if (phone) 18.sp else 20.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.graphicsLayer {
                            val s = if (focused) 1f + 0.045f * press else 1f
                            scaleX = s
                            scaleY = s
                        },
                    )
                }
                if (i < lastIndex) Spacer(Modifier.height(gap))
            }
        }
    }
}

/**
 * 横向分段胶囊：同样使用水滴镜片、拖尾水桥与到达抖动，在「手机 / 平板」或「网格 / Bravais 墙面」
 * 之间拖动时镜片跟手、随宽度变化平滑伸缩，松手吸附并由弹簧回弹。
 */
@Composable
internal fun <T> LiquidGlassSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    dark: Boolean,
    frost: FrostBackdrop?,
    controlDescription: String,
    onSelect: (T) -> Unit,
    width: Dp,
    modifier: Modifier = Modifier,
    weights: List<Float>? = null,
    height: Dp = 36.dp,
) {
    if (options.isEmpty()) return
    val app = FoliaApp.from(LocalContext.current)
    app.appearanceVersion
    val liquid = app.displaySettings.liquidGlassEnabled
    val ink = sceneInk(dark)
    val accent = MaterialTheme.colorScheme.primary
    val density = LocalDensity.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val lastIndex = options.size - 1
    val selectedIndex = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val segWeights = remember(options.size, weights) {
        (weights ?: List(options.size) { 1f }).map { it.coerceAtLeast(0.1f) }
    }

    // 关闭液态玻璃：恢复原版平面分段胶囊，选中项直接用普通底色，无水滴形变与残留。
    if (!liquid) {
        val outerShape = RoundedCornerShape(50)
        Box(
            modifier
                .width(width)
                .height(height)
                .clip(outerShape)
                .background(if (dark) Color.White.copy(alpha = 0.068f) else Color.Black.copy(alpha = 0.055f))
                .border(
                    0.5.dp,
                    Color.White.copy(alpha = if (dark) 0.10f else 0.38f),
                    outerShape,
                )
                .selectableGroup()
                .padding(3.dp),
        ) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                options.forEachIndexed { i, (id, label) ->
                    val active = i == selectedIndex
                    val source = remember(i) { MutableInteractionSource() }
                    Box(
                        Modifier
                            .weight(segWeights[i])
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(if (active) accent.copy(alpha = 0.13f) else Color.Transparent)
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                this.selected = active
                                contentDescription = "$controlDescription，$label"
                            }
                            .springPress()
                            .clickable(interactionSource = source, indication = null, role = Role.Tab) {
                                if (!active) onSelect(id)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            color = if (active) accent else ink.copy(alpha = 0.56f),
                            fontSize = 12.sp,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        return
    }

    val widthPx = with(density) { width.toPx() }
    val heightPx = with(density) { height.toPx() }
    val padPx = with(density) { 3.dp.toPx() }
    val twoDp = with(density) { 2.dp.toPx() }
    val threeDp = with(density) { 3.dp.toPx() }
    val sixDp = with(density) { 6.dp.toPx() }
    val wobbleShiftPx = with(density) { 0.60.dp.toPx() }
    val innerW = (widthPx - padPx * 2f).coerceAtLeast(1f)
    val weightSum = segWeights.sum().coerceAtLeast(0.001f)
    val segWidths = remember(segWeights, innerW) { segWeights.map { innerW * it / weightSum } }
    val centers = remember(segWidths, padPx) {
        FloatArray(segWidths.size) { i ->
            var x = padPx
            for (j in 0 until i) x += segWidths[j]
            x + segWidths[i] * 0.5f
        }
    }
    val avgWidth = (innerW / options.size).coerceAtLeast(1f)

    var indicator by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var trail by remember { mutableFloatStateOf(selectedIndex.toFloat()) }
    var pressed by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    var wobble by remember { mutableFloatStateOf(0f) }
    var wobbleTrigger by remember { mutableIntStateOf(0) }
    var ripple by remember { mutableFloatStateOf(1f) }
    var springJob by remember { mutableStateOf<Job?>(null) }
    val press by animateFloatAsState(
        targetValue = if (pressed || dragging) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.66f, stiffness = 520f),
        label = "segDropletLift",
    )
    val focusIndex by remember(lastIndex) {
        derivedStateOf { indicator.roundToInt().coerceIn(0, lastIndex) }
    }
    val trailIndex by remember(lastIndex) {
        derivedStateOf { trail.roundToInt().coerceIn(0, lastIndex) }
    }
    val currentSelected by rememberUpdatedState(selectedIndex)
    val currentSelect by rememberUpdatedState(onSelect)
    val currentOptions by rememberUpdatedState(options)

    fun centerXAt(f: Float): Float {
        if (f <= 0f) return centers[0] + f * avgWidth
        if (f >= lastIndex) return centers[lastIndex] + (f - lastIndex) * avgWidth
        val i = floor(f).toInt().coerceIn(0, lastIndex - 1)
        val frac = f - i
        return mix(centers[i], centers[i + 1], frac)
    }

    fun widthAt(f: Float): Float {
        if (lastIndex == 0) return innerW
        if (f <= 0f) return segWidths[0]
        if (f >= lastIndex) return segWidths[lastIndex]
        val i = floor(f).toInt().coerceIn(0, lastIndex - 1)
        return mix(segWidths[i], segWidths[i + 1], f - i)
    }

    fun coordAt(x: Float): Float {
        if (x <= centers[0]) return (x - centers[0]) / avgWidth
        if (x >= centers[lastIndex]) return lastIndex + (x - centers[lastIndex]) / avgWidth
        for (i in 0 until lastIndex) {
            if (x <= centers[i + 1]) {
                val span = (centers[i + 1] - centers[i]).coerceAtLeast(1f)
                return i + (x - centers[i]) / span
            }
        }
        return lastIndex.toFloat()
    }

    fun segmentIndexAt(x: Float): Int {
        var boundary = padPx
        for (i in segWidths.indices) {
            boundary += segWidths[i]
            if (x <= boundary) return i
        }
        return lastIndex
    }

    fun cancelSpring() {
        springJob?.cancel()
    }

    fun springTo(
        target: Float,
        velocity: Float = 0f,
        stiffness: Float = DROP_STIFFNESS,
        damping: Float = DROP_DAMPING,
        arrive: (() -> Unit)? = null,
    ) {
        cancelSpring()
        springJob = scope.launchDropSpring(
            initial = { indicator },
            target = target,
            initialVelocity = velocity,
            stiffness = stiffness,
            damping = damping,
            onFrame = { indicator = it },
            onArrive = arrive,
        )
    }

    LaunchedEffect(selectedIndex) {
        if (!pressed && !dragging && springJob?.isActive != true && abs(indicator - selectedIndex) > 0.002f) {
            springTo(selectedIndex.toFloat(), arrive = { wobbleTrigger++ })
        }
    }

    LaunchedEffect(Unit) {
        var prev = indicator
        var smoothVelocity = 0f
        var trailVelocity = 0f
        var lastWobbleTrigger = wobbleTrigger
        var wobbleClock = WOBBLE_DURATION + 1f
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = ((now - last) / 1_000_000_000f).coerceIn(0.001f, 0.032f)
            last = now
            val current = indicator
            val instant = (current - prev) / dt
            prev = current
            smoothVelocity += (instant - smoothVelocity) * (1f - exp(-dt * 14f))
            val targetStretch = (abs(smoothVelocity) * 0.085f).coerceIn(0f, 1f)
            val nextStretch = stretch + (targetStretch - stretch) * (1f - exp(-dt * 12f))
            if (abs(nextStretch - stretch) > 0.001f) stretch = nextStretch
            else if (targetStretch < 0.001f && stretch < 0.004f && stretch != 0f) stretch = 0f

            val gap = current - trail
            if (abs(gap) > TRAIL_MAX_SEPARATION) {
                trail = current - sign(gap) * TRAIL_MAX_SEPARATION
                trailVelocity = 0f
            } else {
                val trailAccel = (current - trail) * TRAIL_STIFFNESS - trailVelocity * TRAIL_DAMPING
                trailVelocity += trailAccel * dt
                trail += trailVelocity * dt
                if (abs(current - trail) < 0.0018f && abs(trailVelocity) < 0.008f) {
                    if (trail != current) trail = current
                    trailVelocity = 0f
                }
            }

            if (wobbleTrigger != lastWobbleTrigger) {
                lastWobbleTrigger = wobbleTrigger
                wobbleClock = 0f
            }
            if (wobbleClock < WOBBLE_DURATION) {
                wobbleClock += dt
                val remain = (1f - wobbleClock / WOBBLE_DURATION).coerceIn(0f, 1f)
                val env = exp(-wobbleClock * 7.4f) * remain
                val nextWobble = sin(wobbleClock * 2f * PI.toFloat() * WOBBLE_FREQ) * env
                if (abs(nextWobble) > 0.001f) wobble = nextWobble
                else if (wobble != 0f) wobble = 0f
            } else if (wobble != 0f) {
                wobble = 0f
            }

            if (ripple < 1f) ripple = (ripple + dt / 0.55f).coerceAtMost(1f)
        }
    }

    DisposableEffect(Unit) {
        onDispose { springJob?.cancel() }
    }

    Box(
        modifier
            .width(width)
            .height(height)
            .selectableGroup()
            .pointerInput(options.size, widthPx, heightPx, segWeights) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    down.consume()
                    cancelSpring()
                    val startX = down.position.x
                    val downIndex = segmentIndexAt(startX).coerceIn(0, lastIndex)
                    pressed = true
                    ripple = 0f
                    var dragStarted = false
                    var lastTick = downIndex
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    springTo(downIndex.toFloat(), stiffness = 520f, damping = 30f)
                    var handledUp = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) {
                                val target = if (dragStarted) {
                                    rubberBand(coordAt(change.position.x), 0f, lastIndex.toFloat()).roundToInt().coerceIn(0, lastIndex)
                                } else downIndex
                                val vx = tracker.calculateVelocity().x / avgWidth
                                pressed = false
                                dragging = false
                                handledUp = true
                                val changed = target != currentSelected
                                if (changed) {
                                    ripple = 0f
                                    if (!dragStarted) tickHaptic(view)
                                    currentSelect(currentOptions[target].first)
                                }
                                springTo(
                                    target = target.toFloat(),
                                    velocity = (vx * 0.22f).coerceIn(-2.2f, 2.2f),
                                    arrive = if (changed) { { wobbleTrigger++ } } else null,
                                )
                                break
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (!dragStarted && abs(change.position.x - startX) > viewConfiguration.touchSlop) {
                                cancelSpring()
                                dragStarted = true
                                dragging = true
                            }
                            if (dragStarted) {
                                indicator = rubberBand(coordAt(change.position.x), 0f, lastIndex.toFloat())
                                val near = indicator.roundToInt().coerceIn(0, lastIndex)
                                if (near != lastTick) {
                                    lastTick = near
                                    tickHaptic(view)
                                }
                            }
                        }
                    } catch (c: CancellationException) {
                        throw c
                    } finally {
                        if (!handledUp) {
                            pressed = false
                            dragging = false
                            springTo(currentSelected.toFloat())
                        }
                    }
                }
            },
    ) {
        // 胶囊轨道（中性玻璃底）。
        Canvas(Modifier.matchParentSize()) {
            val trackColor = if (dark) Color.White.copy(alpha = 0.068f) else Color.Black.copy(alpha = 0.055f)
            drawRoundRect(color = trackColor, cornerRadius = CornerRadius(size.height * 0.5f, size.height * 0.5f))
            drawRoundRect(
                color = Color.White.copy(alpha = if (dark) 0.10f else 0.38f),
                topLeft = Offset(0.5.dp.toPx(), 0.5.dp.toPx()),
                size = Size((size.width - 1.dp.toPx()).coerceAtLeast(0f), (size.height - 1.dp.toPx()).coerceAtLeast(0f)),
                cornerRadius = CornerRadius(size.height * 0.5f, size.height * 0.5f),
                style = Stroke(0.5.dp.toPx()),
            )
        }

        // 水滴的阴影、光晕、涟漪；镜片在移动时横向拉伸，影子同步拉长。
        Canvas(Modifier.matchParentSize()) {
            val baseDropW = widthAt(indicator) - twoDp
            val dropHBase = heightPx - sixDp
            val dropWBase = baseDropW + twoDp * press
            val dropHBaseLifted = dropHBase + threeDp * press
            val headCx = centerXAt(indicator)
            val tailCx = centerXAt(trail)
            val extra = abs(headCx - tailCx).coerceAtMost(dropWBase * 2.4f)
            val bulge = min(1f, extra / dropWBase)
            val dropWVisual = (dropWBase + extra) * (1f + 0.04f * stretch)
            val dropHVisual = dropHBaseLifted * (crossScale(stretch) + 0.035f * bulge)
            val cx = (headCx + tailCx) * 0.5f
            val left = cx - dropWVisual * 0.5f
            val top = (heightPx - dropHVisual) * 0.5f
            drawDropletField(dark, press, ripple, left, top, dropWVisual, dropHVisual)
        }

        val dropW = (widthAt(indicator) - twoDp) + twoDp * press
        val dropH = (heightPx - sixDp) + threeDp * press
        // 移动时胶囊中心取「前端 indicator」与「尾端 trail」的中点，前后两端分别贴合新/旧分段。
        val cx = (centerXAt(indicator) + centerXAt(trail)) * 0.5f
        DropletLens(
            widthPx = dropW,
            heightPx = dropH,
            dark = dark,
            frost = frost,
            liquid = liquid,
            press = press,
            stretch = stretch,
            vertical = false,
            seed = 8.1f,
            wobble = { wobble },
            alongExtra = { abs(centerXAt(indicator) - centerXAt(trail)) },
            modifier = Modifier.offset {
                IntOffset(
                    x = (cx - dropW * 0.5f + wobble * wobbleShiftPx).roundToInt(),
                    y = ((heightPx - dropH) * 0.5f).roundToInt(),
                )
            },
        )

        Row(
            Modifier.matchParentSize().padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { i, (id, label) ->
                val focused = i == focusIndex
                val active = focused || i == trailIndex
                Box(
                    Modifier
                        .weight(segWeights[i])
                        .fillMaxHeight()
                        .semantics(mergeDescendants = true) {
                            role = Role.Tab
                            this.selected = i == selectedIndex
                            this.contentDescription = "$controlDescription，$label"
                            onClick(label = "选择$label") {
                                if (i != selectedIndex) onSelect(id)
                                true
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = if (active) accent else ink.copy(alpha = 0.56f),
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        lineHeight = 18.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.graphicsLayer {
                            val s = if (focused) 1f + 0.035f * press else 1f
                            scaleX = s
                            scaleY = s
                        },
                    )
                }
            }
        }
    }
}

/** 水滴镜片下方的中性接触阴影、微弱白色环境光与按压扩散涟漪（不再使用强调色蓝光）。 */
private fun DrawScope.drawDropletField(
    dark: Boolean,
    press: Float,
    ripple: Float,
    left: Float,
    top: Float,
    width: Float,
    height: Float,
) {
    if (width <= 1f || height <= 1f) return
    val radius = height * 0.5f

    // 中性白色环境光：只让水滴边缘在浅色底上浮起来一点，不带任何色相。
    val haloSpread = 4.dp.toPx() + 2.dp.toPx() * press
    drawRoundRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = (if (dark) 0.035f else 0.10f) + 0.04f * press),
                Color.Transparent,
            ),
            startY = top - haloSpread,
            endY = top + height * 0.62f,
        ),
        topLeft = Offset(left - haloSpread, top - haloSpread),
        size = Size(width + haloSpread * 2f, height + haloSpread * 2f),
        cornerRadius = CornerRadius(radius + haloSpread, radius + haloSpread),
    )

    // 多层接触阴影，按下抬起时阴影拉远、变深。
    for (layer in 1..3) {
        val expand = (layer * 1.15f + press * 0.75f).dp.toPx()
        val dropY = (0.8f + press * 2.4f).dp.toPx() * (layer / 3f)
        val baseAlpha = if (dark) 0.16f else 0.09f
        val alpha = (baseAlpha * (1f - layer * 0.22f) + 0.025f * press).coerceIn(0f, 0.32f)
        drawRoundRect(
            color = Color.Black.copy(alpha = alpha),
            topLeft = Offset(left - expand, top + dropY - expand * 0.55f),
            size = Size(width + expand * 2f, height + expand * 1.1f),
            cornerRadius = CornerRadius(radius + expand, radius + expand),
        )
    }

    // 按下瞬间向外扩散一圈中性水波，随后自动消失。
    if (ripple < 0.999f) {
        val expand = (1.5f + ripple * 8f).dp.toPx()
        val alpha = ((1f - ripple) * (0.18f + 0.20f * press)).coerceIn(0f, 0.36f)
        val rippleColor = if (dark) Color.White else Color(0xFF7C8794)
        drawRoundRect(
            color = rippleColor.copy(alpha = alpha),
            topLeft = Offset(left - expand, top - expand),
            size = Size(width + expand * 2f, height + expand * 2f),
            cornerRadius = CornerRadius(radius + expand, radius + expand),
            style = Stroke(1.2.dp.toPx()),
        )
    }
}

/**
 * 水滴玻璃本体：底层是清晰磨砂（[frostedBackdrop] 的 lens 模式），再叠中性液态玻璃纹理与
 * 矢量玻璃高光；全部改用纯白/银白高光，不绘制强调色蓝边、蓝光或色散彩边。
 * 抖动参数通过 lambda 在图层/布局阶段读取，避免每帧重组整个设置页。
 */
@Composable
private fun DropletLens(
    widthPx: Float,
    heightPx: Float,
    dark: Boolean,
    frost: FrostBackdrop?,
    liquid: Boolean,
    press: Float,
    stretch: Float,
    vertical: Boolean,
    seed: Float,
    wobble: () -> Float,
    alongExtra: () -> Float,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val wDp = with(density) { widthPx.toDp() }
    val hDp = with(density) { heightPx.toDp() }
    val radius = heightPx * 0.5f
    val shape = RoundedCornerShape(50)

    val baseModifier = if (frost != null) {
        Modifier.frostedBackdrop(
            backdrop = frost,
            dark = dark,
            lens = liquid,
            cornerRadiusPx = radius,
            lensZoom = if (liquid) 1f + 0.075f * press + 0.055f * stretch else 1f,
        )
    } else {
        Modifier.background(
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (dark) 0.70f else 0.86f)
        )
    }

    Box(
        modifier
            .size(wDp, hDp)
            .graphicsLayer {
                val wob = wobble()
                val extra = alongExtra().coerceAtLeast(0f)
                val alongBasePx = if (vertical) heightPx else widthPx
                val extraClamped = extra.coerceAtMost(alongBasePx * 2.4f)
                val ratio = extraClamped / alongBasePx
                // 参考 iOS 26 液态玻璃标签栏：移动时胶囊沿运动方向拉伸，尾端被拖住、
                // 前端随指尖/目标前进，形成一整块连体玻璃；到位后回缩并抖动复原。
                val along = alongScale(stretch) + ratio
                val cross = crossScale(stretch) + 0.035f * min(1f, ratio)
                val wobbleAlong = wob * 0.042f
                val wobbleCross = -wob * 0.032f
                if (vertical) {
                    scaleX = cross + wobbleCross
                    scaleY = along + wobbleAlong
                } else {
                    scaleX = along + wobbleAlong
                    scaleY = cross + wobbleCross
                }
                rotationZ = wob * (if (vertical) 1.25f else -1.10f)
            }
            .clip(shape),
    ) {
        Box(Modifier.matchParentSize().then(baseModifier))
        if (liquid) {
            Box(
                Modifier.matchParentSize().liquidGlassSurface(
                    enabled = true,
                    dark = dark,
                    cornerRadiusPx = radius,
                    seed = seed,
                    neutral = true,
                )
            )
            Box(Modifier.matchParentSize().liquidGlassFinish(dark, radius, neutral = true))
        } else {
            Box(
                Modifier.matchParentSize().background(
                    Color.White.copy(alpha = if (dark) 0.10f else 0.34f)
                )
            )
        }

        // 中性银白玻璃的高光层（纯矢量，不采样屏幕）。小水珠阶段保持同样的水珠高光，不淡出。
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val rr = h * 0.5f
            val lift = if (liquid) 1f else 0.45f
            val oneDp = 1.dp.toPx()

            // 淡白色竖向玻璃水膜（上下都没有任何蓝色）。
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = (0.10f + 0.08f * press) * lift),
                        Color.Transparent,
                        Color.White.copy(alpha = (0.055f + 0.05f * press) * lift),
                    ),
                ),
                size = Size(w, h),
                cornerRadius = CornerRadius(rr, rr),
            )

            // 外圈与内圈银白收边，运动/按压时内圈略亮。
            drawRoundRect(
                color = Color.White.copy(alpha = (0.34f + 0.26f * press) * lift),
                topLeft = Offset(oneDp, oneDp),
                size = Size((w - oneDp * 2f).coerceAtLeast(1f), (h - oneDp * 2f).coerceAtLeast(1f)),
                cornerRadius = CornerRadius((rr - oneDp).coerceAtLeast(0f)),
                style = Stroke(oneDp),
            )
            val innerInset = 2.1f.dp.toPx()
            drawRoundRect(
                color = Color.White.copy(
                    alpha = (0.16f + 0.20f * press + 0.12f * stretch) * lift
                ),
                topLeft = Offset(innerInset, innerInset),
                size = Size(
                    (w - innerInset * 2f).coerceAtLeast(1f),
                    (h - innerInset * 2f).coerceAtLeast(1f),
                ),
                cornerRadius = CornerRadius((rr - innerInset).coerceAtLeast(0f)),
                style = Stroke((0.85f + 0.45f * press + 0.35f * stretch).dp.toPx()),
            )

            // 左上月牙形镜面反射。
            drawArc(
                color = Color.White.copy(alpha = (0.62f + 0.24f * press) * lift),
                startAngle = 196f,
                sweepAngle = 86f,
                useCenter = false,
                topLeft = Offset(w * 0.14f, h * 0.12f),
                size = Size(w * 0.72f, h * 0.74f),
                style = Stroke(width = (1.4f + 0.8f * press).dp.toPx(), cap = StrokeCap.Round),
            )

            // 顶部小光斑。
            drawOval(
                color = Color.White.copy(alpha = (0.24f + 0.14f * press) * lift),
                topLeft = Offset(w * (0.20f + 0.10f * ((seed * 0.17f) % 1f)), h * 0.17f),
                size = Size(w * 0.22f, h * 0.12f),
            )

            // 底部银白水光弧线：保留水滴的湿润收边，但去掉原来的蓝色。
            drawArc(
                color = Color.White.copy(alpha = (0.40f + 0.30f * press + 0.16f * stretch) * lift),
                startAngle = 24f,
                sweepAngle = 132f,
                useCenter = false,
                topLeft = Offset(w * 0.13f, h * 0.30f),
                size = Size(w * 0.74f, h * 0.62f),
                style = Stroke(width = (1.1f + 0.8f * press).dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}
