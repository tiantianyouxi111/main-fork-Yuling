package top.izuna.yuling

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.izuna.yuling.bridge.CoverAsk
import top.izuna.yuling.bridge.CoverLookup
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.spatial.SpatialCoverSource
import top.izuna.yuling.spatial.SpatialNative
import kotlin.math.abs
import kotlin.math.roundToInt

/** 网格封面流的一项：主页卡片与合集曲目共用同一套渲染/封面加载。 */
internal data class GridFlowEntry(
    val key: String,
    val title: String,
    val subtitle: String,
    val path: String,
    val url: String,
)

/**
 * 资料库「网格」首页——Folia `Grid3DSlider` 的 Rust 重构版。
 *
 * Rust (`crates/folia-spatial/src/grid3d.rs`) 持有相机位置、焦点卡、橡皮筋拖拽、惯性抛掷与
 * 弹簧归位，并逐帧输出可见卡片窗口（索引、中心、缩放后的宽高、透明度）；这里只负责按帧
 * 把封面画到单个 Canvas 上。静止时 Rust 不推进、Compose 不排帧，低端机没有常驻 GL 循环。
 *
 * 页签常驻：推荐/专辑/本地为空时只替换中间舞台为提示，不会把整个页面换成「暂无内容」。
 */
@Composable
internal fun FoliaGridHome(
    bridge: FoliaBridge,
    items: List<WallItem>,
    dark: Boolean,
    bottomInset: Dp,
    focusRequest: Pair<Int, Int>?,
    onActivate: (WallItem) -> Unit,
    homeLoading: Boolean = false,
    homeError: String = "",
    scanRunning: Boolean = false,
    interactive: Boolean = true,
) {
    val context = LocalContext.current
    val app = remember(context) { FoliaApp.from(context) }
    val tab = app.homeTab
    val normalized = if (tab == "playlists") "playlist" else tab
    val allTabs = remember { listOf("playlist" to "歌单", "explore" to "推荐", "albums" to "专辑", "local" to "本地") }
    val tabs = allTabs.filter { app.displaySettings.homeTabVisible(it.first) }
    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val scope = rememberCoroutineScope()
    var focusedIndex by remember(tab) { mutableIntStateOf(0) }
    val focused = items.getOrNull(focusedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
    val entries = remember(items) {
        items.map { GridFlowEntry(it.key, it.title, it.subtitle, it.path, it.url) }
    }

    // 隐藏某个胶囊入口只影响胶囊是否显示，不再偷偷切换当前页签/曲库来源；
    // 现有内容保持不变，用户点哪个可见胶囊才切到哪个。
    BackHandler(enabled = normalized != "playlist" && tabs.any { it.first != normalized }) {
        val fallback = tabs.firstOrNull { it.first == "playlist" && it.first != normalized }?.first
            ?: tabs.firstOrNull { it.first != normalized }?.first
        if (fallback != null && fallback != normalized) app.selectHomeTab(fallback)
    }

    fun refresh() {
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { bridge.beginHome(tab) } }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val tall = maxHeight >= 560.dp
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = safeTop + 60.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            GridTabs(
                tabs = tabs,
                current = normalized,
                onSelect = { id -> app.selectHomeTab(id) },
            )
            if (tall) {
                Box(Modifier.padding(top = 8.dp).height(32.dp), contentAlignment = Alignment.Center) {
                    AllFilterPill()
                }
            }
            if (entries.isEmpty()) {
                val loading = homeLoading && homeError.isEmpty()
                val (title, detail, actionLabel) = when {
                    loading -> Triple("正在加载…", "", null)
                    normalized == "local" -> if (scanRunning) {
                        Triple("正在扫描本地音乐…", "扫描完成后歌曲会出现在这里", null)
                    } else {
                        Triple("本地还没有歌曲", "扫描本机音频文件后会显示在这里", "扫描本地音乐")
                    }
                    normalized == "explore" -> Triple(
                        if (homeError.isNotBlank()) "当前音源暂不支持推荐" else "暂无推荐内容",
                        if (homeError.isNotBlank()) "可以切换到歌单、专辑或本地，或在设置 → 主页里隐藏这个页签" else "稍后再试，或重新加载一次",
                        if (homeError.isNotBlank()) null else "重新加载",
                    )
                    normalized == "albums" -> Triple(
                        if (homeError.isNotBlank()) "收藏专辑加载失败" else "还没有收藏专辑",
                        homeError.ifBlank { "在音源里收藏专辑后会出现在这里" },
                        "重新加载",
                    )
                    else -> Triple(
                        if (homeError.isNotBlank()) "歌单加载失败" else "还没有歌单",
                        homeError.ifBlank { "在音源里创建或收藏歌单后会出现在这里" },
                        "重新加载",
                    )
                }
                Box(
                    Modifier.fillMaxWidth().weight(1f).padding(horizontal = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = title,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        if (detail.isNotBlank()) {
                            Text(
                                text = detail,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                textAlign = TextAlign.Center,
                            )
                        }
                        if (actionLabel != null) {
                            val interaction = remember { MutableInteractionSource() }
                            Box(
                                Modifier
                                    .padding(top = 4.dp)
                                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = .08f), RoundedCornerShape(18.dp))
                                    .clickable(interactionSource = interaction, indication = null) {
                                        if (normalized == "local") app.localScanSheetOpen = true else refresh()
                                    }
                                    .padding(horizontal = 18.dp, vertical = 9.dp),
                            ) {
                                Text(
                                    text = actionLabel,
                                    color = MaterialTheme.colorScheme.onBackground,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            } else {
                key(tab) {
                    Grid3DStage(
                        bridge = bridge,
                        entries = entries,
                        dark = dark,
                        focusedIndex = focusedIndex,
                        onFocusedChange = { focusedIndex = it },
                        focusRequest = focusRequest,
                        onActivate = { entry ->
                            items.firstOrNull { it.key == entry.key }?.let(onActivate)
                        },
                        interactive = interactive,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                    )
                }
                // 焦点卡片下方的大标题 + 类型副标题，对应 Folia 网格的焦点说明。
                Column(
                    Modifier
                        .fillMaxWidth()
                        .height(72.dp)
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    if (focused != null) {
                        Text(
                            text = focused.title,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 23.sp,
                            lineHeight = 28.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                        )
                        val kindLabel = when (focused.kind) {
                            "song", "explore-song" -> "歌曲"
                            "fm" -> "电台"
                            "album" -> "专辑"
                            "daily" -> "每日推荐"
                            else -> "歌单"
                        }
                        Text(
                            text = "· $kindLabel",
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
            Box(Modifier.height(bottomInset))
        }
    }
}

@Composable
private fun GridTabs(tabs: List<Pair<String, String>>, current: String, onSelect: (String) -> Unit) {
    val ink = MaterialTheme.colorScheme.onBackground
    val scroll = rememberScrollState()
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { (id, label) ->
            val selected = current == id
            val bg = if (selected) ink else ink.copy(alpha = .07f)
            val fg = if (selected) MaterialTheme.colorScheme.background else ink.copy(alpha = .72f)
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier
                    .height(34.dp)
                    .background(bg, RoundedCornerShape(17.dp))
                    .clickable(interactionSource = interaction, indication = null) {
                        if (!selected) onSelect(id)
                    }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = fg,
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun AllFilterPill() {
    val ink = MaterialTheme.colorScheme.onBackground
    Box(
        Modifier
            .background(ink.copy(alpha = .07f), RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "全部",
            color = ink.copy(alpha = .86f),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * 可复用的 Rust 封面流舞台：主页卡片与合集曲目都用它。
 * 只画当前 Rust 窗口内的卡片，窗口外的封面任务会取消并淘汰。
 */
@Composable
internal fun Grid3DStage(
    bridge: FoliaBridge,
    entries: List<GridFlowEntry>,
    dark: Boolean,
    focusedIndex: Int,
    onFocusedChange: (Int) -> Unit,
    focusRequest: Pair<Int, Int>?,
    onActivate: (GridFlowEntry) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current.density
        val viewportW = maxWidth.value
        val viewportH = maxHeight.value
        val coverBase = when {
            maxWidth >= 1000.dp -> 300f
            maxWidth >= 760.dp -> 232f
            maxWidth >= 600.dp -> 216f
            else -> 192f
        }
        // Peak card is 1.25x; keep it inside the stage with a little breathing room.
        val coverDp = minOf(coverBase, (viewportH / 1.42f).coerceAtLeast(120f))
        val gapDp = 48f
        val viewport = rememberUpdatedState(viewportW to viewportH)
        val latestEntries = rememberUpdatedState(entries)
        val latestActivate = rememberUpdatedState(onActivate)
        val latestFocused = rememberUpdatedState(focusedIndex)
        val latestOnFocused = rememberUpdatedState(onFocusedChange)
        val native = remember { SpatialNative.grid3dCreate() }
        DisposableEffect(native) {
            onDispose { SpatialNative.grid3dRelease(native) }
        }
        val frame = remember { FloatArray(SpatialNative.GRID3D_FLOATS) }
        val drawTick = remember { mutableIntStateOf(0) }
        var wake by remember { mutableIntStateOf(0) }

        LaunchedEffect(native, entries.size, viewportW, viewportH, coverDp, gapDp) {
            SpatialNative.grid3dConfigure(native, entries.size, coverDp, gapDp, 600f)
            val idx = SpatialNative.grid3dFocused(native)
            if (idx >= 0 && idx != latestFocused.value) latestOnFocused.value(idx)
            wake++
        }
        LaunchedEffect(focusRequest) {
            val idx = focusRequest?.second ?: return@LaunchedEffect
            if (idx in entries.indices) {
                SpatialNative.grid3dFocus(native, idx)
                wake++
            }
        }
        // Event-driven frame pump: only runs while Rust says the spring/fling is still moving.
        LaunchedEffect(native) {
            snapshotFlow { wake }.collectLatest { token ->
                if (token == 0) return@collectLatest
                var last = 0L
                while (isActive) {
                    var moving = false
                    androidx.compose.runtime.withFrameNanos { now ->
                        val dt = if (last == 0L) 0f else ((now - last) / 1_000_000_000f).coerceAtMost(0.05f)
                        last = now
                        val (w, h) = viewport.value
                        moving = SpatialNative.grid3dStep(native, dt, w, h, frame)
                        val count = latestEntries.value.size
                        val nextFocused = if (count == 0) 0 else frame[1].toInt().coerceIn(0, count - 1)
                        if (nextFocused != latestFocused.value) latestOnFocused.value(nextFocused)
                        drawTick.intValue++
                    }
                    if (!moving) break
                }
            }
        }

        // Cover cache for visible cards only; shares bridge keys with the Rust wall.
        val covers = remember(entries) { mutableStateMapOf<Int, ImageBitmap>() }
        val loading = remember(entries) { mutableMapOf<Int, Job>() }
        val failed = remember(entries) { mutableSetOf<Int>() }
        val scope = rememberCoroutineScope()
        LaunchedEffect(native, entries) {
            try {
                snapshotFlow { drawTick.intValue }.collect {
                    val slotCount = frame[3].toInt().coerceIn(0, SpatialNative.GRID3D_SLOTS)
                    val visible = HashSet<Int>()
                    for (s in 0 until slotCount) visible += frame[8 + s * 6].toInt()
                    for (idx in visible) {
                        if (idx !in entries.indices || covers.containsKey(idx) || idx in failed || loading[idx]?.isActive == true) continue
                        loading[idx] = scope.launch {
                            val bitmap = loadGridCover(bridge, entries[idx])
                            if (bitmap != null) covers[idx] = bitmap else failed += idx
                            loading.remove(idx)
                            drawTick.intValue++
                        }
                    }
                    val focus = frame[1].toInt()
                    val stale = covers.keys.filter { abs(it - focus) > 9 }
                    if (stale.isNotEmpty()) {
                        stale.forEach { covers.remove(it) }
                        drawTick.intValue++
                    }
                    loading.keys.filter { abs(it - focus) > 9 }.forEach { idx ->
                        loading.remove(idx)?.cancel()
                    }
                }
            } finally {
                loading.values.forEach { it.cancel() }
                loading.clear()
            }
        }

        val placeholders = remember(dark) {
            if (dark) listOf(Color(0xFF2B3448), Color(0xFF37304D), Color(0xFF263E44), Color(0xFF463532))
            else listOf(Color(0xFFBFD3E6), Color(0xFFD7C8E8), Color(0xFFBFDCD2), Color(0xFFE8D2B8))
        }
        val densityState = LocalDensity.current
        val gestureModifier = Modifier.pointerInput(native, densityState) {
            val d = densityState.density
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                val dragChange = awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                    change.consume()
                    tracker.addPosition(change.uptimeMillis, change.position)
                    SpatialNative.grid3dDrag(native, overSlop / d)
                    wake++
                }
                if (dragChange != null) {
                    horizontalDrag(dragChange.id) { change ->
                        val dx = change.positionChange().x
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        SpatialNative.grid3dDrag(native, dx / d)
                        wake++
                    }
                    val vx = tracker.calculateVelocity().x
                    SpatialNative.grid3dFling(native, vx / d)
                    wake++
                } else {
                    val (vw, vh) = viewport.value
                    val idx = SpatialNative.grid3dTap(native, down.position.x / d, down.position.y / d, vw, vh)
                    if (idx >= 0) {
                        val list = latestEntries.value
                        if (idx == latestFocused.value) {
                            list.getOrNull(idx)?.let { latestActivate.value(it) }
                        } else {
                            SpatialNative.grid3dFocus(native, idx)
                            wake++
                        }
                    }
                }
            }
        }
        Canvas(
            Modifier
                .fillMaxSize()
                .then(if (interactive) gestureModifier else Modifier)
        ) {
            drawTick.intValue
            val slotCount = frame[3].toInt().coerceIn(0, SpatialNative.GRID3D_SLOTS)
            val focus = frame[1].toInt()
            val pxCover = coverDp * density
            clipRect {
                for (slot in 0 until slotCount) {
                    val o = 8 + slot * 6
                    val idx = frame[o].toInt()
                    val cx = frame[o + 1] * density
                    val cy = frame[o + 2] * density
                    val w = frame[o + 3] * density
                    val h = frame[o + 4] * density
                    val alpha = frame[o + 5].coerceIn(0f, 1f)
                    if (w < 2f || h < 2f || alpha <= .01f) continue
                    val left = cx - w * .5f
                    val top = cy - h * .5f
                    val radius = 16.dp.toPx() * (w / pxCover).coerceIn(0.6f, 1.4f)
                    val corner = CornerRadius(radius, radius)
                    val card = Path().apply {
                        addRoundRect(RoundRect(Rect(left, top, left + w, top + h), corner))
                    }
                    val bitmap = covers[idx]
                    if (bitmap != null) {
                        // object-cover: centre-crop the source into the square card.
                        val side = minOf(bitmap.width, bitmap.height)
                        val srcX = (bitmap.width - side) / 2
                        val srcY = (bitmap.height - side) / 2
                        clipPath(card) {
                            drawImage(
                                image = bitmap,
                                srcOffset = androidx.compose.ui.unit.IntOffset(srcX, srcY),
                                srcSize = androidx.compose.ui.unit.IntSize(side, side),
                                dstOffset = androidx.compose.ui.unit.IntOffset(left.roundToInt(), top.roundToInt()),
                                dstSize = androidx.compose.ui.unit.IntSize(w.roundToInt(), h.roundToInt()),
                                alpha = alpha,
                                filterQuality = FilterQuality.Low,
                            )
                        }
                    } else {
                        val entry = entries.getOrNull(idx)
                        val color = placeholders[(entry?.key?.hashCode() ?: idx).and(0x7fffffff) % placeholders.size]
                        drawRoundRect(
                            color = color.copy(alpha = alpha),
                            topLeft = Offset(left, top),
                            size = Size(w, h),
                            cornerRadius = corner,
                        )
                    }
                    val focusedCard = idx == focus
                    drawRoundRect(
                        color = Color.White.copy(alpha = (if (focusedCard) .30f else .10f) * alpha),
                        topLeft = Offset(left, top),
                        size = Size(w, h),
                        cornerRadius = corner,
                        style = Stroke((if (focusedCard) 2.dp else 1.dp).toPx()),
                    )
                }
            }
        }
    }
}

/** 与 Rust 墙面共享封面缓存键；加载在 IO 线程完成，离开可见窗口的卡片会取消任务并回收。 */
internal suspend fun loadGridCover(bridge: FoliaBridge, entry: GridFlowEntry, edge: Int = 512): ImageBitmap? {
    val coverKey = SpatialCoverSource.key(entry.path, entry.url)
    if (coverKey.isEmpty()) return null
    return withContext(Dispatchers.IO) {
        val requestKey = "spatial-original:${SpatialCoverSource.version(coverKey)}"
        bridge.requestCovers(listOf(CoverAsk(requestKey, entry.path, entry.url, 768, 768)))
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            when (val found = bridge.coverLookup(requestKey)) {
                is CoverLookup.Ready -> return@withContext decodeCover(found.bytes, edge)
                is CoverLookup.Missing -> return@withContext null
                is CoverLookup.Pending -> delay(30)
            }
        }
        null
    }
}
