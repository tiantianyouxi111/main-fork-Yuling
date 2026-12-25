package top.izuna.yuling

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.izuna.yuling.bridge.CoverAsk
import top.izuna.yuling.bridge.CoverLookup
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.LibraryTrack
import top.izuna.yuling.bridge.TransportState
import top.izuna.yuling.spatial.SpatialItem
import top.izuna.yuling.spatial.SpatialMap
import top.izuna.yuling.spatial.SpatialCoverSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun FoliaSpatialWall(bridge: FoliaBridge,items: List<WallItem>,shell: Shell,
    onOpen: (WallItem)->Unit,onPlayTracks: (List<LibraryTrack>, Int)->Unit,onToggle: ()->Unit,action: (() -> Unit)->Unit,bottomInset: Dp = 0.dp,onFramePresented: () -> Unit = {},onCollectionVisible: (Boolean) -> Unit = {},
    savedCollectionKey: String? = null,savedCollectionStyle: Int = 2,onCollectionStateChanged: (String?, Int) -> Unit = { _, _ -> },
    layoutMode: String = "wall", homeLoading: Boolean = false, homeError: String = "", scanRunning: Boolean = false) {
    val gridMode = layoutMode == "grid"
    val context=LocalContext.current
    val store=remember { context.getSharedPreferences("spatial-map",0) }
    var hidden by remember { mutableStateOf(store.getStringSet("hidden",emptySet())!!.toSet()) }
    var favorites by remember { mutableStateOf(store.getStringSet("favorites",emptySet())!!.toSet()) }
    val visible=remember(items,hidden) { items.filter { it.key !in hidden } }
    val lookup=rememberUpdatedState(remember(items) { items.associateBy { it.key } })
    val coverSources = rememberUpdatedState(remember(items) {
        items.associateBy { SpatialCoverSource.key(it.path, it.url) }
    })
    val scope=rememberCoroutineScope()
    val collections=remember(bridge,scope) { CollectionCache(bridge,scope) }
    val warmKeys=remember(visible) { visible.filter {it.kind !in setOf("song","explore-song","fm")}.take(2) }
    LaunchedEffect(warmKeys) { warmKeys.forEach {collections.request(it.key,it.title,it.url)} }
    val source=remember(bridge) { { key: String ->
        val item=coverSources.value[key]
        if(item==null || (item.path.isEmpty()&&item.url.isEmpty())) null
        else {
            val requestKey="spatial-original:${SpatialCoverSource.version(key)}"
            bridge.requestCovers(listOf(CoverAsk(requestKey,item.path,item.url,768,768)))
            // 只短等一会儿：拿不到就算「还没到」，交给渲染循环下一帧再要。
            // 以前这里死等 2.5 秒，几张封面就能把 4 个解码线程全占满，新设备首开就是这么卡的。
            val until=System.nanoTime()+700_000_000L
            var result: ByteArray?=null
            var settled=false
            while(!Thread.currentThread().isInterrupted && System.nanoTime()<until) {
                when(val found=bridge.coverLookup(requestKey)) {
                    is CoverLookup.Ready -> { result=found.bytes;settled=true;break }
                    is CoverLookup.Missing -> { settled=true;break }
                    is CoverLookup.Pending -> Thread.sleep(8)
                }
            }
            if(result==null && !settled) throw top.izuna.yuling.spatial.DailySpatialCovers.Pending()
            result
        }
    } }
    // exploreTracks clones the Rust feed and converts a whole section across UniFFI.
    // Resolve identities once per catalogue, off the UI thread, rather than per card/tick.
    val identities by produceState<Map<String, Pair<String, String>>>(emptyMap(), bridge, items) {
        value=withContext(Dispatchers.IO) {
            buildMap {
                for ((section,cards) in items.filter { it.kind=="explore-song" }.groupBy { it.section }) {
                    val tracks=bridge.exploreTracks(section)
                    for (card in cards) tracks.getOrNull(card.index)?.let { put(card.key,it.provider to it.onlineId) }
                }
            }
        }
    }
    val playback=shell.playback
    val playingKey=remember(visible,identities,playback.trackId,playback.provider,playback.onlineId) {
        val online=playback.provider to playback.onlineId
        visible.firstOrNull { item ->
            when(item.kind) {
                "song" -> item.key==playback.trackId.toString()
                "explore-song" -> identities[item.key]==online
                else -> false
            }
        }?.key
    }
    val spatialItems = remember(visible) {
        visible.map { SpatialItem(it.key,it.title,it.subtitle,SpatialCoverSource.key(it.path,it.url),it.path,it.kind !in setOf("song","explore-song","fm")) }
    }
    var focusNonce by remember { mutableIntStateOf(0) }
    var focusRequest by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var openCollectionNonce by remember { mutableIntStateOf(0) }
    var openCollectionRequest by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var insideCollection by remember { mutableStateOf(false) }
    var insideAlbum by remember { mutableStateOf(false) }
    // 网格模式下打开合集：不再挂 Rust 墙面，直接用同一个 Rust 封面流 + 合集操作面板。
    var gridCollectionItem by remember { mutableStateOf<WallItem?>(null) }
    fun openGridCollection(key: String) {
        lookup.value[key]?.let { item ->
            collections.request(item.key, item.title, item.url)
            gridCollectionItem = item
        }
    }
    val homeFrost = rememberFrostBackdrop()
    val dark = LocalFoliaDark.current
    val navigation = LocalCornerNavigation.current
    val phoneLayout = LocalDeviceLayout.current == DeviceLayout.PHONE
    val homeSession = remember(spatialItems, playingKey, gridMode, phoneLayout) {
        if (spatialItems.isEmpty()) null else SearchSession(
            items = spatialItems,
            playingKey = playingKey,
            scopeTitle = "当前主页",
            onJumpToIndex = { idx -> focusRequest = (++focusNonce) to idx },
            onActivateItem = { item ->
                if (item.collection) {
                    lookup.value[item.key]?.let { collections.request(it.key, it.title, it.url) }
                    if (gridMode || phoneLayout) openGridCollection(item.key)
                    else scope.launch {
                        kotlinx.coroutines.delay(110)
                        openCollectionRequest = (++openCollectionNonce) to item.key
                    }
                } else {
                    lookup.value[item.key]?.let(onOpen)
                }
            },
            onPlayOnline = onPlayTracks,
        )
    }
    DisposableEffect(navigation, homeSession, insideCollection, insideAlbum, gridCollectionItem) {
        val visibleHome = if (!insideCollection && !insideAlbum && gridCollectionItem == null) homeSession else null
        navigation?.homeSearchSession = visibleHome
        onDispose {
            if (navigation?.homeSearchSession === visibleHome) navigation?.homeSearchSession = null
        }
    }
    LaunchedEffect(navigation?.searchOpen) {
        if (navigation?.searchOpen == true && !insideCollection && !insideAlbum && gridCollectionItem == null) {
            visible.filter { it.kind !in setOf("song", "explore-song", "fm") }.forEach {
                collections.request(it.key, it.title, it.url)
            }
        }
    }
    if (gridMode || phoneLayout) {
        Box(Modifier.fillMaxSize()) {
            if (gridMode) {
                FoliaGridHome(
                    bridge = bridge,
                    items = visible,
                    dark = dark,
                    bottomInset = bottomInset,
                    focusRequest = focusRequest,
                    homeLoading = homeLoading,
                    homeError = homeError,
                    scanRunning = scanRunning,
                    interactive = gridCollectionItem == null,
                    onActivate = { item ->
                        if (item.kind in setOf("song", "explore-song", "fm")) {
                            onOpen(item)
                        } else {
                            openGridCollection(item.key)
                        }
                    },
                )
            } else {
                // 手机端墙面不走 OpenGL 地图舞台：直接铺一层 Compose 错落封面墙，
                // 避免部分手机驱动上 EGL/GLES 初始化失败显示「地图渲染初始化失败」。
                FoliaPhoneWall(
                    bridge = bridge,
                    items = visible,
                    dark = dark,
                    bottomInset = bottomInset,
                    playingKey = playingKey,
                    focusRequest = focusRequest,
                    interactive = gridCollectionItem == null,
                    onActivate = { item ->
                        if (item.kind in setOf("song", "explore-song", "fm")) {
                            onOpen(item)
                        } else {
                            openGridCollection(item.key)
                        }
                    },
                )
            }
            gridCollectionItem?.let { target ->
                key(target.key) {
                    GridCollectionPage(
                        bridge = bridge,
                        cache = collections,
                        item = target,
                        fallbackCover = target.url,
                        dark = dark,
                        bottomInset = bottomInset,
                        onBack = { gridCollectionItem = null },
                        onPlayTracks = onPlayTracks,
                        action = action,
                    )
                }
            }
        }
    } else Box(Modifier.fillMaxSize().frostSource(homeFrost)) {
            SpatialMap(
                bottomInset=bottomInset,
                onFramePresented={ homeFrost.sourceFramePresented(); onFramePresented() },
                items=spatialItems,
                dark=dark,playingKey=playingKey,playing=shell.playback.state==TransportState.PLAYING,
                onCollectionVisible={ visibleNow ->
                    insideCollection = visibleNow
                    onCollectionVisible(visibleNow)
                },
                onAlbumVisible={ insideAlbum=it },
                savedCollectionKey=savedCollectionKey,
                savedCollectionStyle=savedCollectionStyle,
                onCollectionStateChanged=onCollectionStateChanged,
                focusRequest=focusRequest,
                openCollectionRequest=openCollectionRequest,
                onPreload={ item -> lookup.value[item.key]?.let {collections.request(it.key,it.title,it.url)} },
                collectionContent={ item, style, interactive, active, expanded ->
                    CollectionDetail(bridge,collections,item,style,interactive,active,expanded,shell,bottomInset,lookup.value[item.key]?.url.orEmpty(),
                        onFramePresented,onPlayTracks,onToggle,action)
                },
                albumContent={ key ->
                    val card = lookup.value[key]
                    val matches = key == playingKey || (card?.kind == "explore-song" &&
                        identities[key] == (playback.provider to playback.onlineId))
                    // 展开的这张卡本来就在放这首歌，那它现在就是整屏播放页：自动切到下一首之后也要
                    // 继续用用户选的样式（糖果/烟花），不能因为 playingKey 换了一首就缩回原生渲染。
                    var player by remember(key) { mutableStateOf(false) }
                    if (matches) player = true
                    MonetLyrics(bridge, playback, dark, player, card?.kind == "fm")
                },
                source=source,onPlay={ item -> lookup.value[item.key]?.let(onOpen) },onToggle=onToggle,
                onNext={ item -> scope.launch {
                    try {
                        val target=lookup.value[item.key] ?: return@launch
                        val tracks=withContext(Dispatchers.IO) { when(target.kind) {
                            "song" -> listOfNotNull(shell.tracks.getOrNull(target.index))
                            "explore-song" -> listOfNotNull(bridge.exploreTracks(target.section).getOrNull(target.index))
                            "fm" -> bridge.personalFm()
                            else -> {
                                bridge.beginCollection(target.key)
                                var page=bridge.collectionPage(target.key)
                                // 最多等 3 秒（原来 sleep 死等 8 秒，点「下一首播放」会像没反应）。
                                var tries=0
                                while(page.tracks.isEmpty()&&page.loading&&tries<20) {
                                    delay(150);page=bridge.collectionPage(target.key);tries++
                                }
                                page.tracks
                            }
                        } }
                        action { check(tracks.isNotEmpty()) { "该卡片暂时没有可加入队列的曲目" };bridge.enqueueNext(tracks) }
                    } catch(error: Exception) { action { throw error } }
                } },
                isFavorite={ it.key in favorites },
                onFavorite={ item ->
                    val adding = item.key !in favorites
                    favorites=if(adding) favorites+item.key else favorites-item.key
                    store.edit().putStringSet("favorites",favorites).apply()
                    },
                onDislike={ item -> hidden=hidden+item.key;store.edit().putStringSet("hidden",hidden).apply() },
                onRename={ item ->
                    val target = lookup.value[item.key]
                    if (target?.kind == "song") {
                        shell.tracks.getOrNull(target.index)?.let { FoliaApp.from(context).renamingTrack = it }
                    }
                },
                onDownload={ item ->
                    val target = lookup.value[item.key]
                    if (target?.kind == "song") {
                        shell.tracks.getOrNull(target.index)?.let {
                            requestOnlineTrackDownload(context, bridge, it)
                        }
                    }
                },
            )
    }
}
