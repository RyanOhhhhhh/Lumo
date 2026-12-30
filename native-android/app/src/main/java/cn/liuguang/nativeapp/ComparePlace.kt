package cn.liuguang.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage

internal data class Visit(val pin: Pin, val photo: Photo) {
    val date = pin.entry.localTime.toLocalDate()
}

internal fun nearbyVisits(anchor: Pin, all: List<Pin>) = all.asSequence()
    .filter { distanceKm(anchor,it) <= .2 }
    .sortedWith(compareBy<Pin> { it.entry.localTime }.thenBy { it.entry.story.id })
    .flatMap { pin -> pin.entry.photos.map { Visit(pin,it) } }.toList()

@Composable
internal fun ComparePlace(anchor: Pin, all: List<Pin>, reader: JournalReader, revision: Int, offline: Boolean) {
    val visits = remember(anchor,all) { nearbyVisits(anchor,all) }
    if (visits.isEmpty() || visits.first().date == visits.last().date) return
    var comparing by remember(visits) { mutableStateOf(false) }
    TextButton({ comparing=true }) { Text("过去与现在") }
    if (!comparing) return
    var before by remember(visits) { mutableStateOf(visits.first()) }
    var after by remember(visits) { mutableStateOf(visits.last()) }
    var split by remember { mutableFloatStateOf(.5f) }
    Dialog({ comparing=false },properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(horizontal=16.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text(anchor.placeName()+" · 200 米内",Modifier.weight(1f),maxLines=1)
                    TextButton({ comparing=false }) { Text("关闭") }
                }
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    CompareImage(after,reader,revision,offline)
                    Box(Modifier.fillMaxSize().drawWithContent {
                        clipRect(right=size.width*split) { this@drawWithContent.drawContent() }
                    }) { CompareImage(before,reader,revision,offline) }
                    Row(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth(split))
                        Box(Modifier.width(2.dp).fillMaxHeight().background(Color.White))
                    }
                }
                Slider(split,{ split=it },Modifier.semantics { contentDescription="左右对比" })
                VisitStrip("过去",before,remember(after.date,visits) { visits.filter { it.date < after.date } },
                    reader,revision,offline) { before=it }
                VisitStrip("现在",after,remember(before.date,visits) { visits.filter { it.date > before.date }.asReversed() },
                    reader,revision,offline) { after=it }
            }
        }
    }
}

@Composable
private fun CompareImage(visit: Visit, reader: JournalReader, revision: Int, offline: Boolean) {
    val photo=visit.photo
    key(photo.id,revision,offline) {
        Box(Modifier.fillMaxSize().background(Color.Black),contentAlignment=Alignment.Center) {
            val url=if (offline) null else reader.photoLinks(photo.id)?.let { runCatching { reader.imageUrl(photo,it,false) }.getOrNull() }
            val bytes by produceState<ByteArray?>(null) { value=if (offline) reader.cachedThumbnail(photo.id) else reader.thumbnail(photo.id) }
            if (bytes != null) AsyncImage(bytes,"照片预览",reader.images,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Text("暂无预览",color=Color.White)
            if (url != null) AsyncImage(url,visit.date.toString(),reader.images,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        }
    }
}

@Composable
private fun VisitStrip(label: String, selected: Visit, choices: List<Visit>, reader: JournalReader,
                       revision: Int, offline: Boolean, choose: (Visit)->Unit) {
    val colors=MaterialTheme.colorScheme
    Text("$label · ${selected.date} · ${selected.pin.placeName()}",maxLines=1,style=MaterialTheme.typography.labelLarge)
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp),modifier=Modifier.padding(vertical=4.dp)) {
        items(choices,key={ it.photo.id }) { visit ->
            Box(Modifier.size(54.dp).background(if (selected==visit) colors.primary else Color.Transparent)
                .semantics { contentDescription="$label ${visit.date}" }
                .clickable { choose(visit) }.padding(3.dp)) {
                val bytes by produceState<ByteArray?>(null,reader,revision,offline) {
                    value=if (offline) reader.cachedThumbnail(visit.photo.id) else reader.thumbnail(visit.photo.id)
                }
                if (bytes != null) AsyncImage(bytes,null,reader.images,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                else Text(visit.date.toString(),style=MaterialTheme.typography.labelSmall)
            }
        }
    }
}
