package top.izuna.yuling

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp

/** NowPlayingProgressView's 10dp round rail, 13sp times and scrub inertia; no Android slider knob. */
@Composable
internal fun PlayerProgress(value:Float,position:Double,duration:Double,expansion:Float,enabled:Boolean,
    onScrub:(Float)->Unit,onCancel:()->Unit,onCommit:(Float)->Unit,modifier:Modifier,inlineTimes:Float=0f,
    frost:FrostBackdrop?=null) {
    val ink=MaterialTheme.colorScheme.onSurface
    val dark=LocalFoliaDark.current
    val app=FoliaApp.from(LocalContext.current)
    app.appearanceVersion
    val liquidEnabled=app.displaySettings.liquidGlassEnabled
    val density=LocalDensity.current
    val timePaint=remember {android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)}
    val timeReserve=remember(duration,density) {
        timePaint.textSize=11*density.density*density.fontScale
        val widest=formatTime(duration).map { if(it.isDigit()) '0' else it }.joinToString("")
        timePaint.measureText(widest)+with(density) { 10.dp.toPx() }
    }
    val railInset=rememberUpdatedState(timeReserve*inlineTimes)
    fun trackWidth(width:Int)=(width-2*railInset.value).coerceAtLeast(1f)
    fun fractionAt(x:Float,width:Int)=((x-railInset.value)/trackWidth(width)).coerceIn(0f,1f)
    val scope=rememberCoroutineScope()
    val press=remember {Animatable(1f)}
    var dragging by remember {mutableStateOf(false)}
    var interacted by remember {mutableStateOf(false)}
    var pending by remember {mutableStateOf<Float?>(null)}
    var inertia by remember {mutableStateOf<Job?>(null)}
    var boxSize by remember {mutableStateOf(IntSize.Zero)}
    val scrub=rememberUpdatedState(onScrub);val commit=rememberUpdatedState(onCommit);val cancel=rememberUpdatedState(onCancel)
    val live=rememberUpdatedState(value)
    LaunchedEffect(dragging) {
        if(!interacted) return@LaunchedEffect
        if(dragging) press.animateTo(1.04f,spring(.86f,900f))
        else {press.animateTo(.97f,spring(.86f,900f));press.animateTo(1f,spring(.86f,900f))}
    }
    DisposableEffect(Unit) {onDispose {inertia?.cancel()}}
    LaunchedEffect(enabled) {if(!enabled) {inertia?.cancel();pending=null;dragging=false;cancel.value()}}
    fun finish() {pending?.let {commit.value(it)};pending=null;dragging=false}
    // Metrics used by the glass capsule match the Canvas geometry below exactly.
    val timeTextSizePx=playerMix(13f,11f,inlineTimes)*density.density*density.fontScale
    val expandedAscentPx=remember(timeTextSizePx) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize=timeTextSizePx }.ascent()
    }
    Box(modifier.onSizeChanged { boxSize=it }) {
        if (frost!=null && liquidEnabled && expansion>.35f && boxSize.width>0 && boxSize.height>0) {
            val thicknessPx=with(density) { playerMix(playerMix(2f,10f,expansion),4f,inlineTimes).dp.toPx() }
            val timeBaselinePx=boxSize.height-with(density) { 12.dp.toPx() }
            val expandedTrackTopPx=timeBaselinePx+expandedAscentPx-with(density) { 20.dp.toPx() }
            val topPx=playerMix(playerMix(0f,expandedTrackTopPx.coerceAtLeast(with(density) { 10.dp.toPx() }),expansion),
                (boxSize.height-thicknessPx)/2f,inlineTimes)
            val leftPx=railInset.value.coerceAtMost(boxSize.width/2f)
            val widthPx=boxSize.width-2f*leftPx
            val padV=(thicknessPx*.45f+with(density) { 4.dp.toPx() }).coerceAtLeast(with(density) { 4.dp.toPx() })
            val padH=(thicknessPx*.55f+with(density) { 5.dp.toPx() }).coerceAtLeast(with(density) { 8.dp.toPx() })
            val glassHeightPx=thicknessPx+2f*padV
            val glassWidthPx=widthPx+2f*padH
            val cornerPx=glassHeightPx/2f
            Box(
                Modifier.offset(
                    x=with(density) { (leftPx-padH).toDp() },
                    y=with(density) { (topPx-padV).toDp() },
                ).size(
                    width=with(density) { glassWidthPx.toDp() },
                    height=with(density) { glassHeightPx.toDp() },
                ).graphicsLayer { alpha=((expansion-.35f)/.25f).coerceIn(0f,1f) }
                    .clip(RoundedCornerShape(50))
                    .frostedBackdrop(frost,dark,lens=true,cornerRadiusPx=cornerPx,refracting=true)
            ) {
                Box(Modifier.matchParentSize().liquidGlassSurface(
                    enabled=true,
                    dark=dark,
                    cornerRadiusPx=cornerPx,
                    seed=7.2f,
                ))
                Box(Modifier.matchParentSize().liquidGlassFinish(dark=dark,cornerRadiusPx=cornerPx))
            }
        }
        Canvas(Modifier.matchParentSize().semantics {
            contentDescription="播放进度";progressBarRangeInfo=ProgressBarRangeInfo(value,0f..1f)
            if(enabled)setProgress {commit.value(it.coerceIn(0f,1f));true}
        }.then(if(enabled) Modifier.pointerInput(Unit) {
            detectTapGestures {point->
                inertia?.cancel();interacted=true
                commit.value(fractionAt(point.x,size.width))
                scope.launch {press.animateTo(1.04f,spring(.86f,900f));press.animateTo(.97f,spring(.86f,900f));press.animateTo(1f,spring(.86f,900f))}
            }
        }.pointerInput(Unit) {
            val tracker=VelocityTracker()
            detectHorizontalDragGestures(onDragStart={point->
                inertia?.cancel();tracker.resetTracking();interacted=true;dragging=true
                pending=fractionAt(point.x,size.width);scrub.value(pending!!)
            },onDragCancel={pending=null;dragging=false;cancel.value()},onDragEnd={
                var speed=tracker.calculateVelocity().x
                if(abs(speed)<900) finish() else inertia=scope.launch {
                    var previous=withFrameNanos {it}
                    while(true) {
                        val now=withFrameNanos {it};val dt=((now-previous)/1e9f).coerceIn(.001f,.032f);previous=now
                        speed*=exp(-13.4f*dt)
                        val next=((pending?:live.value)+speed*dt/trackWidth(size.width)).coerceIn(0f,1f)
                        pending=next;scrub.value(next)
                        if(next==0f||next==1f||abs(speed)<24) break
                    }
                    finish()
                }
            }) {change,dx->
                change.consume();tracker.addPosition(change.uptimeMillis,change.position)
                pending=((pending?:live.value)+dx/trackWidth(size.width)).coerceIn(0f,1f);scrub.value(pending!!)
            }
        } else Modifier)) {
            timePaint.textSize=playerMix(13f,11f,inlineTimes)*density.density*density.fontScale
            timePaint.color=ink.copy(alpha=((expansion-.35f)/.65f).coerceIn(0f,1f)).toArgb()
            val thickness=playerMix(playerMix(2f,10f,expansion),4f,inlineTimes).dp.toPx()
            val timeBaseline=size.height-12.dp.toPx()
            val expandedTrackTop=timeBaseline+timePaint.ascent()-20.dp.toPx()
            val top=playerMix(playerMix(0f,expandedTrackTop.coerceAtLeast(10.dp.toPx()),expansion),(size.height-thickness)/2,inlineTimes)
            val left=railInset.value.coerceAtMost(size.width/2)
            val width=size.width-2*left
            val fraction=(pending?:value).coerceIn(0f,1f)
            scale(press.value,press.value,Offset(size.width/2,top+thickness/2)) {
                val corner=CornerRadius(thickness/2)
                drawRoundRect(ink.copy(alpha=61/255f),Offset(left,top),Size(width,thickness),corner)
                drawRoundRect(ink.copy(alpha=217/255f),Offset(left,top),Size(width*fraction,thickness),corner)
            }
            if(expansion>.35f) drawContext.canvas.nativeCanvas.apply {
                val start=formatTime(position)
                val end=formatTime(duration)
                val baseline=playerMix(timeBaseline,top+thickness/2-(timePaint.ascent()+timePaint.descent())/2,inlineTimes)
                val gap=10.dp.toPx()
                drawText(start,left-inlineTimes*(gap+timePaint.measureText(start)),baseline,timePaint)
                drawText(end,playerMix(left+width-timePaint.measureText(end),left+width+gap,inlineTimes),baseline,timePaint)
            }
        }
    }
}
