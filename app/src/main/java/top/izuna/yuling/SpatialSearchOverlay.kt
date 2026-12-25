// Frosted search sheet for jumping to a spatial card or playing online search results.
package top.izuna.yuling

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.bridge.SearchSnapshot
import top.izuna.yuling.spatial.SpatialItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private enum class SearchScope { CURRENT, ONLINE }

private data class IndexedSpatialItem(val index: Int, val item: SpatialItem)

/** One continuous frosted glass surface: rests as the top-center home search pill and morphs open/closed via CornerMotion. */
@Composable
internal fun SpatialSearchBubble(
    open: Boolean,
    showRestingPill: Boolean,
    bridge: FoliaBridge,
    items: List<SpatialItem>,
    playingKey: String?,
    scopeTitle: String,
    dark: Boolean,
    backdrop: FrostBackdrop,
    onOpenHome: () -> Unit,
    onDismiss: () -> Unit,
    onProgress: (Float) -> Unit = {},
    onJumpToIndex: (Int) -> Unit,
    onActivateItem: (SpatialItem) -> Unit,
    onPlayOnline: (List<LibraryTrack>, Int) -> Unit,
) {
    // Reuse the exact Rust MotionKernel.bubble physics (DropSway, stretch, bounce, blur) as Settings.
    val motion = remember {
        CornerMotion(bottomOrigin = false, initiallyOpen = false, anchorShare = 0.5f).apply {
            dockBounds(CornerRect(CORNER_BUTTON_RADIUS - 76f, 0f, CORNER_BUTTON_RADIUS + 76f, 40f))
        }
    }
    var frame by remember { mutableIntStateOf(0) }
    var active by remember { mutableStateOf(open) }
    val latestOnProgress = rememberUpdatedState(onProgress)
    LaunchedEffect(open) {
        if (open) active = true
        var last = withFrameNanos { it }
        do {
            val moving = withFrameNanos { now ->
                val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                last = now
                val running = motion.step(open, dt, false)
                frame++
                latestOnProgress.value(motion.progress)
                running
            }
        } while (moving)
        frame++
        latestOnProgress.value(motion.progress)
        if (!open) active = false
    }
    DisposableEffect(Unit) { onDispose { latestOnProgress.value(0f) } }
    if (!showRestingPill && !active && !open) return
    val colors = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    var query by remember { mutableStateOf("") }
    // 空主页（未连接平台）没有可定位的列表，直接落在全网搜索，别让用户先点一下切范围。
    var scope by remember { mutableStateOf(if (items.isEmpty()) SearchScope.ONLINE else SearchScope.CURRENT) }
    var onlineSnapshot by remember { mutableStateOf(SearchSnapshot(false, "", "", emptyList(), false, 0)) }
    val context = LocalContext.current
    val app = FoliaApp.from(context)
    app.appearanceVersion
    val liquidEnabled = app.displaySettings.liquidGlassEnabled
    val density = LocalDensity.current.density
    var searchHistory by remember { mutableStateOf(SearchHistory.list(context)) }
    var historyNotice by remember { mutableStateOf<String?>(null) }
    val trimmed = query.trim()

    fun saveQuery(raw: String) {
        val q = raw.trim()
        if (q.isNotEmpty()) {
            searchHistory = SearchHistory.add(context, q)
            historyNotice = null
        }
    }

    LaunchedEffect(historyNotice) {
        if (historyNotice != null) {
            delay(1700)
            historyNotice = null
        }
    }

    if (open) BackHandler { keyboard?.hide(); onDismiss() }
    LaunchedEffect(open) {
        if (open) {
            query = ""
            searchHistory = SearchHistory.list(context)
            historyNotice = null
            // Empty home wall (local library / custom sources) goes straight to online search.
            scope = if (items.isEmpty()) SearchScope.ONLINE else SearchScope.CURRENT
        } else {
            keyboard?.hide()
        }
    }

    LaunchedEffect(open, scope, trimmed) {
        if (!open || scope != SearchScope.ONLINE || trimmed.isEmpty()) return@LaunchedEffect
        delay(320)
        withContext(Dispatchers.IO) { bridge.beginSearch(trimmed, 0) }
        while (isActive) {
            onlineSnapshot = withContext(Dispatchers.IO) { bridge.searchSnapshot() }
            if (!onlineSnapshot.loading) break
            delay(180)
        }
    }

    var letter by remember { mutableStateOf<Char?>(null) }
    val buckets = remember(items) {
        items.mapIndexedNotNull { index, item ->
            initialOf(item.name)?.let { it to IndexedSpatialItem(index, item) }
        }
    }
    LaunchedEffect(scope) { if (scope != SearchScope.CURRENT) letter = null }
    val matched = remember(items, trimmed, letter, buckets) {
        if (trimmed.isEmpty()) {
            val pool = if (letter == null) items.take(40).mapIndexed { index, item -> IndexedSpatialItem(index, item) }
            else buckets.filter { it.first == letter }.map { it.second }
            pool
        } else {
            items.mapIndexedNotNull { index, item ->
                if (item.name.contains(trimmed, ignoreCase = true) ||
                    item.singer.contains(trimmed, ignoreCase = true)
                ) IndexedSpatialItem(index, item) else null
            }
        }
    }

    frame
    val p = motion.progress
    val morphing = active || open || p > 0.001f
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .then(
                if (morphing) {
                    Modifier.background(Color.Black.copy(alpha = 0.18f * p))
                        .then(if (open) Modifier.pointerInput(Unit) { detectTapGestures { keyboard?.hide(); onDismiss() } } else Modifier)
                } else Modifier
            )
            // Centre against the full window width so cutouts or side navigation bars do not
            // shift the pill on tablets in either orientation.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        val targetW = (maxWidth.value - 20f).coerceIn(152f, 440f)
        val targetH = (maxHeight.value - 20f).coerceIn(220f, 420f)
        motion.bounds(targetW, targetH, right = false, liveHeight = true)
        val r = motion.rect()
        val radius = motion.radius()
        val bubbleAlpha = if (showRestingPill || open) 1f else (p * 6f).coerceIn(0f, 1f)
        val iconFade = if (showRestingPill) motion.iconAlpha() else 0f
        val iconScale = motion.iconScale()
        val contentPose = motion.content(targetW * 0.5f, targetH * 0.5f)
        val showBody = active || open

        Box(
            Modifier.padding(top = 9.dp)
                .requiredWidth(targetW.dp)
                .requiredHeight(if (morphing) targetH.dp else 40.dp)
                .graphicsLayer {
                    val blurPx = (motion.blur * 16.dp.toPx()).coerceAtLeast(0f)
                    val q = if (blurPx < 0.75f) 0f else (blurPx * 2f).roundToInt() * 0.5f
                    renderEffect = if (Build.VERSION.SDK_INT >= 31 && q > 0f) BlurEffect(q, q, TileMode.Decal) else null
                    alpha = bubbleAlpha
                },
        ) {
            val glassRadiusPx = radius * density
            Box(
                Modifier.offset(r.left.dp, r.top.dp)
                    .size(r.width.coerceAtLeast(1f).dp, r.height.coerceAtLeast(1f).dp)
                    .clip(RoundedCornerShape(radius.dp))
                    .frostedBackdrop(
                        backdrop, dark,
                        lens = liquidEnabled,
                        cornerRadiusPx = glassRadiusPx,
                        refracting = !morphing || p > 0.97f,
                    )
                    .then(
                        if (!open && showRestingPill) {
                            // Intercept in Initial pass so fading-out BasicTextField/list never swallows a mid-collapse tap.
                            Modifier.pointerInput(onOpenHome) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                                    onOpenHome()
                                }
                            }
                        } else {
                            Modifier.pointerInput(Unit) { detectTapGestures { } }
                        }
                    ),
            ) {
                if (liquidEnabled) {
                    Box(Modifier.matchParentSize().liquidGlassSurface(
                        enabled = true,
                        dark = dark,
                        cornerRadiusPx = glassRadiusPx,
                        seed = 6.3f,
                    ))
                    Box(Modifier.matchParentSize().liquidGlassFinish(dark = dark, cornerRadiusPx = glassRadiusPx))
                }
                if (iconFade > 0.01f) {
                    Row(
                        Modifier.fillMaxSize()
                            .graphicsLayer {
                                alpha = iconFade
                                scaleX = iconScale
                                scaleY = iconScale
                            }
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        SearchGlyph(colors.onSurfaceVariant, Modifier.size(15.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "搜索歌曲",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                        )
                    }
                }
                if (showBody) {
                    Column(
                        Modifier.requiredWidth(targetW.dp)
                            .requiredHeight(targetH.dp)
                            .graphicsLayer {
                                translationX = contentPose.x.dp.toPx() - r.left.dp.toPx()
                                translationY = contentPose.y.dp.toPx() - r.top.dp.toPx()
                                scaleX = contentPose.scale
                                scaleY = contentPose.scale
                                alpha = contentPose.alpha
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.weight(1f)
                        .height(42.dp)
                        .clip(CircleShape)
                        .background(colors.onSurface.copy(alpha = 0.08f))
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchGlyph(colors.onSurfaceVariant, Modifier.size(16.dp))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                if (scope == SearchScope.CURRENT) "在「$scopeTitle」中搜索定位" else "全网搜索歌曲或歌手",
                                color = colors.onSurfaceVariant.copy(alpha = 0.72f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (trimmed.isNotEmpty()) saveQuery(trimmed)
                                if (scope == SearchScope.CURRENT && matched.isNotEmpty()) {
                                    keyboard?.hide()
                                    onDismiss()
                                    onJumpToIndex(matched.first().index)
                                } else {
                                    keyboard?.hide()
                                }
                            }),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            Modifier.size(24.dp)
                                .clip(CircleShape)
                                .springPress().clickable(role = Role.Button, onClickLabel = "清空") { query = "" },
                            contentAlignment = Alignment.Center,
                        ) {
                            CloseGlyph(colors.onSurfaceVariant, Modifier.size(12.dp))
                        }
                    }
                }
                Box(
                    Modifier.height(36.dp)
                        .clip(CircleShape)
                        .springPress().clickable(role = Role.Button) { keyboard?.hide(); onDismiss() }
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("取消", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (items.isNotEmpty()) {
                    ScopeChip(
                        label = "$scopeTitle (${items.size})",
                        selected = scope == SearchScope.CURRENT,
                        onClick = { scope = SearchScope.CURRENT },
                    )
                }
                ScopeChip(
                    label = "全网搜索",
                    selected = scope == SearchScope.ONLINE,
                    onClick = { scope = SearchScope.ONLINE },
                )
            }

            if (trimmed.isEmpty() && searchHistory.isNotEmpty()) {
                // 历史搜索：最近搜索横向排列，点按回填，长按删除单条，右上角可全部删除。
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            "搜索历史",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            historyNotice ?: "长按可删除",
                            color = if (historyNotice != null) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            Modifier.clip(CircleShape)
                                .springPress().clickable(role = Role.Button, onClickLabel = "全部删除") {
                                    searchHistory = SearchHistory.clear(context)
                                    historyNotice = "已全部删除"
                                }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "全部删除",
                                color = colors.error.copy(alpha = 0.86f),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        searchHistory.forEach { entry ->
                            Box(
                                Modifier.widthIn(max = 168.dp)
                                    .clip(CircleShape)
                                    .background(colors.onSurface.copy(alpha = 0.07f))
                                    .pointerInput(entry, scope, items) {
                                        detectTapGestures(
                                            onTap = {
                                                val localHit = items.any {
                                                    it.name.contains(entry, ignoreCase = true) ||
                                                        it.singer.contains(entry, ignoreCase = true)
                                                }
                                                query = entry
                                                searchHistory = SearchHistory.add(context, entry)
                                                historyNotice = null
                                                if (scope == SearchScope.CURRENT && !localHit) scope = SearchScope.ONLINE
                                                keyboard?.hide()
                                            },
                                            onLongPress = {
                                                searchHistory = SearchHistory.remove(context, entry)
                                                historyNotice = "已删除「${entry.take(10)}」"
                                            },
                                        )
                                    }
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    entry,
                                    color = colors.onSurface.copy(alpha = 0.82f),
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            if (scope == SearchScope.CURRENT) {
                if (matched.isEmpty()) {
                    Text(
                        "当前列表未找到「$trimmed」",
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                    )
                } else {
                    // A–Z rail: only letters that actually have titles, so the rail stays short.
                    if (trimmed.isEmpty()) {
                        val letters = remember(buckets) { buckets.map { it.first }.distinct() }
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            LetterChip("全部", letter == null, colors) { letter = null }
                            letters.forEach { initial ->
                                LetterChip(initial.toString(), letter == initial, colors) { letter = initial }
                            }
                        }
                    }
                    // 结果分层：先按歌手聚合，再落到具体歌曲，长列表不再混成一坨。
                    val artistRows = remember(matched, trimmed) {
                        if (trimmed.isEmpty()) emptyList()
                        else matched.filter { it.item.singer.isNotBlank() && it.item.singer.contains(trimmed, ignoreCase = true) }
                            .groupBy { it.item.singer }
                            .map { (singer, hits) -> singer to hits }
                            .take(4)
                    }
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (artistRows.isNotEmpty()) {
                            item(key = "section-artist") { SearchSectionLabel("歌手 · ${artistRows.size}", colors) }
                            items(artistRows, key = { "artist:${it.first}" }) { row ->
                                val (singer, hits) = row
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(colors.primary.copy(alpha = 0.06f))
                                        .springPress().clickable(role = Role.Button, onClickLabel = "跳转到该歌手第一首") {
                                            saveQuery(trimmed)
                                            keyboard?.hide()
                                            onDismiss()
                                            onJumpToIndex(hits.first().index)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(singer, color = colors.onSurface, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("共 ${hits.size} 首", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                    }
                                    ChevronRightGlyph(colors.onSurface, Modifier.size(14.dp))
                                }
                            }
                            item(key = "section-track") { SearchSectionLabel("歌曲 · ${matched.size}", colors) }
                        }
                        items(matched, key = { it.item.key }) { hit ->
                            val isPlaying = hit.item.key == playingKey
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isPlaying) colors.primary.copy(alpha = 0.12f) else Color.Transparent)
                                    .clickable {
                                        saveQuery(trimmed)
                                        keyboard?.hide()
                                        onDismiss()
                                        onJumpToIndex(hit.index)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        hit.item.name,
                                        color = if (isPlaying) colors.primary else colors.onSurface,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isPlaying) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (hit.item.singer.isNotBlank()) {
                                        Text(
                                            hit.item.singer,
                                            color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Box(
                                    Modifier.size(32.dp)
                                        .clip(CircleShape)
                                        .background(colors.onSurface.copy(alpha = 0.08f))
                                        .springPress().clickable(
                                            role = Role.Button,
                                            onClickLabel = if (hit.item.collection) "打开" else "播放",
                                        ) {
                                            saveQuery(trimmed)
                                            keyboard?.hide()
                                            onDismiss()
                                            if (!hit.item.collection) onJumpToIndex(hit.index)
                                            onActivateItem(hit.item)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (hit.item.collection) ChevronRightGlyph(colors.onSurface, Modifier.size(14.dp))
                                    else PlayTriangleGlyph(colors.onSurface, Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            } else {
                if (trimmed.isEmpty()) {
                    Text(
                        "输入关键词搜索全网歌曲",
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                    )
                } else {
                    if (onlineSnapshot.loading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().clip(CircleShape))
                    }
                    if (onlineSnapshot.error.isNotEmpty()) {
                        Text(onlineSnapshot.error, color = colors.error, style = MaterialTheme.typography.bodySmall)
                    } else if (!onlineSnapshot.loading && onlineSnapshot.tracks.isEmpty()) {
                        Text(
                            "未找到相关歌曲",
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                        )
                    } else {
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(onlineSnapshot.tracks, key = { idx, t -> "${t.provider}:${t.onlineId}:${t.id}:$idx" }, contentType = { _, _ -> "online" }) { index, track ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            saveQuery(trimmed)
                                            keyboard?.hide()
                                            onDismiss()
                                            onPlayOnline(onlineSnapshot.tracks, index)
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            track.title,
                                            color = colors.onSurface,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            track.artist.ifBlank { bridge.t("player.unknownArtist") },
                                            color = colors.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (track.provider.isNotBlank() && track.onlineId.isNotBlank()) {
                                        val ctx = androidx.compose.ui.platform.LocalContext.current
                                        Box(
                                            Modifier.size(28.dp)
                                                .clip(CircleShape)
                                                .springPress().clickable(role = Role.Button, onClickLabel = "下载") {
                                                    requestOnlineTrackDownload(ctx, bridge, track)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            androidx.compose.foundation.Canvas(Modifier.size(13.dp)) {
                                                val ink = colors.onSurfaceVariant.copy(alpha = 0.80f)
                                                val stroke = 1.6.dp.toPx()
                                                val cx = size.width * 0.5f
                                                drawLine(ink, Offset(cx, size.height * 0.12f), Offset(cx, size.height * 0.68f), stroke, StrokeCap.Round)
                                                drawLine(ink, Offset(cx - size.width * 0.24f, size.height * 0.46f), Offset(cx, size.height * 0.70f), stroke, StrokeCap.Round)
                                                drawLine(ink, Offset(cx + size.width * 0.24f, size.height * 0.46f), Offset(cx, size.height * 0.70f), stroke, StrokeCap.Round)
                                                drawLine(ink, Offset(size.width * 0.16f, size.height * 0.88f), Offset(size.width * 0.84f, size.height * 0.88f), stroke, StrokeCap.Round)
                                            }
                                        }
                                    }
                                    PlayTriangleGlyph(colors.onSurfaceVariant, Modifier.size(13.dp))
                                }
                            }
                        }
                    }
                }
            }
            }
            }
            }
        }
    }
}

@Composable
private fun ScopeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.clip(CircleShape)
            .background(if (selected) colors.primaryContainer else colors.onSurface.copy(alpha = 0.06f))
            .springPress().clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(
            label,
            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
internal fun SearchGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val stroke = Stroke(width = size.minDimension * 0.13f, cap = StrokeCap.Round)
        val r = size.minDimension * 0.34f
        val c = Offset(size.width * 0.43f, size.height * 0.43f)
        drawCircle(color, r, c, style = stroke)
        drawLine(
            color,
            Offset(c.x + r * 0.72f, c.y + r * 0.72f),
            Offset(size.width * 0.88f, size.height * 0.88f),
            strokeWidth = stroke.width,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
internal fun CloseGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.minDimension * 0.15f
        val p = size.minDimension * 0.18f
        drawLine(color, Offset(p, p), Offset(size.width - p, size.height - p), w, StrokeCap.Round)
        drawLine(color, Offset(size.width - p, p), Offset(p, size.height - p), w, StrokeCap.Round)
    }
}

@Composable
private fun PlayTriangleGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(size.width * 0.24f, size.height * 0.14f)
            lineTo(size.width * 0.86f, size.height * 0.50f)
            lineTo(size.width * 0.24f, size.height * 0.86f)
            close()
        }
        drawPath(path, color)
    }
}

@Composable
private fun ChevronRightGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.minDimension * 0.15f
        drawLine(color, Offset(size.width * 0.36f, size.height * 0.22f), Offset(size.width * 0.68f, size.height * 0.50f), w, StrokeCap.Round)
        drawLine(color, Offset(size.width * 0.68f, size.height * 0.50f), Offset(size.width * 0.36f, size.height * 0.78f), w, StrokeCap.Round)
    }
}

@Composable
private fun SearchSectionLabel(text: String, colors: androidx.compose.material3.ColorScheme) {
    Text(
        text,
        color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp),
    )
}

/** Pinyin initial for a title's first character; plain A–Z for anything already Latin. */
private fun initialOf(text: String): Char? {
    val first = text.trim().firstOrNull() ?: return null
    if (first.code < 128 && first.isLetter()) return first.uppercaseChar()
    if (first.isDigit()) return '#'
    return runCatching {
        val latin = android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII").transliterate(first.toString())
        latin.firstOrNull { it.code < 128 && it.isLetter() }?.uppercaseChar()
    }.getOrNull()
}

@Composable
private fun LetterChip(label: String, selected: Boolean, colors: androidx.compose.material3.ColorScheme, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) colors.primary.copy(alpha = 0.16f) else colors.onSurface.copy(alpha = 0.06f))
            .springPress().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) colors.primary else colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}
