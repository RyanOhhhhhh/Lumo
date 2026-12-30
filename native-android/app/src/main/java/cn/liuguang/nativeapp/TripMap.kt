package cn.liuguang.nativeapp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal data class TripFilter(val day: LocalDate? = null, val place: String? = null,
    val province: String? = null, val city: String? = null)

internal fun Pin.placeName() = entry.story.place?.trim()?.takeIf { it.isNotEmpty() }
    ?: java.lang.String.format(java.util.Locale.US,"%.4f, %.4f",entry.story.lat,entry.story.lng)

internal fun tripDays(pins: List<Pin>) = pins.groupBy { it.entry.localTime.toLocalDate() }
    .filterValues { it.size >= 2 }.toSortedMap(reverseOrder())

internal fun tripPins(pins: List<Pin>, filter: TripFilter): List<Pin> = when {
    filter.day != null -> pins.filter { it.entry.localTime.toLocalDate() == filter.day }
        .sortedWith(compareBy<Pin> { it.entry.localTime.minusMinutes(it.entry.story.offset.toLong()) }
            .thenBy { it.entry.story.id })
    filter.province != null -> pins.filter { region(it.entry.story.place).first == filter.province }
    filter.city != null -> pins.filter { region(it.entry.story.place).second == filter.city }
    filter.place != null -> pins.filter { it.placeName() == filter.place }
    else -> pins
}

@Composable
internal fun TripMap(all: List<Pin>, pins: List<Pin>, period: FootprintPeriod, camera: MapCamera,
    reader: JournalReader, revision: Int, offline: Boolean, update: (FootprintPeriod) -> Unit, open: (Entry) -> Unit) {
    val filter = camera.filter
    val shown = remember(pins,filter) { tripPins(pins,filter) }
    val days = remember(pins) { tripDays(pins) }
    var choosing by remember { mutableStateOf(false) }
    var itinerary by remember { mutableStateOf(false) }
    fun reset() { camera.filter = TripFilter(); itinerary = false }
    val active = filter != TripFilter()
    androidx.activity.compose.BackHandler(active && !itinerary && !choosing) { reset() }
    if (active && (shown.isEmpty() || filter.day != null && shown.size < 2)) LaunchedEffect(filter) { reset() }
    var fog by rememberSaveable { mutableStateOf(false) }
    FootprintTools(all,pins,period,{ choosing = true },{ camera.filter = TripFilter(place = it) },
        fog,{ fog = !fog },update)
    if (fog && !active && pins.isNotEmpty()) Exploration(all,pins,period) { camera.filter = it }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false },title = { Text("每日轨迹") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { Text(if (days.isEmpty()) "这段时间里还没有一天包含两条带定位的照片记录。"
                    else "按记录时间直线连接当天的照片地点，仅供回顾，不代表实际行走路线。") }
                items(days.keys.toList()) { date ->
                    val stops = days.getValue(date)
                    TextButton({ camera.filter = TripFilter(day = date); choosing = false },Modifier.fillMaxWidth()) {
                        Text(date.toString(),Modifier.weight(1f))
                        Text("${stops.size} 条 · ${stops.sumOf { it.entry.photos.size }} 张")
                    }
                }
            }
        },confirmButton = { TextButton({ choosing = false }) { Text("关闭") } })
    if (active) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),verticalAlignment = Alignment.CenterVertically) {
            TextButton({ itinerary = true },Modifier.weight(1f)) {
                Text("${filter.province ?: filter.city ?: filter.place ?: filter.day} · ${shown.size} 条 ›",maxLines = 2)
            }
            if (filter.place != null && shown.isNotEmpty()) {
                val anchor=remember(shown) { shown.maxBy { it.entry.localTime } }
                ComparePlace(anchor,all,reader,revision,offline)
            }
            TextButton({ reset() }) { Text("退出筛选") }
        }
        if (itinerary) AlertDialog(onDismissRequest = { itinerary = false },
            title = { Text(if (filter.day != null) "当天行程" else "地点记录") },text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(shown,key = { it.entry.story.id }) { pin ->
                        TextButton({ itinerary = false; open(pin.entry) },Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(pin.entry.localTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) +
                                    " · ${pin.entry.photos.size} 张")
                                Text(pin.placeName(),maxLines = 2)
                                if (pin.entry.story.content.isNotBlank()) Text(pin.entry.story.content,maxLines = 2,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },confirmButton = { TextButton({ itinerary = false }) { Text("关闭") } })
    }
    val view = if (active) remember(camera,filter,shown) { MapCamera() } else camera
    Footprints(shown,view,reader,revision,offline,open,route = filter.day != null, fog = fog)
}

@Composable
internal fun TripLine(pins: List<Pin>, camera: MapCamera) {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val world = camera.world * density
        fun point(pin: Pin) = Offset(center.x + ((pin.x-camera.x)*world).toFloat(),
            center.y + ((pin.y-camera.y)*world).toFloat())
        for (i in 1 until pins.size) {
            val a = point(pins[i-1])
            val b = point(pins[i])
            if (maxOf(a.x,b.x) < 0 || minOf(a.x,b.x) > size.width ||
                maxOf(a.y,b.y) < 0 || minOf(a.y,b.y) > size.height) continue
            drawLine(Color.White,a,b,6.dp.toPx(),StrokeCap.Round)
            drawLine(ink,a,b,3.dp.toPx(),StrokeCap.Round)
        }
    }
}
