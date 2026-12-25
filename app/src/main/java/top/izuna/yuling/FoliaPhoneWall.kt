package top.izuna.yuling

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.spatial.SceneGlyph
import top.izuna.yuling.spatial.SceneIcon

private val WALL_RATIOS = floatArrayOf(.72f, .86f, 1.0f, .78f, 1.14f, .90f, .68f, 1.06f)
private val WALL_PLACEHOLDERS = listOf(
    Color(0xFFDCE6F5), Color(0xFFE7E9EE), Color(0xFFD9E4F2),
    Color(0xFFF0E8E4), Color(0xFFE2E0F0), Color(0xFFD7E8E7),
)

private data class PhoneWallEntry(val item: WallItem, val key: String)

private class PhoneWallCovers {
    val covers = mutableStateMapOf<String, ImageBitmap?>()
    val pending = mutableSetOf<String>()
}

/**
 * 手机布局的「Bravais 墙面」：不启动 SpatialMap 的 EGL/GLES 地图渲染器，
 * 用密集错落的小封面卡片铺满整屏（与参考图的墙面一致）；没有顶部四个胶囊入口。
 * 封面按 key 共享一份解码缓存，重复卡片不会重复解码。
 */
@Composable
internal fun FoliaPhoneWall(
    bridge: FoliaBridge,
    items: List<WallItem>,
    dark: Boolean,
    bottomInset: Dp,
    interactive: Boolean,
    playingKey: String? = null,
    focusRequest: Pair<Int, Int>? = null,
    onActivate: (WallItem) -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val safeTop = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
    val gridState = rememberLazyStaggeredGridState()
    val wallScope = rememberCoroutineScope()
    val coverCache = remember { PhoneWallCovers() }
    // 墙面参考图里同一批歌单在墙上重复铺满；条目少时循环补足，条目多时只铺一次。
    val displayItems = remember(items) {
        if (items.isEmpty()) emptyList()
        else {
            val repeats = if (items.size >= 24) 1 else (36 + items.size - 1) / items.size
            buildList {
                repeat(repeats) { cycle ->
                    items.forEachIndexed { index, item ->
                        add(PhoneWallEntry(item, "${item.key}#$cycle-$index"))
                    }
                }
            }
        }
    }
    val playingIndex = remember(displayItems, playingKey) {
        if (playingKey == null) -1 else displayItems.indexOfFirst { it.item.key == playingKey }
    }
    LaunchedEffect(focusRequest) {
        val target = focusRequest ?: return@LaunchedEffect
        val key = items.getOrNull(target.second)?.key ?: return@LaunchedEffect
        val index = displayItems.indexOfFirst { it.item.key == key }
        if (index >= 0) gridState.animateScrollToItem(index)
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = (maxWidth / 102.dp).toInt().coerceIn(3, 8)
        LazyVerticalStaggeredGrid(
            state = gridState,
            columns = StaggeredGridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 8.dp,
                end = 8.dp,
                top = safeTop + 6.dp,
                bottom = bottomInset + 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalItemSpacing = 7.dp,
        ) {
            items(displayItems.size, key = { index -> "phone-wall-${displayItems[index].key}" }) { index ->
                val entry = displayItems[index]
                val ratio = WALL_RATIOS[(entry.key.hashCode() and 0x7fffffff) % WALL_RATIOS.size]
                PhoneWallTile(
                    bridge = bridge,
                    item = entry.item,
                    dark = dark,
                    ratio = ratio,
                    placeholder = WALL_PLACEHOLDERS[(entry.key.hashCode() and 0x7fffffff) % WALL_PLACEHOLDERS.size],
                    enabled = interactive,
                    covers = coverCache,
                    wallScope = wallScope,
                    onClick = { onActivate(entry.item) },
                )
            }
        }
        if (items.isNotEmpty()) {
            // 与平板墙面一致的「定位播放」按钮，点一下滚到当前播放项。
            SceneIcon(
                SceneGlyph.Locate,
                "定位播放",
                dark,
                false,
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(end = 16.dp, bottom = bottomInset + 8.dp),
                enabled = playingIndex >= 0,
            ) {
                if (playingIndex >= 0) wallScope.launch { gridState.animateScrollToItem(playingIndex) }
            }
        }
        if (items.isEmpty()) {
            Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("墙面暂时没有内容", color = ink.copy(alpha = .62f), fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun PhoneWallTile(
    bridge: FoliaBridge,
    item: WallItem,
    dark: Boolean,
    ratio: Float,
    placeholder: Color,
    enabled: Boolean,
    covers: PhoneWallCovers,
    wallScope: kotlinx.coroutines.CoroutineScope,
    onClick: () -> Unit,
) {
    val ink = MaterialTheme.colorScheme.onBackground
    val interaction = remember(item.key) { MutableInteractionSource() }
    LaunchedEffect(item.key, item.path, item.url) {
        if (covers.covers.containsKey(item.key) || item.key in covers.pending) return@LaunchedEffect
        covers.pending += item.key
        wallScope.launch {
            val loaded = runCatching {
                loadGridCover(bridge, GridFlowEntry(item.key, item.title, item.subtitle, item.path, item.url), 256)
            }.getOrNull()
            if (covers.covers.size >= 72) {
                covers.covers.keys.firstOrNull()?.let { oldest -> covers.covers.remove(oldest) }
            }
            covers.covers[item.key] = loaded
            covers.pending -= item.key
        }
    }
    val cover = covers.covers[item.key]
    val hasCover = cover != null
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(ratio)
            .clip(RoundedCornerShape(12.dp))
            .background(if (hasCover) Color(0xFF1A1A1A) else if (dark) Color(0xFF2A2B2F) else placeholder)
            .semantics { contentDescription = "${item.title}，${item.subtitle}" }
            .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
    ) {
        if (cover != null) {
            Image(
                bitmap = cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("♪", color = ink.copy(alpha = .16f), fontSize = 24.sp)
            }
        }
        if (hasCover) {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.42f to Color.Transparent,
                            1f to Color.Black.copy(alpha = .72f),
                        ),
                    )
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                WallTileCaption(item, Color.White)
            }
        } else {
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 7.dp),
            ) {
                WallTileCaption(item, ink.copy(alpha = .82f), subtitleColor = ink.copy(alpha = .56f))
            }
        }
    }
}

@Composable
private fun WallTileCaption(item: WallItem, color: Color, subtitleColor: Color = color.copy(alpha = .78f)) {
    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
        Text(
            text = item.title,
            color = color,
            fontSize = 12.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        if (item.subtitle.isNotBlank()) {
            Text(
                text = item.subtitle,
                color = subtitleColor,
                fontSize = 9.sp,
                lineHeight = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
