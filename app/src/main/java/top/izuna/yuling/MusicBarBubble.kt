package top.izuna.yuling

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.roundToInt
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import top.izuna.yuling.spatial.drawSceneGlyph
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import top.izuna.yuling.bridge.FoliaBridge
import top.izuna.yuling.bridge.PlaybackSnapshot
import top.izuna.yuling.bridge.PlaybackIssue
import top.izuna.yuling.bridge.TransportState
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal val MusicBarDockSide = 24.dp
internal val MusicBarDockBottom = 28.dp
internal val MusicBarPanelSide = 10.dp

/** Observe the clipped player panel, including touches consumed by its transport controls. */
@Composable
private fun Modifier.musicBarIdleTimeout(enabled: Boolean, interaction: Int, timeoutMs: Long, onTimeout: () -> Unit): Modifier {
    var touching by remember { mutableStateOf(false) }
    var releases by remember { mutableIntStateOf(0) }
    val timeout by rememberUpdatedState(onTimeout)
    if (enabled) LaunchedEffect(touching, releases, interaction, timeoutMs) {
        if (!touching) {
            val lastRelease = releases
            delay(timeoutMs)
            if (!touching && releases == lastRelease) timeout()
        }
    }
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touching = true
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val inside = event.changes.any { change ->
                        change.pressed && change.position.x >= 0 && change.position.x < size.width &&
                            change.position.y >= 0 && change.position.y < size.height
                    }
                    if (touching && !inside) releases++
                    touching = inside
                } while (event.changes.any { it.pressed })
            } finally {
                if (touching) releases++
                touching = false
            }
        }
    }
}

@Composable
internal fun MusicBarBubble(
    bridge: FoliaBridge, playback: PlaybackSnapshot, frost: FrostBackdrop,
    expanded: Boolean, onExpanded: (Boolean) -> Unit, onToggle: () -> Unit,
    action: (() -> Unit) -> Unit, dockLeft: Boolean, lyrics: BubbleLyricsState,
) {
    val gate = LocalGripGate.current
    val app = FoliaApp.from(LocalContext.current)
    val viewport = LocalLyricsViewport.current
    val navigation = LocalCornerNavigation.current
    val lyricsStyle = LyricsStyleStore.ensureLoaded(LocalContext.current)
    // 心象 / 镜台 are full-stage visualizers: never fuse the player card onto their stage.
    val stagePage = (lyricsStyle == "cadenza" || lyricsStyle == "diorama") &&
        navigation?.lyricsRequested == true
    val fused = viewport.landscape && navigation?.lyricsRequested == true &&
        lyricsStyle != "nebbia" && lyricsStyle != "candy" && lyricsStyle != "hanabi" &&
        lyricsStyle != "cadenza" && lyricsStyle != "diorama"
    val flight = remember { DockFlight(dockLeft) }
    val motion = remember { CornerMotion(bottomOrigin = true, initiallyOpen = expanded, flight = flight) }
    val frame = remember { mutableIntStateOf(0) }
    frame.intValue
    val displaySettings = FoliaApp.from(LocalContext.current).displaySettings
    val centerExpanded = displaySettings.centerMusicBarEnabled
    // 光丝：随机形态按这首歌固定，播放条浮光跟设置里的形态与配色走。
    val silkShape = remember(displaySettings.silkShape, playback.trackId, playback.title) {
        resolveSilkShape(displaySettings.silkShape, "${playback.trackId}|${playback.title}")
    }
    val normalWidth = (viewport.width-viewport.left-viewport.right-20f).coerceIn(50f,420f)
    val side = flight.rightShare
    val dockWeight = 1f-motion.progress
    val effectiveSide = if (centerExpanded) side*dockWeight + .5f*(1f-dockWeight) else side
    val normalLeft = viewport.left+10f +
        (viewport.width-viewport.left-viewport.right-20f-normalWidth)*effectiveSide - 14f*(2f*side-1f)*dockWeight
    val normalBottom = viewport.height-viewport.bottom-20f - (8f+16f*4f*side*(1f-side))*dockWeight
    val presentation = rememberPlayerReflow(if (fused)
        PlayerReflowTarget(viewport.cardX,viewport.cardY+viewport.cardHeight,viewport.cardWidth,1f)
        else PlayerReflowTarget(normalLeft,normalBottom,normalWidth,0f))
    val coverFrost=rememberFrostBackdrop()
    val pose by presentation
    DisposableEffect(navigation,presentation,coverFrost) {
        navigation?.playerPresentation=presentation
        navigation?.cardFrost=coverFrost
        onDispose { navigation?.let { if(it.playerPresentation === presentation) { it.playerPresentation=null; it.cardFrost=null } } }
    }
    val fusion = rememberUpdatedState(pose.fusion.coerceIn(0f,1f))
    val reflowing = fused || fusion.value > .0001f
    // Return the same panel to portrait before resuming the original dock intention.
    val opened = expanded || reflowing
    val openIntent by rememberUpdatedState(opened)
    val dockIntent by rememberUpdatedState(dockLeft)
    var pressed by remember { mutableStateOf(false) }
    var queueOpen by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    var geometry by remember { mutableIntStateOf(0) }
    val travelling by remember { derivedStateOf { frame.intValue; !motion.docked } }
    val active = opened || travelling
    val lyricsHeld = lyrics.entry != null
    LaunchedEffect(expanded) { if (!expanded) queueOpen = false }
    SideEffect { navigation?.queueOpen = queueOpen && expanded && !reflowing }
    DisposableEffect(navigation) { onDispose { navigation?.queueOpen = false } }
    PinMusicBarSide(lyricsHeld || reflowing || queueOpen)
    // Wake against the last intent actually stepped, including A → B → A between frames.
    LaunchedEffect(motion) {
        fun intent() = BubbleIntent(openIntent, dockIntent, pressed, geometry, gate?.pinned == true)
        var stepped: BubbleIntent? = null
        while (isActive) {
            snapshotFlow { intent() }.first { it != stepped }
            var last = System.nanoTime()
            do {
                val moving = withFrameNanos { now ->
                    val dt = (now - last) / 1e9f
                    last = now
                    val current = intent()
                    stepped = current
                    if (!current.pinned && !current.pressed) flight.targetLeft = current.left
                    val flying = !current.pinned && flight.step(dt)
                    val morphing = motion.step(current.open, dt, current.pressed)
                    frame.intValue++
                    flying || morphing
                }
            } while (moving)
        }
    }

    val source = playback.artSource()
    val cover by key(source?.owner) {
        produceState<ImageBitmap?>(null, bridge, source) {
            value = source?.let { bridge.readArtwork(it) { bytes -> decodeCover(bytes, 512) } }
        }
    }
    val providerNames by produceState<Map<String, String>>(emptyMap(), bridge) {
        value = withContext(Dispatchers.IO) {
            runCatching { bridge.platforms().associate { it.id to it.shortName } }.getOrDefault(emptyMap())
        }
    }
    val qualityId by produceState("", bridge, playback.provider, playback.trackId, playback.onlineId) {
        value = withContext(Dispatchers.IO) { runCatching { bridge.audioQuality() }.getOrDefault("") }
    }
    val trackBadge = remember(playback.provider, playback.path, providerNames, qualityId) {
        if (playback.provider.isBlank()) {
            val ext = playback.path.substringAfterLast('.', "").uppercase().takeIf { it.length in 2..5 } ?: "AUDIO"
            ext to "本地音乐"
        } else {
            val qualityLabel = when (qualityId) {
                "hires" -> "Hi-Res"
                "lossless" -> "无损"
                "ultra" -> "超高品质"
                "high" -> "高品质"
                "standard" -> "标准"
                else -> "在线"
            }
            qualityLabel to (providerNames[playback.provider] ?: playback.provider)
        }
    }
    val issueText = when (playback.issue) {
        PlaybackIssue.SUBSCRIPTION_REQUIRED -> bridge.t("status.songSubscriptionRequired")
            .replace("{{provider}}", providerNames[playback.provider] ?: playback.provider)
        PlaybackIssue.CUSTOM_SOURCE_UNAVAILABLE -> bridge.t("status.customSourceUnavailable")
        null -> null
    }
    val previewText = when {
        playback.queueLength == 0 -> ""
        issueText != null -> issueText
        playback.loading -> bridge.t("home.loading")
        else -> playback.currentLyric ?: bridge.t("ui.noLyricsAvailable")
    }
    val density = LocalDensity.current
    val clearance = LocalPlayerClearance.current
    var seekHeld by remember { mutableStateOf(false) }
    val f = fusion.value
    val artSize = 48f + (pose.width-48f)*f
    val bodyHeight = 120f + (artSize+96f-120f)*f
    LaunchedEffect(interaction, seekHeld, pressed) {
        if (interaction > 0 || seekHeld || pressed) navigation?.bumpNebbiaInteraction()
    }
    val hideForLyricsMenu = viewport.landscape &&
        (lyricsStyle == "nebbia" || lyricsStyle == "candy" || lyricsStyle == "hanabi") && navigation?.lyricsMenuOpen == true
    val hideForImmersive = !fused && !stagePage && navigation?.nebbiaChromeHidden == true &&
        navigation.lyricsRequested && !seekHeld && !queueOpen && !pressed
    val hideBar = hideForLyricsMenu || hideForImmersive
    LaunchedEffect(navigation?.nebbiaChromeHidden, expanded) {
        if (expanded && navigation?.nebbiaChromeHidden == true && !hideForLyricsMenu && !stagePage) onExpanded(false)
    }
    val menuVisibility by animateFloatAsState(
        targetValue = if (hideBar) 0f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "musicBarMenuVisibility",
    )
    SideEffect {
        if (clearance != null) with(density) {
            clearance.gap=8.dp.toPx(); clearance.ceiling=viewport.top.dp.toPx()
            clearance.panel=if (expanded && !reflowing && !hideBar) Rect(pose.left.dp.toPx(),
                (pose.bottom-bodyHeight-SeekHeight.value-SeekGap.value).dp.toPx(),
                (pose.left+pose.width).dp.toPx(),pose.bottom.dp.toPx()) else Rect.Zero
        }
    }
    DisposableEffect(clearance, navigation) { onDispose {
        clearance?.panel=Rect.Zero
    } }
    BackHandler(expanded && !queueOpen && !lyricsHeld && navigation?.modalOpen != true && navigation?.insideAlbum != true) { onExpanded(false) }
    Box(Modifier.fillMaxSize().graphicsLayer {
        alpha = menuVisibility
        translationY = (1f - menuVisibility) * 20.dp.toPx()
    }) {
        if (menuVisibility > 0.01f) {
        val queueAnchorBottom = pose.bottom - bodyHeight - SeekHeight.value - SeekGap.value - 8f
        val queueMaxHeight = (queueAnchorBottom - viewport.top - 12f).coerceAtLeast(180f)
        PlaybackQueueOverlay(
            open = queueOpen && expanded && !reflowing,
            bridge = bridge,
            playback = playback,
            frost = frost,
            leftDp = pose.left,
            bottomDp = queueAnchorBottom,
            widthDp = pose.width,
            maxHeightDp = queueMaxHeight,
            onDismiss = { queueOpen = false; interaction++ },
            onPlayIndex = { idx -> interaction++; action { bridge.playIndex(idx) } },
            onRemoveIndex = { idx -> interaction++; action { bridge.removeQueueItem(idx) } },
            onCycleRepeat = { interaction++; action { bridge.cycleRepeat() } },
        )
        val panelWidth = pose.width.dp
        CornerBubble(
            modifier = Modifier.absoluteOffset {
                frame.intValue
                IntOffset(pose.left.dp.roundToPx(), (pose.bottom-motion.layoutHeight).dp.roundToPx())
            }.wrapContentSize(Alignment.TopStart, unbounded=true).requiredWidth(panelWidth)
                .heightIn(max=maxOf(viewport.height,pose.width+96f,120f).dp),
            motion = motion, frame = frame, active = active, right = true, liveHeight = true,
            frost = frost, dark = LocalFoliaDark.current, avatar = cover,
            silkHalo = displaySettings.silkHaloEnabled, silkShape = silkShape, silkPalette = displaySettings.silkPalette,
            label = "展开播放条", title = null, artworkPlaceholder = { RecordSleeve() },
            onPressed = { pressed = it },
            onGeometryChanged = { Snapshot.withoutReadObservation { geometry++ } },
            onClick = { interaction++; navigation?.nebbiaChromeHidden = false; onExpanded(true) },
        ) {
            // Keep the outgoing body alive until the same outline has finished docking.
            val recover = if (opened) Modifier else Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    // Reverse on contact even over a transport button that is folding away.
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
                    navigation?.nebbiaChromeHidden = false
                    onExpanded(true)
                }
            }
            val inLyricsPage = (lyrics.entry?.openRequested == true) || (navigation?.lyricsRequested == true)
            BubblePlayerPanel(
                playback, cover, motion, frame, opened, lyrics, fusion, coverFrost,
                canFold = (!lyricsHeld || stagePage) && !reflowing,
                queueOpen = queueOpen,
                inLyricsPage = inLyricsPage,
                stagePage = stagePage,
                silkHalo = displaySettings.silkHaloEnabled,
                silkShape = silkShape, silkPalette = displaySettings.silkPalette,
                qualityTag = trackBadge.first,
                sourceTag = trackBadge.second,
                onToggleQueue = { interaction++; queueOpen = !queueOpen },
                onFold = { if ((!lyricsHeld || stagePage) && !reflowing) { queueOpen = false; onExpanded(false) } },
                onPrevious = { interaction++; action { bridge.previous() } },
                onToggle = { interaction++; onToggle() },
                onNext = { interaction++; action { bridge.next() } },
                lyricsLabel = bridge.t("localMusic.lyrics"), previewText = previewText, hasIssue = issueText != null,
                modifier = Modifier.musicBarIdleTimeout(
                    expanded && !queueOpen && !reflowing && (!lyricsHeld || stagePage) &&
                        !pressed && !seekHeld && !playback.loading && !app.lyricsSettingsOpen,
                    interaction,
                    if (stagePage) 2_000L else 3_000L,
                ) { onExpanded(false) }.then(recover),
            )
        }
        if (active) key(playback.queueGeneration,playback.queueIndex,source?.owner) {
            BubbleSeekBar(playback, opened, frost,
                Modifier.absoluteOffset {
                    frame.intValue
                    val p = motion.progress
                    val top = motion.layoutHeight-motion.rect().top
                    val gap = (top+SeekGap.value*p-SeekHeight.value*(1f-p))*(1f-f)+4f*f
                    IntOffset((pose.left+14f*f).dp.roundToPx(), (pose.bottom-SeekHeight.value-gap).dp.roundToPx())
                }.graphicsLayer {
                    frame.intValue
                    val p = motion.progress
                    alpha = p*p
                    scaleX = .85f+.15f*p
                    scaleY = .65f+.35f*p
                }.wrapContentSize(Alignment.TopStart, unbounded=true).requiredWidth(panelWidth-28.dp*f),
                held = { seekHeld = it; if (!it) interaction++ },
                commit = { seconds ->
                    interaction++
                    action { bridge.seekQueueItem(seconds, playback.queueGeneration, playback.queueIndex) }
                })
        }
        }
    }
}

private data class BubbleIntent(val open: Boolean, val left: Boolean, val pressed: Boolean, val geometry: Int, val pinned: Boolean)

@Composable
private fun RecordSleeve() {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxSize().background(colors.primaryContainer, CircleShape)) {
        val radius = size.minDimension * .33f
        drawCircle(colors.onPrimaryContainer.copy(alpha = .16f), radius)
        drawCircle(colors.onPrimaryContainer.copy(alpha = .5f), radius * .82f, style = Stroke(1.dp.toPx()))
        drawCircle(colors.primary, radius * .26f)
    }
}

@Composable
private fun BubblePlayerPanel(
    playback: PlaybackSnapshot, cover: ImageBitmap?, motion: CornerMotion, frame: State<Int>, enabled: Boolean, lyrics: BubbleLyricsState, fusion: State<Float>, coverFrost: FrostBackdrop, canFold: Boolean,
    queueOpen: Boolean, inLyricsPage: Boolean, stagePage: Boolean, qualityTag: String, sourceTag: String, onToggleQueue: () -> Unit,
    onFold: () -> Unit, onPrevious: () -> Unit, onToggle: () -> Unit, onNext: () -> Unit, modifier: Modifier,
    lyricsLabel: String, previewText: String, hasIssue: Boolean,
    silkHalo: Boolean = false, silkShape: Int = 1, silkPalette: Int = 3,
) {
    val colors = MaterialTheme.colorScheme
    val navigation = LocalCornerNavigation.current
    val app = FoliaApp.from(LocalContext.current)
    // Shown on the home empty-library lyrics page: the settings entry sits directly above the
    // play/pause key, horizontally centred on it, without overlapping the queue or title.
    val showLyricsSettings = ((navigation?.homeLyricsActive == true && !inLyricsPage) || stagePage) && fusion.value < .5f
    val backLabel = "返回"
    val playing = playback.state == TransportState.PLAYING || (playback.loading && playback.state != TransportState.PAUSED)
    val hasTrack = playback.queueLength > 0
    val credits = remember(playback.artist, playback.album) {
        listOf(playback.artist, playback.album).filter { it.isNotBlank() }.distinct().joinToString(" · ")
    }
    // Both rows keep their final text layout while the original content fling brings them out of the corner.
    Layout(modifier = modifier, content = {
        // 封面外缘那圈琥珀金：圆头像时是圆环，这里是 13dp 圆角方块，就贴着方块描一圈细线。
        // 不要外发光——48dp 上那圈晕就是主人说的雾。
        // 融合成横屏卡片时这层就是卡片本体：art 尺寸从 48dp 长到整卡宽，封面必须跟着可见，
        // 原来按 1-fusion 淡出，fusion 到 1 就只剩一张空玻璃卡（横屏莫奈没有封面）。
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f }
            .then(if (silkHalo) Modifier.drawBehind {
                val p = silkPaletteArgb(silkPalette)
                val r = (13f + 13f*fusion.value).dp.toPx()
                drawRoundRect(
                    brush = Brush.linearGradient(
                        listOf(Color(p[1]), Color(p[3]), Color(p[4]), Color(p[2])),
                        Offset.Zero, Offset(size.width, size.height),
                    ),
                    topLeft = Offset(-.9.dp.toPx(), -.9.dp.toPx()),
                    size = Size(size.width + 1.8.dp.toPx(), size.height + 1.8.dp.toPx()),
                    cornerRadius = CornerRadius(r + .9.dp.toPx()), style = Stroke(1.7.dp.toPx()),
                )
            } else Modifier)) {
        Box(Modifier.fillMaxSize().clip(RoundedCornerShape((13f + 13f*fusion.value).dp))
            .springPress().clickable(enabled = enabled && canFold, role = Role.Button, onClickLabel = "收起播放条", onClick = onFold)) {
            // Sample only the artwork; neither button can feed its previous glass
            // back into the next blur frame during rotation.
            Box(Modifier.fillMaxSize().frostSource(coverFrost)) {
                if (cover != null) Image(cover, "专辑封面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else RecordSleeve()
            }
            // The portrait avatar/back capsule is hidden in landscape. Keep its
            // navigation action inside the same cover card, opposite the settings gear.
            Box(Modifier.align(Alignment.TopStart).padding(LandscapeCardButtonInset).size(LandscapeCardButtonSize)
                .graphicsLayer { alpha=fusion.value }
                .clip(CircleShape)
                .springPress().clickable(enabled=fusion.value>.5f, role=Role.Button, onClickLabel=backLabel) { navigation?.back() },
                contentAlignment=Alignment.Center) {
                Box(Modifier.matchParentSize().graphicsLayer { alpha=LandscapeCardGlassAlpha }
                    .then(if(fusion.value>0f) Modifier.frostedBackdrop(coverFrost,LocalFoliaDark.current) else Modifier))
                Canvas(Modifier.size(21.dp)) {
                    withTransform({ scale(size.width/24f,size.height/24f,androidx.compose.ui.geometry.Offset.Zero) }) {
                        drawSceneGlyph(
                            top.izuna.yuling.spatial.SceneGlyph.Back,colors.onSurface)
                    }
                }
            }
        }
        }
        Row(
            Modifier.graphicsLayer { alpha=1f-fusion.value; clip=true },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                Text(playback.title.ifBlank { "暂无播放" }, color = colors.onSurface,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (credits.isNotEmpty()) Text(credits, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (showLyricsSettings) {
                val settingsOpen = app.lyricsSettingsOpen
                Box(
                    Modifier.size(36.dp)
                        .clip(CircleShape)
                        .background(if (settingsOpen) colors.primary.copy(alpha = 0.16f) else colors.onSurface.copy(alpha = 0.06f))
                        .springPress().clickable(enabled = enabled, role = Role.Button, onClickLabel = "歌词设置") {
                            app.lyricsSettingsOpen = true
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.lyrics_settings),
                        contentDescription = "歌词设置",
                        modifier = Modifier.size(18.dp),
                        colorFilter = ColorFilter.tint(if (settingsOpen) colors.primary else colors.onSurfaceVariant),
                    )
                }
                // Pins the button's centre exactly on the play/pause key's centre axis.
                Spacer(Modifier.width(2.dp))
            }
            Box(
                Modifier.size(36.dp)
                    .clip(CircleShape)
                    .background(if (queueOpen) colors.primary.copy(alpha = 0.16f) else colors.onSurface.copy(alpha = 0.06f))
                    .springPress().clickable(enabled = enabled && fusion.value < .5f, role = Role.Button, onClickLabel = "播放队列", onClick = onToggleQueue),
                contentAlignment = Alignment.Center,
            ) {
                QueueGlyph(if (queueOpen) colors.primary else colors.onSurfaceVariant, Modifier.size(18.dp))
            }
        }
        HandedTransportRow(motion, frame, fusion, preview = { clip ->
            val showMeta = inLyricsPage && !hasIssue && hasTrack
            val metaProgress by animateFloatAsState(
                targetValue = if (showMeta) 1f else 0f,
                animationSpec = spring(dampingRatio = 0.86f, stiffness = 360f),
                label = "lyricsSlotCrossfade",
            )
            Box(
                clip.heightIn(min = 48.dp)
                    .onGloballyPositioned { lyrics.previewBounds = it.boundsInRoot() },
                contentAlignment = Alignment.CenterStart,
            ) {
                // Keep the lyric preview layer mounted so returning from lyrics animates smoothly without delay.
                Text(
                    previewText,
                    Modifier.fillMaxWidth()
                        .graphicsLayer {
                            alpha = (1f - metaProgress).coerceIn(0f, 1f)
                            translationY = -8.dp.toPx() * metaProgress
                        }
                        .springPress().clickable(enabled = enabled && hasTrack && !showMeta && fusion.value < .5f, role = Role.Button, onClickLabel = lyricsLabel) { lyrics.open() }
                        .drawWithContent {
                            lyrics.preview.record { this@drawWithContent.drawContent() }
                            drawLayer(lyrics.preview)
                        }
                        .wrapContentHeight(),
                    color = if (hasIssue) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (metaProgress > 0.01f) {
                    Row(
                        Modifier.graphicsLayer {
                            alpha = metaProgress.coerceIn(0f, 1f)
                            translationY = 8.dp.toPx() * (1f - metaProgress)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier.clip(RoundedCornerShape(6.dp))
                                .background(colors.primary.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                qualityTag,
                                color = colors.primary,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        Text(
                            sourceTag,
                            color = colors.onSurfaceVariant.copy(alpha = 0.78f),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }) {
            PlayerTransport(R.drawable.salam_transport_previous_icon, "上一首", enabled && playback.hasPrevious,
                onPrevious, Modifier.weight(1f).height(48.dp), direction = -1, compactWeight = 1f,
                available = playback.hasPrevious, compactIconHeight = 15.5.dp)
            Box(Modifier.weight(1f).height(48.dp), contentAlignment = Alignment.Center) {
                PlayerTransport(if (playing) R.drawable.salam_transport_play else R.drawable.salam_transport_pause,
                    if (playing) "暂停" else "播放", enabled && hasTrack, onToggle,
                    Modifier.fillMaxSize().background(colors.primary.copy(alpha = .10f), CircleShape),
                    compactWeight = 1f, available = hasTrack)
            }
            PlayerTransport(R.drawable.salam_transport_next, "下一首", enabled && playback.hasNext,
                onNext, Modifier.weight(1f).height(48.dp), direction = 1, compactWeight = 1f,
                available = playback.hasNext, compactIconHeight = 15.5.dp)
        }
        // 展开后封面上那圈光丝：画布贴着封面（1.6 倍），并裁在自己的画布里。
        // 之前这块按整卡尺寸画、又不裁剪，翼和微尘会溢到歌名上，看着像一团怪东西。
        if (silkHalo && cover != null) {
            SilkHalo(Modifier.fillMaxSize().clipToBounds(), frame = frame, dark = LocalFoliaDark.current,
                alpha = 1f, shape = silkShape, palette = silkPalette, seed = 7, ring = true)
        }
    }) { children, constraints ->
        val f = fusion.value.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b-a)*f
        val edge = 14.dp.toPx()
        val w = constraints.maxWidth
        val artWidth = mix(48.dp.toPx(), w.toFloat()).roundToInt()
        val artHeight = artWidth
        val art = children[0].measure(Constraints.fixed(artWidth, artHeight))
        val creditsX = mix(edge+60.dp.toPx(), edge)
        val creditsWidth = (w-creditsX-edge).roundToInt().coerceAtLeast(0)
        // 浮光画布：竖屏跟头像同一套 2.35 倍，轨道带才铺得开；横屏长条卡右侧紧贴歌名，
        // 只给 1.6 倍的一圈，免得又糊到字上。裁在自己的画布里，超界不会溢出去。
        val haloShow = silkHalo && cover != null
        // 轨道环画在画布 0.662 半径处（SilkHalo.outerRing 用 at(.662f*cos, .662f*sin)），
        // 所以画布尺寸必须按「环要落在封面外 gap 处」反算，不能给固定倍数：
        // haloSize * .662 / 2 = artWidth / 2 + gap  =>  haloSize = (artWidth + 2*gap) / .662
        // 之前横屏给 1.6 倍，48dp 封面算出的环径只有 51dp，比封面还小一圈，
        // 整圈被封面压住 —— 这就是横屏看不到轨道、一收一放像脱开的原因。
        val haloGap = 9.dp.toPx()
        val halo = if (haloShow) {
            // 横竖屏用同一个式子：画布 = (封面 + 2*gap) / .662，任何 fusion 值下
            // 环/花瓣的外缘都恰好落在封面外 gap 处。倍数（2.35→1.12）做不到这件事，
            // 因为封面和画布的变化速率不同，中间每一帧都在错开 —— 那就是脱模。
            val box = ((artWidth + 2f * haloGap) / .662f).roundToInt()
            children[3].measure(Constraints.fixed(box, box))
        } else null
        val credits = children[1].measure(Constraints.fixed(creditsWidth, mix(48.dp.toPx(),0f).roundToInt()))
        val transport = children[2].measure(Constraints.fixed((w-2*edge).roundToInt().coerceAtLeast(0), 48.dp.roundToPx()))
        val artY = mix(12.dp.toPx(), 0f)
        val creditsY = mix(12.dp.toPx(), artHeight+4.dp.toPx())
        val controlsY = mix(64.dp.toPx(), artHeight+4.dp.toPx())
        val height = constraints.constrainHeight(mix(120.dp.toPx(), artHeight+96.dp.toPx()).roundToInt())
        layout(w, height) {
            fun androidx.compose.ui.layout.Placeable.at(x: Float, y: Float) {
                placeWithLayer(x.roundToInt(), y.roundToInt()) {
                    frame.value
                    val pose = motion.content((x+width*.5f)/density, (y+this@at.height*.5f)/density)
                    translationX=pose.x*density; translationY=pose.y*density
                    scaleX=pose.scale; scaleY=pose.scale; alpha=pose.alpha
                }
            }
            // 浮光先落位，压在封面底下，只露出封面外缘那一圈。展开后不再淡出，
            // 免得收起/展开中途光环凭空消失，看着像头像和轨道脱开。
            halo?.let {
                val ax = mix(edge,0f); val over = (it.width-artWidth)*.5f
                it.placeWithLayer((ax-over).roundToInt(), (artY-over).roundToInt()) { frame.value; alpha = 1f }
            }
            art.at(mix(edge,0f), artY)
            credits.at(creditsX, creditsY)
            transport.at(edge, controlsY)
        }
    }

}


/** Keep one transport group with live hit bounds and a single lyric layout. The preview
 * fades into the space the controls vacate, without lettering passing underneath them. */
@Composable
private fun HandedTransportRow(motion: CornerMotion, frame: State<Int>, fusion: State<Float>,
    preview: @Composable (Modifier) -> Unit, controls: @Composable RowScope.() -> Unit) {
    fun side(): Float {
        frame.value
        return (motion.flight?.rightShare ?: 1f).coerceIn(0f, 1f)
    }
    Layout(content = {
        Row(verticalAlignment = Alignment.CenterVertically, content = controls)
        preview(Modifier.drawWithContent {
            val right = side()
            val free = ((size.width + 4.dp.toPx()) * maxOf(right, 1f - right) - 4.dp.toPx()).coerceIn(0f, size.width)
            if (right >= .5f) clipRect(right = free) { this@drawWithContent.drawContent() }
            else clipRect(left = size.width - free) { this@drawWithContent.drawContent() }
        })
    }) { children, constraints ->
        val width = constraints.maxWidth
        val buttons = children[0].measure(Constraints.fixed(minOf(width,144.dp.roundToPx()),48.dp.roundToPx()))
        val travel = width - buttons.width
        val lyric = children[1].measure(Constraints.fixedWidth((travel - 4.dp.roundToPx()).coerceAtLeast(0)))
        val height = maxOf(lyric.height, buttons.height)
        layout(width, height) {
            val right = side()
            buttons.place((travel * (right+(0.5f-right)*fusion.value)).roundToInt(), (height - buttons.height) / 2, zIndex = 1f)
            lyric.placeWithLayer(if (right >= .5f) 0 else width - lyric.width, (height - lyric.height) / 2) {
                alpha = cornerSmooth(kotlin.math.abs(2f * side() - 1f)) * (1f-fusion.value)
            }
        }
    }
}
