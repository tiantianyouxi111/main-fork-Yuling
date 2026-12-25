package top.izuna.yuling

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import kotlin.math.abs
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.izuna.yuling.bridge.*
import top.izuna.yuling.spatial.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/** One retained card: the closed frost becomes SalamPlayer's opaque immersive player. */
@Composable
internal fun MusicBar(bridge: FoliaBridge,playback: PlaybackSnapshot,frost: FrostBackdrop,
    expanded: Boolean,onExpanded: (Boolean)->Unit,onToggle: ()->Unit,action: (() -> Unit)->Unit,progress: MutableFloatState,screenCorner: Float) {
    val dark=LocalFoliaDark.current;val colors=MaterialTheme.colorScheme
    val motion=remember { MusicBarMotion() }
    var dragging by remember { mutableStateOf(false) }
    var dragRevision by remember { mutableIntStateOf(0) }
    val latestExpanded=rememberUpdatedState(onExpanded)
    val expandedIntent=rememberUpdatedState(expanded)
    val cardInteraction=remember { MutableInteractionSource() }
    val pressed by cardInteraction.collectIsPressedAsState()
    val press=remember { Animatable(0f) }
    val targetPress = pressed && !dragging && !expanded && progress.floatValue == 0f
    LaunchedEffect(targetPress) {
        val target=if(targetPress) 1f else 0f
        val duration=((if(targetPress) 300 else 220)*abs(target-press.value)).roundToInt().coerceAtLeast(80)
        val curve=if(targetPress) playerPress else playerAttack
        press.animateTo(target,tween(duration,easing=Easing(curve::sample)))
    }
    LaunchedEffect(expanded,dragging,dragRevision) {
        if(dragging) return@LaunchedEffect
        motion.target(expanded)
        if(!motion.moving) return@LaunchedEffect
        var previous=System.nanoTime()
        while(motion.moving) withFrameNanos { now ->
            motion.step((now-previous)/1e9f)
            previous=now
            progress.floatValue=motion.value
        }
    }
    val navigation=LocalCornerNavigation.current
    BackHandler((expanded||progress.floatValue>.001f)&&navigation?.modalOpen!=true) {onExpanded(false)}
    val source=playback.artSource()
    val identity=source?.owner
    val cover by key(identity) {
        produceState<ImageBitmap?>(null,bridge,source) {
            value=source?.let { bridge.readArtwork(it) { bytes -> decodeCover(bytes,1024) } }
        }
    }
    var showQueue by remember {mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val queue by produceState(emptyList<LibraryTrack>(),showQueue,playback.queueGeneration) {
        if(showQueue) value=withContext(Dispatchers.IO){runCatching {bridge.queue()}.getOrDefault(emptyList())}
    }
    var showLyrics by remember {mutableStateOf(false)}
    val showLyricContent = showLyrics && !showQueue && (expanded || progress.floatValue > 0f)
    val lyric by key(identity) { produceState("",showLyricContent) {
        if(showLyricContent) while(isActive) {
            value=withContext(Dispatchers.IO) {runCatching {val l=bridge.lyrics();l.lines.getOrNull(l.lineIndex)?.text.orEmpty()}.getOrDefault("")}
            delay(250)
        }
    } }
    val playhead by produceState(playback.positionSeconds,identity,playback.positionSeconds,playback.state,playback.loading) {
        value=playback.positionSeconds
        if(playback.state==TransportState.PLAYING&&!playback.loading) {
            val start=withFrameNanos {it}
            while(isActive) withFrameNanos {now->
                value=(playback.positionSeconds+(now-start)/1e9).coerceAtMost(if(playback.durationSeconds>0) playback.durationSeconds else Double.MAX_VALUE)
            }
        }
    }
    val hasTrack=playback.queueLength>0
    val displayDensity=LocalDensity.current
    val presence=remember {androidx.compose.animation.core.Animatable(0f)}
    LaunchedEffect(cover!=null) {presence.animateTo(if(cover!=null) 1f else 0f,tween(560,easing=Easing(playerAttack::sample)))}
    val lyricsMode=remember { Animatable(0f) }
    LaunchedEffect(showLyrics) {
        lyricsMode.animateTo(if(showLyrics) 1f else 0f,tween(600,easing=Easing(playerAttack::sample)))
    }
    val palette=LocalPlayerPalette.current
    val lineRatio=remember {android.graphics.Paint().apply {textSize=100f}.fontMetrics.let {(it.descent-it.ascent)/100f}}
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val p=progress.floatValue
        val safe=WindowInsets.safeDrawing.asPaddingValues()
        val direction=LocalLayoutDirection.current
        val g=MusicBarGeometry(maxWidth.value,maxHeight.value,safe.calculateBottomPadding().value,p,
            displayDensity.fontScale*lineRatio/1.18f,presence.value,press.value,screenCorner,lyricsMode.value,safe.calculateTopPadding().value,
            safe.calculateLeftPadding(direction).value,safe.calculateRightPadding(direction).value)
        SideEffect {navigation?.playerVisible=p>.001f||expanded}
        DisposableEffect(navigation) {onDispose {navigation?.playerVisible=false}}
        fun Modifier.at(rect: PlayerRect)=absoluteOffset(rect.x.dp,rect.y.dp).size(rect.width.dp,rect.height.dp)
        val coords=remember { arrayOfNulls<LayoutCoordinates>(1) }
        val beganMoving=remember { mutableStateOf(false) }
        Box(Modifier.at(g.card).onPlaced { coords[0]=it }.clip(MusicBarOutline(g.cardRadius))
            .semantics {if(p>.001f) dismiss {latestExpanded.value(false);true}}
            .clickable(interactionSource=cardInteraction,indication=null) {
                // A second tap during either direction is a new intent, never a blocked gesture.
                if(!expandedIntent.value||motion.moving||p<1f||beganMoving.value) latestExpanded.value(!expandedIntent.value)
                beganMoving.value=false
            }
            .pointerInput(maxHeight,displayDensity.density) {
                val range=(maxHeight.toPx()-68.dp.toPx()).coerceAtLeast(1f)
                val threshold=viewConfiguration.touchSlop+10.dp.toPx()
                val tracker=VelocityTracker()
                awaitEachGesture {
                    val down=awaitFirstDown(requireUnconsumed=false)
                    val coordinates=coords[0] ?: return@awaitEachGesture
                    val origin=coordinates.localToWindow(down.position)
                    var start=motion.value
                    var originTravel=0f
                    val interrupted=motion.moving
                    beganMoving.value=interrupted
                    val dpScale=this@pointerInput.density
                    var grabbed=false
                    var travel=0f
                    tracker.resetTracking()
                    tracker.addPosition(down.uptimeMillis,origin)
                    try {
                        do {
                            val event=awaitPointerEvent()
                            val change=event.changes.firstOrNull { it.id==down.id } ?: break
                            if(!coordinates.isAttached || event.changes.count { it.pressed }>1) break
                            val point=coordinates.localToWindow(change.position)
                            travel=point.y-origin.y
                            if(change.pressed) tracker.addPosition(change.uptimeMillis,point)
                            if(!change.pressed) break
                            if(change.isConsumed && !grabbed) break
                            if(!grabbed) {
                                if(abs(point.x-origin.x)>maxOf(threshold,abs(travel))) break
                                if(abs(travel)<=threshold) continue
                                if(interrupted) {
                                    start=motion.value
                                    originTravel=travel
                                }
                                beganMoving.value=false
                                grabbed=true
                                dragging=true
                                motion.hold()
                            }
                            change.consume()
                            motion.drag(start-(travel-originTravel)/range)
                            progress.floatValue=motion.value
                        } while(true)
                    } finally {
                        if(grabbed) {
                            val velocity=-tracker.calculateVelocity().y/range
                            motion.drag(start-(travel-originTravel)/range,velocity)
                            progress.floatValue=motion.value
                            latestExpanded.value(settleMusicBar(start,motion.value,travel/dpScale))
                            dragging=false
                            dragRevision++
                        }
                    }
                }
            }) {
            // Source dispatchDraw: opaque album field takes over within the first 5%.
            // No world capture/blur remains once that hand-off is complete.
            if(g.backgroundAlpha<1) Box(Modifier.matchParentSize().frostedBackdrop(frost,dark))
            Box(Modifier.matchParentSize().graphicsLayer {alpha=g.backgroundAlpha}
                .playerBackdrop(palette))
            val fadeMask=remember(g.fadeStart,g.fadeEnd) {
                Brush.verticalGradient(*Array(65) { i ->
                    val y=i/64f
                    y to Color.Black.copy(alpha=playerSmooth(g.fadeStart,g.fadeEnd,y))
                },startY=0f,endY=1f)
            }
            Box(Modifier.at(g.cover).clip(RoundedCornerShape(topStart=g.coverRadius.dp,bottomStart=g.coverRadius.dp,
                topEnd=g.coverInnerRadius.dp,bottomEnd=g.coverInnerRadius.dp))
                .graphicsLayer {compositingStrategy=if(g.coverFade>0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto}
                .drawWithCache {
                    onDrawWithContent {
                        drawContent()
                        if(g.coverFade>0f) scale(1f,size.height,Offset.Zero) {
                            drawRect(fadeMask,size=Size(size.width,1f),alpha=g.coverFade,blendMode=BlendMode.DstOut)
                        }
                    }
                }.background(colors.primaryContainer),contentAlignment=Alignment.Center) {
                if(cover!=null) Image(cover!!,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                else Canvas(Modifier.fillMaxSize().padding((g.cover.width*.25f).dp)) {drawCircle(colors.primary,style=Stroke(2.dp.toPx()));drawCircle(colors.primary,radius=size.minDimension*.12f)}
            }
            PlayerMarquee(playback.title.ifBlank {"暂无播放"},g.titleSize,true,colors.onSurface,Modifier.at(g.title))
            PlayerMarquee(playback.artist,g.artistSize,false,colors.onSurfaceVariant,Modifier.at(g.artist))
            PlayerTransport(if(playback.state==TransportState.PLAYING) R.drawable.salam_transport_play else R.drawable.salam_transport_pause,
                if(playback.state==TransportState.PLAYING) "暂停" else "播放",hasTrack,onToggle,Modifier.at(g.play),padding=6f,compactWeight=1-p)
            val canSkip=hasTrack&&playback.hasNext
            if(g.compactActionAlpha>0f) PlayerTransport(R.drawable.salam_transport_next,"下一首",canSkip,
                {action {bridge.next()}},Modifier.at(g.compactNext).graphicsLayer {alpha=g.compactActionAlpha},
                direction=1,compactWeight=1f)
            if(g.transportAlpha>0f) {
                PlayerTransport(R.drawable.salam_transport_next,"下一首",canSkip,{action {bridge.next()}},
                    Modifier.at(g.next).graphicsLayer {alpha=g.transportAlpha},direction=1)
                PlayerTransport(R.drawable.salam_transport_previous_icon,"上一首",hasTrack&&playback.hasPrevious,
                    {action {bridge.previous()}},Modifier.at(g.previous).graphicsLayer {alpha=g.transportAlpha},direction=-1)
            }
            var seeking by remember(identity) {mutableStateOf<Float?>(null)}
            val duration=playback.durationSeconds.toFloat().coerceAtLeast(1f)
            val progressValue=(seeking?:playhead.toFloat()).coerceIn(0f,duration)
            PlayerProgress(progressValue/duration,progressValue.toDouble(),playback.durationSeconds,p,hasTrack&&p>.8f,
                onScrub={seeking=it*duration},onCancel={seeking=null},
                onCommit={fraction->action {bridge.seek((fraction*duration).toDouble())};seeking=null},modifier=Modifier.at(g.progress),inlineTimes=g.inlineTimes*p,frost=frost)
            PlayerTransport(when(playback.repeatMode){RepeatMode.ONE->R.drawable.salam_mode_one;else->R.drawable.salam_mode_sequence},
                "循环模式",p>.8f,{action {bridge.cycleRepeat()}},Modifier.at(g.mode).graphicsLayer {alpha=g.auxAlpha},padding=g.auxSize*.25f,available=true)
            PlayerTransport(R.drawable.salam_lyrics,"歌词",p>.8f,{showLyrics=!showLyrics;showQueue=false},
                Modifier.at(g.lyrics).graphicsLayer {alpha=g.auxAlpha},padding=(g.auxSize-25)/2,available=true)
            PlayerTransport(R.drawable.salam_queue,"播放队列",p>.8f,{showQueue=!showQueue;showLyrics=false},
                Modifier.at(g.queue).graphicsLayer {alpha=g.auxAlpha},padding=(g.auxSize-30)/2,available=true)
            if((showQueue||lyricsMode.value>0f)&&p>.001f) {
                val panel=if(showQueue && !g.wide) {
                    val top=safe.calculateTopPadding().value+66
                    PlayerRect(24f,top,(g.card.width-48).coerceAtLeast(0f),(g.title.y-top-24).coerceAtLeast(0f))
                } else g.lyricPanel
                Box(Modifier.at(panel)
                    .graphicsLayer {alpha=playerSmooth(.5f,.95f,p)*(if(showQueue) 1f else lyricsMode.value)}.clip(RoundedCornerShape(if(g.wide) 26.dp else 16.dp)).background(colors.surface.copy(alpha=.96f))) {
                    if(showQueue) {
                        var historyMode by remember { mutableStateOf(false) }
                        val queueState=rememberLazyListState()
                        val history by produceState(emptyList<PlayHistory.Entry>(), historyMode) {
                            value = if (historyMode) {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching { PlayHistory.list(context) }.getOrDefault(emptyList())
                                }
                            } else emptyList()
                        }
                        Column(Modifier.fillMaxSize().padding(horizontal= if(g.wide) 22.dp else 16.dp, vertical= if(g.wide) 14.dp else 10.dp)) {
                            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                                // left: 队列 · N / 历史 in one capsule, the highlight slides between them
                                QueueSegments(
                                    historyMode = historyMode,
                                    queueCount = queue.size,
                                    historyCount = history.size,
                                    colors = colors,
                                    wide = g.wide,
                                    enabled = p>.8f,
                                    onSelect = { goHistory -> historyMode = goHistory },
                                )
                                Spacer(Modifier.weight(1f))
                                PlainChip(if(playback.repeatMode==RepeatMode.ONE) "单曲循环" else "顺序", colors, p>.8f, wide = g.wide){ action {bridge.cycleRepeat()} }
                                // 下载 <-> 清空: clear grows out of the download slot when history takes over.
                                AnimatedContent(
                                    targetState = historyMode,
                                    transitionSpec = {
                                        val softScale = spring<Float>(dampingRatio = 0.45f, stiffness = Spring.StiffnessVeryLow)
                                        val softOffset = spring<androidx.compose.ui.unit.IntOffset>(dampingRatio = 0.5f, stiffness = Spring.StiffnessVeryLow)
                                        if (targetState) {
                                            (slideInHorizontally(softOffset) { -it } + scaleIn(softScale, initialScale = 0.3f) + fadeIn(tween(300)))
                                                .togetherWith(fadeOut(tween(280)) + scaleOut(tween(460), targetScale = 0.4f))
                                        } else {
                                            (fadeIn(tween(400)) + scaleIn(softScale, initialScale = 0.6f))
                                                .togetherWith(fadeOut(tween(240)) + slideOutHorizontally(tween(360)) { -it } + scaleOut(tween(360), targetScale = 0.4f))
                                        }
                                    },
                                    label = "queueSlot",
                                ) { inHistory ->
                                    if (inHistory) {
                                        PlainChip("清空", colors, p>.8f, highlight = true, wide = g.wide) {
                                            PlayHistory.clear(context)
                                            historyMode = false
                                        }
                                    } else {
                                        PlainChip("下载", colors, p>.8f, wide = g.wide) {
                                            requestQueueDownload(context,bridge,queue,"播放队列")
                                        }
                                    }
                                }
                                PlainChip("定位", colors, p>.8f, wide = g.wide){ scope.launch { playback.queueIndex.takeIf{it>=0}?.let{ queueState.animateScrollToItem(it) } } }
                                Text("×",Modifier.padding(start=2.dp).clip(RoundedCornerShape(50)).clickable{showQueue=false}.padding(horizontal=9.dp,vertical=6.dp),fontSize= if(g.wide) 21.sp else 19.sp,color=colors.onSurface.copy(alpha=.8f))
                            }
                            Spacer(Modifier.height(if(g.wide) 10.dp else 6.dp))
                            LazyColumn(Modifier.fillMaxSize(),state=queueState) {
                                if (historyMode) {
                                    itemsIndexed(history,key={i,e->"h$i:${e.key}"},contentType={_,_->"history"}) {i,e->
                                        val (rowMod, rowSource) = rememberPressModifier(pressedScale = 0.975f)
                                        Row(Modifier.fillMaxWidth().then(rowMod).clip(RoundedCornerShape(if(g.wide) 20.dp else 14.dp))
                                            .background(Color.Transparent)
                                            .clickable(interactionSource = rowSource, indication = null, enabled=p>.8f){ action { bridge.playSingleTrack(e.toTrack()) } }
                                            .padding(horizontal= if(g.wide) 16.dp else 10.dp, vertical= if(g.wide) 16.dp else 10.dp),verticalAlignment=Alignment.CenterVertically) {
                                            Text("${i+1}",fontSize= if(g.wide) 15.sp else 13.sp,color=colors.onSurface.copy(alpha=.45f),modifier=Modifier.width(if(g.wide) 44.dp else 34.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(e.title,fontSize= if(g.wide) 19.sp else 15.5.sp,color=colors.onSurface,maxLines=1,overflow=TextOverflow.Ellipsis)
                                                if(e.artist.isNotBlank()) Text(e.artist,fontSize= if(g.wide) 15.sp else 12.5.sp,color=colors.onSurface.copy(alpha=.6f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                            }
                                        }
                                    }
                                } else {
                                itemsIndexed(queue,key={i,t->"$i:${t.id}"},contentType={_,_->"queue"}) {i,t->
                                    val (rowMod, rowSource) = rememberPressModifier(pressedScale = 0.975f)
                                    Row(Modifier.fillMaxWidth().then(rowMod).clip(RoundedCornerShape(if(g.wide) 20.dp else 14.dp))
                                        .background(if(i==playback.queueIndex) colors.primary.copy(alpha=.12f) else Color.Transparent)
                                        .clickable(interactionSource = rowSource, indication = null, enabled=p>.8f){action {bridge.playIndex(i)}}
                                        .padding(horizontal= if(g.wide) 16.dp else 10.dp, vertical= if(g.wide) 16.dp else 10.dp),verticalAlignment=Alignment.CenterVertically) {
                                        if(i==playback.queueIndex) {
                                            Box(Modifier.width(if(g.wide) 44.dp else 34.dp)) { Box(Modifier.size(if(g.wide) 10.dp else 7.dp).offset(y = 1.dp).background(colors.primary, CircleShape)) }
                                        } else {
                                            Text("${i+1}",fontSize= if(g.wide) 15.sp else 13.sp,color=colors.onSurface.copy(alpha=.45f),modifier=Modifier.width(if(g.wide) 44.dp else 34.dp))
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Text(t.title,fontSize= if(g.wide) 19.sp else 16.sp,
                                                color=if(i==playback.queueIndex) colors.primary else colors.onSurface.copy(alpha=0.95f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                            if(t.artist.isNotBlank()) Text(t.artist,fontSize= if(g.wide) 15.sp else 12.5.sp,color=colors.onSurface.copy(alpha=.6f),maxLines=1,overflow=TextOverflow.Ellipsis)
                                        }
                                        if(t.provider.isNotBlank()&&t.onlineId.isNotBlank()) {
                                            val (dlMod, dlSource) = rememberPressModifier(pressedScale = 0.85f)
                                            Box(Modifier.then(dlMod).clip(CircleShape).clickable(interactionSource = dlSource, indication = null, enabled=p>.8f){ requestOnlineTrackDownload(context,bridge,t) }.padding(horizontal=9.dp,vertical=6.dp)) {
                                                Text("↓",fontSize= if(g.wide) 19.sp else 16.sp,color=colors.onSurface.copy(alpha=.6f))
                                            }
                                        }
                                        val (delMod, delSource) = rememberPressModifier(pressedScale = 0.85f)
                                        Text("×",Modifier.then(delMod).clip(CircleShape).clickable(interactionSource = delSource, indication = null, enabled=p>.8f){action {bridge.removeQueueItem(i)}}.padding(horizontal=8.dp,vertical=4.dp),fontSize= if(g.wide) 21.sp else 18.sp,color=colors.onSurface.copy(alpha=.7f))
                                    }
                                }
                                }
                            }
                        }
                    } else Box(Modifier.fillMaxSize().padding(24.dp),contentAlignment=Alignment.Center) {
                        Text(lyric,fontSize=22.sp,lineHeight=34.sp,fontWeight=FontWeight.Bold,color=colors.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerMarquee(text:String,size:Float,bold:Boolean,ink:Color,modifier:Modifier) {
    androidx.compose.ui.viewinterop.AndroidView(factory={context->MarqueeTitleView(context).apply {
        gravity=android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        typeface=android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF,if(bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
    }},update={view->
        if(view.text.toString()!=text) view.text=text
        val sizePx=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,size,view.resources.displayMetrics)
        if(view.textSize!=sizePx) view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,sizePx)
        view.setTextColor(ink.toArgb())
    },modifier=modifier)
}

/** Left capsule: 队列 · N and 历史 share one pill, the highlight springs between the two. */
@Composable
private fun QueueSegments(
    historyMode: Boolean,
    queueCount: Int,
    historyCount: Int,
    colors: androidx.compose.material3.ColorScheme,
    wide: Boolean = false,
    enabled: Boolean,
    onSelect: (Boolean) -> Unit,
) {
    val target = if (historyMode) 1 else 0
    var cells by remember { mutableStateOf(listOf(0 to 0, 0 to 0)) }
    var containerX by remember { mutableStateOf(0f) }
    val slideX = remember { Animatable(0f) }
    val slideW = remember { Animatable(0f) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val (pressMod, pressSource) = rememberPressModifier(pressedScale = 0.95f)
    LaunchedEffect(target, cells) {
        val (left, width) = cells[target]
        if (width == 0) return@LaunchedEffect
        kotlinx.coroutines.coroutineScope {
            launch { slideX.animateTo(left.toFloat(), spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessLow)) }
            launch { slideW.animateTo(width.toFloat(), spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessLow)) }
        }
    }
    val padPx = with(density) { 3.dp.toPx() }
    Box(
        Modifier
            .onGloballyPositioned { containerX = it.positionInRoot().x }
            .then(pressMod)
            .clip(RoundedCornerShape(50))
            .background(colors.onSurface.copy(alpha = 0.05f))
            .clickable(interactionSource = pressSource, indication = null, enabled = enabled) {
                onSelect(!historyMode)
            }
            .padding(3.dp),
    ) {
        Box(
            Modifier
                .offset { androidx.compose.ui.unit.IntOffset(slideX.value.toInt(), 0) }
                .width(with(density) { slideW.value.toDp() })
                .height(if (wide) 40.dp else 32.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.primary.copy(alpha = 0.15f)),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (historyMode) "队列" else "队列 · $queueCount",
                fontSize = if (wide) 16.sp else 14.sp,
                color = if (!historyMode) colors.primary else colors.onSurface.copy(alpha = 0.72f),
                modifier = Modifier
                    .onGloballyPositioned { c ->
                        val px = (c.positionInRoot().x - containerX - padPx).toInt()
                        val wpx = c.size.width
                        if (cells[0].first != px || cells[0].second != wpx) cells = listOf(px to wpx, cells[1])
                    }
                    .padding(horizontal = if (wide) 20.dp else 16.dp, vertical = if (wide) 8.dp else 6.dp),
            )
            Text(
                if (historyMode) "历史 · $historyCount" else "历史",
                fontSize = if (wide) 16.sp else 14.sp,
                color = if (historyMode) colors.primary else colors.onSurface.copy(alpha = 0.72f),
                modifier = Modifier
                    .onGloballyPositioned { c ->
                        val px = (c.positionInRoot().x - containerX - padPx).toInt()
                        val wpx = c.size.width
                        if (cells[1].first != px || cells[1].second != wpx) cells = listOf(cells[0], px to wpx)
                    }
                    .padding(horizontal = if (wide) 20.dp else 16.dp, vertical = if (wide) 8.dp else 6.dp),
            )
        }
    }
}

/** Plain text action used by the landscape queue header (顺序 / 下载 / 定位). */
@Composable
private fun PlainChip(
    label: String,
    colors: androidx.compose.material3.ColorScheme,
    enabled: Boolean,
    highlight: Boolean = false,
    wide: Boolean = false,
    onClick: () -> Unit,
) {
    val (pressMod, pressSource) = rememberPressModifier(pressedScale = 0.9f)
    Text(
        label,
        Modifier
            .padding(start = if (wide) 8.dp else 6.dp)
            .then(pressMod)
            .clip(RoundedCornerShape(50))
            .background(if (highlight) colors.primary.copy(alpha = 0.15f) else colors.onSurface.copy(alpha = 0.06f))
            .clickable(interactionSource = pressSource, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal = if (wide) 18.dp else 14.dp, vertical = if (wide) 10.dp else 7.dp),
        fontSize = if (wide) 16.sp else 14.sp,
        color = if (highlight) colors.primary else colors.onSurface.copy(alpha = 0.86f),
    )
}

/** Rounded chip used by the landscape queue header (下载 / 循环模式 / 定位). */
@Composable
private fun QueueChip(label:String,highlight:Boolean,colors:androidx.compose.material3.ColorScheme,enabled:Boolean,onClick:()->Unit) {
    val (pressMod, pressSource) = rememberPressModifier(pressedScale = 0.9f)
    Text(label,
        Modifier.padding(start=8.dp).then(pressMod).clip(RoundedCornerShape(50))
            .background(if(highlight) colors.primary.copy(alpha=.18f) else Color.Transparent)
            .clickable(interactionSource = pressSource, indication = null, enabled = enabled, onClick = onClick)
            .padding(horizontal=14.dp,vertical=6.dp),
        fontSize=13.5.sp,color=if(highlight) colors.primary else colors.onSurface.copy(alpha=.8f))
}

/** Chip whose label morphs in place with a squash-and-stretch spring. */
@Composable
private fun MorphChip(label:String,colors:androidx.compose.material3.ColorScheme,enabled:Boolean,onClick:()->Unit) {
    val (pressMod, pressSource) = rememberPressModifier(pressedScale = 0.9f)
    val sx = remember { Animatable(1f) }
    val sy = remember { Animatable(1f) }
    LaunchedEffect(label) {
        sx.snapTo(0.62f); sy.snapTo(1.22f)
        kotlinx.coroutines.coroutineScope {
            launch { sx.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessVeryLow)) }
            launch { sy.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessVeryLow)) }
        }
    }
    Box(
        Modifier.padding(start=8.dp).then(pressMod).clip(RoundedCornerShape(50))
            .background(colors.primary.copy(alpha=.14f))
            .graphicsLayer { scaleX = sx.value; scaleY = sy.value }
            .clickable(interactionSource = pressSource, indication = null, enabled = enabled, onClick = onClick)
            .animateContentSize(animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessVeryLow))
            .padding(horizontal=14.dp,vertical=6.dp),
    ) {
        AnimatedContent(
            targetState = label,
            transitionSpec = {
                val soft = spring<Float>(dampingRatio = 0.45f, stiffness = Spring.StiffnessVeryLow)
                (fadeIn(tween(360)) + scaleIn(soft, initialScale = 0.35f))
                    .togetherWith(fadeOut(tween(240)) + scaleOut(tween(360), targetScale = 0.35f))
            },
            label = "morphChip",
        ) { text ->
            Text(text,fontSize=13.5.sp,color=colors.primary,maxLines=1)
        }
    }
}
