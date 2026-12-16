package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import kotlin.math.*

@Composable
private fun Cover(photo: Photo, reader: JournalReader, revision: Int, label: String) {
    val bytes by produceState<ByteArray?>(null, reader, photo.id, revision) { value = reader.thumbnail(photo.id) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
        if (bytes != null) AsyncImage(bytes, label, reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Text("照片", fontSize = 12.sp)
    }
}

@Composable
internal fun PhotoWall(photos: List<Pair<Entry, Photo>>, reader: JournalReader, revision: Int,
                       state: LazyGridState, open: (Entry) -> Unit) {
    if (photos.isEmpty()) Text("还没有照片", Modifier.padding(28.dp))
    LazyVerticalGrid(GridCells.Adaptive(106.dp), state = state, contentPadding = PaddingValues(10.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(photos, key = { it.second.id }) { (entry, photo) ->
            Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(9.dp)).clickable { open(entry) }) {
                Cover(photo, reader, revision, "${entry.localTime.toLocalDate()} 的照片")
            }
        }
    }
}

internal class MapCamera {
    var x by mutableDoubleStateOf(.5)
    var y by mutableDoubleStateOf(.5)
    var zoom by mutableDoubleStateOf(0.0)
    val world get() = 256 * 2.0.pow(zoom)
    fun fit(pins: List<Pin>, width: Double, height: Double) {
        val left = pins.minOf { it.x }
        val top = pins.minOf { it.y }
        val dx = pins.maxOf { it.x } - left
        val dy = pins.maxOf { it.y } - top
        x = left + dx/2
        y = top + dy/2
        zoom = log2(min(width / max(dx, 1e-8), height / max(dy, 1e-8)) / 256).coerceIn(1.0, 15.0)
    }
}

@Composable
internal fun Footprints(pins: List<Pin>, camera: MapCamera, reader: JournalReader, revision: Int,
                        offline: Boolean, open: (Entry) -> Unit) {
    if (pins.isEmpty()) {
        Text("还没有带地点坐标的照片记录", Modifier.padding(28.dp))
        return
    }
    var group by remember(pins) { mutableStateOf(emptyList<Pin>()) }
    if (group.isNotEmpty()) AlertDialog(onDismissRequest = { group = emptyList() },
        title = { Text("附近的 ${group.size} 条记录") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(group, key = { it.entry.story.id }) { pin ->
                    val entry = pin.entry
                    Row(Modifier.fillMaxWidth().clickable { open(entry) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(54.dp).clip(RoundedCornerShape(9.dp))) {
                            Cover(entry.photos.first(), reader, revision, "首图")
                        }
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(entry.localTime.toLocalDate().toString(), color = MaterialTheme.colorScheme.primary)
                            Text(entry.story.place ?: entry.story.content, maxLines = 2)
                        }
                    }
                }
            }
        }, confirmButton = { TextButton({ group = emptyList() }) { Text("关闭") } })
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant)) {
        val w = maxWidth.value.toDouble()
        val h = maxHeight.value.toDouble()
        fun fit() = camera.fit(pins, max(w-90, 1.0), max(h-130, 1.0))
        LaunchedEffect(camera) { if (camera.zoom == 0.0) fit() }
        val world = camera.world
        val left = camera.x*world - w/2
        val top = camera.y*world - h/2
        val z = floor(camera.zoom).toInt()
        val count = 1 shl z
        val tile = world / count
        var failed by remember(z, offline) { mutableStateOf(false) }
        Box(Modifier.fillMaxSize().pointerInput(w, h) {
            detectTransformGestures { center, pan, scale, _ ->
                val old = camera.world
                camera.zoom = (camera.zoom + log2(scale.toDouble())).coerceIn(1.0, 18.0)
                val factor = 1/old - 1/camera.world
                camera.x = (camera.x + (center.x/density-w/2)*factor - pan.x/density/camera.world).coerceIn(0.0, 1.0)
                camera.y = (camera.y + (center.y/density-h/2)*factor - pan.y/density/camera.world).coerceIn(0.0, 1.0)
            }
        }) {
            if (!offline && z > 0) {
                for (x in max(0, floor(left/tile).toInt())..min(count-1, floor((left+w)/tile).toInt()))
                    for (y in max(0, floor(top/tile).toInt())..min(count-1, floor((top+h)/tile).toInt())) {
                        key(x,y,z) {
                            val url = "https://webrd0${1+(x+y)%4}.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=$x&y=$y&z=$z"
                            AsyncImage(model = url, contentDescription = null, imageLoader = reader.images,
                                modifier = Modifier.absoluteOffset((x*tile-left).dp, (y*tile-top).dp)
                                    .wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize((tile+.5).dp),
                                contentScale = ContentScale.FillBounds, onError = { failed = true })
                        }
                    }
            }
            val visible = pins.filter { it.x*world-left in -22.0..w+22 && it.y*world-top in -22.0..h+22 }
            val clusters = mutableListOf<MutableList<Pin>>()
            for (pin in visible) {
                val near = clusters.firstOrNull {
                    abs(it.first().x-pin.x)*world < 56 && abs(it.first().y-pin.y)*world < 56
                }
                if (near == null) clusters.add(mutableListOf(pin)) else near.add(pin)
            }
            clusters.forEach { nearby ->
                val pin = nearby.first()
                Surface(onClick = { if (nearby.size == 1) open(pin.entry) else group = nearby },
                    modifier = Modifier.absoluteOffset((pin.x*world-left-24).dp, (pin.y*world-top-24).dp).size(48.dp),
                    shape = RoundedCornerShape(13.dp), border = BorderStroke(2.dp, Color.White), shadowElevation = 4.dp) {
                    Box {
                        Cover(pin.entry.photos.first(), reader, revision, pin.entry.story.place ?: "足迹照片")
                        if (nearby.size > 1) Text(nearby.size.toString(), Modifier.align(Alignment.BottomEnd)
                            .background(MaterialTheme.colorScheme.primary).padding(horizontal = 5.dp),
                            color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.sp)
                    }
                }
            }
        }
        Surface(Modifier.align(Alignment.BottomCenter).padding(10.dp), shape = RoundedCornerShape(22.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ camera.zoom = max(1.0, camera.zoom-1) }) { Text("−") }
                TextButton({ fit() }) { Text("查看全部") }
                TextButton({ camera.zoom = min(18.0, camera.zoom+1) }) { Text("＋") }
                Text(if (offline) "离线" else "© 高德地图", Modifier.padding(end = 12.dp), fontSize = 11.sp)
            }
        }
        if (failed || offline) Surface(Modifier.align(Alignment.TopCenter), shape = RoundedCornerShape(10.dp)) {
            Text(if (offline) "离线 · 只显示照片位置" else "部分底图加载失败", Modifier.padding(8.dp))
        }
    }
}
