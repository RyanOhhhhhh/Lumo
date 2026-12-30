package cn.liuguang.nativeapp

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlin.math.*

internal class ReplayCursor(pins: List<Pin>) {
    val stops = pins.sortedWith(compareBy<Pin> {
        it.entry.localTime.minusMinutes(it.entry.story.offset.toLong())
    }.thenBy { it.entry.story.id })
    init { require(stops.size >= 2) }
    val current get() = stops[index]
    var index by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(true)
        private set
    var following by mutableStateOf(true)
        private set
    var speed by mutableIntStateOf(1)
        private set
    var automatic=false
        private set
    val last get() = index == stops.lastIndex
    fun faster() { speed = when (speed) { 1 -> 2; 2 -> 4; else -> 1 } }
    fun pause() { playing=false }
    fun manual() { pause(); following=false }
    fun seek(target: Int) {
        pause()
        automatic=false
        index=target.coerceIn(stops.indices)
        following=true
    }
    fun toggle() {
        if (playing) return pause()
        if (last) index=0
        following=true
        playing=true
    }
    fun advance() {
        if (!playing) return
        automatic=true
        if (!last) index++
        if (last) pause()
    }
    // Bound per-frame drawing even on a multi-year journey.
    fun trail(): List<Pin> = stops.subList(max(0,index-23),index+1)
}

internal fun ReplayCursor.targetFrame(): Frame {
    val adjacent = stops[if (index==0) 1 else index-1]
    val span = max(abs(current.x-adjacent.x),abs(current.y-adjacent.y))
    val zoom = log2(105.0/(256*span.coerceAtLeast(1e-8))).coerceIn(1.0,15.0)
    return Frame(current.x,current.y,zoom)
}

private fun MapCamera.setFrame(view: Frame) {
    x=view.x
    y=view.y
    zoom=view.zoom
}

@Composable
internal fun FootprintReplay(pins: List<Pin>,reader: JournalReader,revision: Int,offline: Boolean,
                             open: (Entry) -> Unit,close: () -> Unit) {
    val cursor = remember(pins) { ReplayCursor(pins) }
    val camera = remember(cursor) { MapCamera().apply { setFrame(cursor.targetFrame()) } }
    val motion = LocalDisplay.current.motion
    val entry = cursor.current.entry
    fun detail(item: Entry) {
        cursor.pause()
        close()
        open(item)
    }
    LifecycleResumeEffect(cursor) { onPauseOrDispose { cursor.pause() } }
    LaunchedEffect(cursor,cursor.playing,cursor.index,cursor.speed) {
        if (cursor.playing) {
            delay(4000L/cursor.speed)
            cursor.advance()
        }
    }
    var previous by remember(cursor) { mutableIntStateOf(0) }
    LaunchedEffect(cursor,cursor.index,cursor.following,motion) {
        if (!cursor.following) return@LaunchedEffect
        val from=camera.frame()
        val target=cursor.targetFrame()
        val adjacent = cursor.index == previous+1
        previous=cursor.index
        // Avoid fetching tiles for every place between distant points or while scrubbing.
        val travel = max(abs(from.x-target.x),abs(from.y-target.y))*from.world
        if (motion && cursor.automatic && adjacent && travel <= 700 && abs(from.zoom-target.zoom)<2.5) {
            animate(0f,1f,animationSpec=tween(520)) { fraction,_ ->
                if (cursor.following) {
                    camera.x=from.x+(target.x-from.x)*fraction
                    camera.y=from.y+(target.y-from.y)*fraction
                    camera.zoom=from.zoom+(target.zoom-from.zoom)*fraction
                }
            }
        }
        if (cursor.following) camera.setFrame(target)
    }
    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                    TextButton(close) { Text("退出回放") }
                    Text("足迹时光",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    Text("${cursor.index+1} / ${cursor.stops.size}")
                    TextButton(cursor::faster) { Text("${cursor.speed}×") }
                }
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                    val map: @Composable () -> Unit = {
                        FootprintMap(listOf(cursor.current),camera,reader,revision,offline,::detail,playback=cursor)
                    }
                    val controls: @Composable () -> Unit = {
                        ReplayControls(cursor,reader,revision,motion) { detail(entry) }
                    }
                    if (maxHeight<420.dp && maxWidth>520.dp) Row {
                        Box(Modifier.weight(1f)) { map() }
                        Box(Modifier.width(284.dp).verticalScroll(rememberScrollState())) { controls() }
                    } else Column {
                        Box(Modifier.weight(1f)) { map() }
                        Box(Modifier.heightIn(max=this@BoxWithConstraints.maxHeight*.55f).verticalScroll(rememberScrollState())) { controls() }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplayControls(cursor: ReplayCursor,reader: JournalReader,revision: Int,
                           motion: Boolean,open: () -> Unit) {
    val entry=cursor.current.entry
    val date=remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }
    Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=6.dp)) {
        Surface(onClick=open,shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
                key(entry.story.id) {
                    Box(Modifier.size(62.dp).clip(RoundedCornerShape(12.dp))
                        .then(if (motion) Modifier.photoEntrance() else Modifier)) {
                        Cover(entry.photos.first(),reader,revision,"本站照片",enableMotion=false)
                    }
                }
                Column(Modifier.weight(1f).padding(start=10.dp)) {
                    Text(entry.localTime.format(date),style=MaterialTheme.typography.labelMedium)
                    Text(entry.story.place?.takeIf { it.isNotBlank() } ?: entry.story.content.ifBlank { "照片记录" },
                        maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
                    Text("${entry.photos.size} 张照片 · 查看记录 ›",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        Slider(value=cursor.index.toFloat(),onValueChange={ cursor.seek(it.roundToInt()) },
            valueRange=0f..cursor.stops.lastIndex.toFloat(),
            modifier=Modifier.semantics { contentDescription="回放进度" })
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
            TextButton({ cursor.seek(cursor.index-1) },enabled=cursor.index>0) { Text("上一站") }
            FilledTonalButton(cursor::toggle) { Text(when {
                cursor.playing -> "暂停"
                cursor.last -> "重播"
                else -> "播放"
            }) }
            TextButton({ cursor.seek(cursor.index+1) },enabled=!cursor.last) { Text("下一站") }
        }
        Text("最近 24 站按记录时间连线，非实际行走路线。",style=MaterialTheme.typography.bodySmall,
            color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
