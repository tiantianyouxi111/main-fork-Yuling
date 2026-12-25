package top.izuna.yuling

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.izuna.yuling.bridge.CollectionPage
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import kotlinx.coroutines.launch

/**
 * 网格模式下的合集页：不再进入 Rust 墙面（第四张图那种波浪卡片布局），
 * 而是复用第一张图的 Rust 封面流来浏览合集曲目；右上角菜单参考第五张图提供合集操作。
 */
@Composable
internal fun GridCollectionPage(
    bridge: FoliaBridge,
    cache: CollectionCache,
    item: WallItem,
    fallbackCover: String,
    dark: Boolean,
    bottomInset: Dp,
    onBack: () -> Unit,
    onPlayTracks: (List<LibraryTrack>, Int) -> Unit,
    action: (() -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val collectionKey = item.key
    DisposableEffect(cache, collectionKey) {
        cache.pin(collectionKey)
        cache.request(collectionKey, item.title, fallbackCover)
        onDispose { cache.unpin(collectionKey) }
    }
    val page = cache.peek(collectionKey) ?: CollectionPage(collectionKey, item.title, true, "", emptyList())
    val tracks = page.tracks
    val entries = remember(tracks, fallbackCover) {
        tracks.mapIndexed { index, track ->
            val coverUrl = track.coverUrl.ifBlank { fallbackCover }
            GridFlowEntry(
                key = "$index:${track.provider}:${track.onlineId}:${track.id}",
                title = track.title.ifBlank { "未知歌曲" },
                subtitle = track.artist.ifBlank { "未知歌手" },
                path = track.path,
                url = coverUrl,
            )
        }
    }
    var focusedIndex by remember(collectionKey) { mutableIntStateOf(0) }
    var sheetOpen by remember(collectionKey) { mutableStateOf(false) }
    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val pageTitle = page.title.ifBlank { item.title }
    val focused = entries.getOrNull(focusedIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0)))
    BackHandler {
        if (sheetOpen) sheetOpen = false else onBack()
    }

    // Root claims pointer hits so the grid home underneath never receives stray taps/drags.
    Surface(
        Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
        color = MaterialTheme.colorScheme.background,
    ) {
        Box(Modifier.fillMaxSize()) {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val tall = maxHeight >= 560.dp
                Column(
                    Modifier.fillMaxSize().padding(top = safeTop + 60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(40.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val backInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier.size(36.dp)
                                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = .07f), CircleShape)
                                .clickable(interactionSource = backInteraction, indication = null, onClick = onBack),
                            contentAlignment = Alignment.Center,
                        ) {
                            BackGlyph(MaterialTheme.colorScheme.onBackground)
                        }
                        Text(
                            text = pageTitle,
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        val menuInteraction = remember { MutableInteractionSource() }
                        Box(
                            Modifier.size(36.dp)
                                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = .07f), CircleShape)
                                .clickable(interactionSource = menuInteraction, indication = null) { sheetOpen = true },
                            contentAlignment = Alignment.Center,
                        ) {
                            MoreGlyph(MaterialTheme.colorScheme.onBackground)
                        }
                    }
                    if (entries.isEmpty()) {
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(horizontal = 32.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                when {
                                    page.loading -> Text(
                                        text = "正在读取歌单…",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 15.sp,
                                    )
                                    page.error.isNotEmpty() -> {
                                        Text(
                                            text = "歌单读取失败",
                                            color = MaterialTheme.colorScheme.onBackground,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = page.error,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                                            fontSize = 13.sp,
                                            lineHeight = 19.sp,
                                            textAlign = TextAlign.Center,
                                        )
                                        PillButton("重新加载") {
                                            cache.request(collectionKey, item.title, fallbackCover, force = true)
                                        }
                                    }
                                    else -> Text(
                                        text = "这个歌单还没有歌曲",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontSize = 15.sp,
                                    )
                                }
                            }
                        }
                    } else {
                        if (tall) Spacer(Modifier.height(4.dp))
                        key(collectionKey) {
                            Grid3DStage(
                                bridge = bridge,
                                entries = entries,
                                dark = dark,
                                focusedIndex = focusedIndex,
                                onFocusedChange = { focusedIndex = it },
                                focusRequest = null,
                                interactive = !sheetOpen,
                                onActivate = { entry ->
                                    val index = entries.indexOfFirst { it.key == entry.key }
                                    if (index >= 0) onPlayTracks(tracks, index)
                                },
                                modifier = Modifier.fillMaxWidth().weight(1f),
                            )
                        }
                        Column(
                            Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 24.dp),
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
                                Text(
                                    text = "· ${focused.subtitle}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .72f),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    Box(Modifier.height(bottomInset))
                }
            }
            if (sheetOpen) {
                val scrimInteraction = remember { MutableInteractionSource() }
                Box(
                    Modifier.fillMaxSize()
                        .background(Color.Black.copy(alpha = if (dark) .48f else .28f))
                        .clickable(interactionSource = scrimInteraction, indication = null) { sheetOpen = false }
                )
                GridCollectionSheet(
                    bridge = bridge,
                    itemTitle = pageTitle,
                    tracks = tracks,
                    coverEntry = entries.getOrNull(focusedIndex.coerceIn(0, (entries.size - 1).coerceAtLeast(0))),
                    dark = dark,
                    bottomInset = bottomInset,
                    onClose = { sheetOpen = false },
                    onPlayAll = {
                        if (tracks.isNotEmpty()) {
                            onPlayTracks(tracks, 0)
                            sheetOpen = false
                        }
                    },
                    onShuffle = {
                        if (tracks.isNotEmpty()) {
                            onPlayTracks(tracks.shuffled(), 0)
                            sheetOpen = false
                        }
                    },
                    onEnqueue = {
                        action {
                            check(tracks.isNotEmpty()) { "该歌单暂时没有曲目" }
                            bridge.enqueueNext(tracks)
                        }
                        sheetOpen = false
                    },
                    onReload = {
                        cache.request(collectionKey, item.title, fallbackCover, force = true)
                        sheetOpen = false
                    },
                    onDownload = {
                        scope.launch {
                            requestQueueDownload(context, bridge, tracks, "歌单")
                            sheetOpen = false
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PillButton(label: String, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .padding(top = 4.dp)
            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = .08f), RoundedCornerShape(18.dp))
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 9.dp),
    ) {
        Text(label, color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun GridCollectionSheet(
    bridge: FoliaBridge,
    itemTitle: String,
    tracks: List<LibraryTrack>,
    coverEntry: GridFlowEntry?,
    dark: Boolean,
    bottomInset: Dp,
    onClose: () -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onEnqueue: () -> Unit,
    onReload: () -> Unit,
    onDownload: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val sheetBg = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (dark) .97f else .98f)
    val cover by produceState<ImageBitmap?>(initialValue = null, bridge, coverEntry?.key) {
        value = coverEntry?.let { entry -> loadGridCover(bridge, entry) }
    }
    val consumeInteraction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = bottomInset + 12.dp)
            .background(sheetBg, RoundedCornerShape(28.dp))
            .clickable(interactionSource = consumeInteraction, indication = null) {}
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.width(38.dp).height(4.dp).background(ink.copy(alpha = .16f), RoundedCornerShape(2.dp)))
        Spacer(Modifier.height(14.dp))
        val corner = RoundedCornerShape(18.dp)
        Box(
            Modifier.size(116.dp).clip(corner).background(ink.copy(alpha = .08f)),
            contentAlignment = Alignment.Center,
        ) {
            val bitmap = cover
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text("♪", color = ink.copy(alpha = .32f), fontSize = 34.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = itemTitle,
            color = ink,
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "${tracks.size} 首歌曲",
            color = ink.copy(alpha = .58f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 3.dp),
        )
        Spacer(Modifier.height(14.dp))
        val pillBg = if (dark) Color.White else ink
        val pillFg = if (dark) Color(0xFF141318) else MaterialTheme.colorScheme.background
        Row(
            Modifier.fillMaxWidth().height(52.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val playInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).fillMaxHeight()
                    .background(pillBg, RoundedCornerShape(26.dp))
                    .clickable(interactionSource = playInteraction, indication = null, onClick = onPlayAll),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PlayGlyph(pillFg, 15.dp)
                    Text("播放全部", color = pillFg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.width(8.dp))
            val shuffleInteraction = remember { MutableInteractionSource() }
            Box(
                Modifier.size(52.dp)
                    .background(ink.copy(alpha = .08f), CircleShape)
                    .clickable(interactionSource = shuffleInteraction, indication = null, onClick = onShuffle),
                contentAlignment = Alignment.Center,
            ) {
                ShuffleGlyph(ink.copy(alpha = .86f))
            }
        }
        Spacer(Modifier.height(8.dp))
        SheetActionRow("加入播放队列", 1, ink, onEnqueue)
        SheetActionRow("重新加载", 2, ink, onReload)
        SheetActionRow("下载全部", 3, ink, onDownload)
        Spacer(Modifier.height(2.dp))
        val cancelInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier.fillMaxWidth().height(46.dp)
                .clickable(interactionSource = cancelInteraction, indication = null, onClick = onClose),
            contentAlignment = Alignment.Center,
        ) {
            Text("取消", color = ink.copy(alpha = .58f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun SheetActionRow(label: String, glyph: Int, ink: Color, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().height(48.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(18.dp)) {
            val c = ink.copy(alpha = .86f)
            val w = size.width
            val h = size.height
            val stroke = 1.7.dp.toPx()
            when (glyph) {
                1 -> {
                    // queue lines + plus
                    drawLine(c, Offset(w * .16f, h * .28f), Offset(w * .62f, h * .28f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .16f, h * .5f), Offset(w * .52f, h * .5f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .16f, h * .72f), Offset(w * .46f, h * .72f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .76f, h * .36f), Offset(w * .76f, h * .72f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .58f, h * .54f), Offset(w * .94f, h * .54f), stroke, StrokeCap.Round)
                }
                2 -> {
                    // reload arc + arrow
                    drawArc(
                        color = c,
                        startAngle = -55f,
                        sweepAngle = 290f,
                        useCenter = false,
                        topLeft = Offset(w * .14f, h * .14f),
                        size = androidx.compose.ui.geometry.Size(w * .72f, h * .72f),
                        style = Stroke(stroke, cap = StrokeCap.Round),
                    )
                    drawLine(c, Offset(w * .50f, h * .06f), Offset(w * .78f, h * .22f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .78f, h * .22f), Offset(w * .64f, h * .48f), stroke, StrokeCap.Round)
                }
                else -> {
                    // download arrow into tray
                    drawLine(c, Offset(w * .5f, h * .12f), Offset(w * .5f, h * .64f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .28f, h * .44f), Offset(w * .5f, h * .66f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .72f, h * .44f), Offset(w * .5f, h * .66f), stroke, StrokeCap.Round)
                    drawLine(c, Offset(w * .16f, h * .84f), Offset(w * .84f, h * .84f), stroke, StrokeCap.Round)
                }
            }
        }
        Spacer(Modifier.width(9.dp))
        Text(label, color = ink.copy(alpha = .9f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun BackGlyph(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val stroke = 1.9.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * .58f, h * .18f), Offset(w * .28f, h * .5f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .28f, h * .5f), Offset(w * .58f, h * .82f), stroke, StrokeCap.Round)
    }
}

@Composable
private fun MoreGlyph(color: Color) {
    Canvas(Modifier.size(18.dp)) {
        val r = 1.5.dp.toPx()
        val cy = size.height * .5f
        drawCircle(color, r, Offset(size.width * .24f, cy))
        drawCircle(color, r, Offset(size.width * .5f, cy))
        drawCircle(color, r, Offset(size.width * .76f, cy))
    }
}

@Composable
private fun PlayGlyph(color: Color, glyphSize: androidx.compose.ui.unit.Dp = 18.dp) {
    Canvas(Modifier.size(glyphSize)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * .22f, h * .14f)
            lineTo(w * .86f, h * .5f)
            lineTo(w * .22f, h * .86f)
            close()
        }
        drawPath(path, color)
    }
}

@Composable
private fun ShuffleGlyph(color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.7.dp.toPx()
        val w = size.width
        val h = size.height
        drawLine(color, Offset(w * .12f, h * .28f), Offset(w * .42f, h * .28f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .42f, h * .28f), Offset(w * .62f, h * .72f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .62f, h * .72f), Offset(w * .88f, h * .72f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .12f, h * .72f), Offset(w * .42f, h * .72f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .42f, h * .72f), Offset(w * .62f, h * .28f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .62f, h * .28f), Offset(w * .88f, h * .28f), stroke, StrokeCap.Round)
        // arrow heads
        drawLine(color, Offset(w * .76f, h * .14f), Offset(w * .90f, h * .28f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .90f, h * .28f), Offset(w * .76f, h * .42f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .76f, h * .58f), Offset(w * .90f, h * .72f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * .90f, h * .72f), Offset(w * .76f, h * .86f), stroke, StrokeCap.Round)
    }
}
