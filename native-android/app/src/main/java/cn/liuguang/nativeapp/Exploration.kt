package cn.liuguang.nativeapp

import android.graphics.Path
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.*

internal fun distanceKm(a: Pin, b: Pin): Double {
    val start = Math.toRadians(requireNotNull(a.entry.story.lat))
    val end = Math.toRadians(requireNotNull(b.entry.story.lat))
    val lon = Math.toRadians(requireNotNull(b.entry.story.lng)-requireNotNull(a.entry.story.lng))
    val h = sin((end-start)/2).pow(2) + cos(start)*cos(end)*sin(lon/2).pow(2)
    return 12742.0 * asin(sqrt(h.coerceIn(0.0,1.0)))
}

internal class ExplorationStats(all: List<Pin>, visible: List<Pin>) {
    val lit = mutableSetOf<String>()
    val days = mutableMapOf<String,MutableSet<LocalDate>>()
    val fresh = mutableSetOf<String>()
    val start = visible.minWithOrNull(compareBy<Pin> {
        it.entry.localTime.minusMinutes(it.entry.story.offset.toLong())
    }.thenBy { it.entry.story.id })
    val farthest = start?.let { from ->
        visible.maxByOrNull { distanceKm(from,it) }?.let { it to distanceKm(from,it) }
    }
    init {
        val first = mutableMapOf<String,LocalDate>()
        for (pin in all) {
            val city = region(pin.entry.story.place).second ?: continue
            val date = pin.entry.localTime.toLocalDate()
            if (first[city]?.let { date < it } != false) first[city] = date
        }
        for (pin in visible) {
            val (province,city) = region(pin.entry.story.place)
            if (province != null) lit.add(province)
            if (city == null) continue
            val day = pin.entry.localTime.toLocalDate()
            days.getOrPut(city) { mutableSetOf() }.add(day)
            if (day == first[city]) fresh.add(city)
        }
    }
}

// Build the mask only on viewport updates. Panning and zooming transform it with the tiles.
@Composable
internal fun FogLayer(clusters: List<List<Pin>>, frame: Frame, camera: MapCamera, density: Float) {
    val mask = remember(clusters,frame,density) {
        Path().apply {
            for (group in clusters) {
                val pin = group.first()
                addCircle(((pin.x-frame.x)*frame.world*density).toFloat(),
                    ((pin.y-frame.y)*frame.world*density).toFloat(), 70f*density, Path.Direction.CW)
            }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        val world = camera.world
        val canvas = drawContext.canvas.nativeCanvas
        val saved = canvas.save()
        try {
            canvas.translate(center.x+((frame.x-camera.x)*world*density).toFloat(),
                center.y+((frame.y-camera.y)*world*density).toFloat())
            val scale = (world/frame.world).toFloat()
            canvas.scale(scale,scale)
            canvas.clipOutPath(mask)
            canvas.drawColor(0xA62C424B.toInt())
        } finally { canvas.restoreToCount(saved) }
    }
}

private fun shortName(name: String) = when (name) {
    "内蒙古自治区" -> "内蒙古"
    "黑龙江省" -> "黑龙江"
    else -> name.take(2)
}

@Composable
internal fun Exploration(all: List<Pin>, pins: List<Pin>, period: FootprintPeriod, focus: (TripFilter) -> Unit) {
    val stats = remember(all,pins) { ExplorationStats(all,pins) }
    var details by remember(period) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(onClick={ details=true },shape=RoundedCornerShape(16.dp),color=colors.secondaryContainer,
        modifier=Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=4.dp)) {
        Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("已点亮 ${stats.lit.size} 省区 · ${stats.days.size} 城市",Modifier.weight(1f),
                style=MaterialTheme.typography.titleSmall)
            Text("探索足迹 ›",style=MaterialTheme.typography.labelLarge)
        }
    }
    if (!details) return
    fun choose(filter: TripFilter) { details=false; focus(filter) }
    AlertDialog(onDismissRequest={ details=false },title={ Text("探索足迹") },text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item {
                Text(period.title + if (period.year != null) " · 首次记录 ${stats.fresh.size} 座城市" else "")
                Text("亮圈表示照片所在区域，范围随缩放变化。省市按记录中的地点名识别，点亮后可点击查看。",style=MaterialTheme.typography.bodySmall)
            }
            items(provinces.toList().chunked(4)) { row ->
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    for (name in row) {
                        val on = name in stats.lit
                        Surface(modifier=Modifier.weight(1f).clickable(enabled=on) { choose(TripFilter(province=name)) },
                            color=if (on) colors.primary else colors.surfaceVariant,
                            shape=RoundedCornerShape(10.dp)) {
                            Box(Modifier.heightIn(min=48.dp),contentAlignment=Alignment.Center) {
                                Text(shortName(name),style=MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    repeat(4-row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
            val far = stats.farthest
            if (far != null && far.second >= 0.1) item {
                HorizontalDivider()
                Text("距本期最早记录最远",style=MaterialTheme.typography.titleSmall)
                TextButton({ choose(TripFilter(place=far.first.placeName())) },Modifier.fillMaxWidth()) {
                    Text("${far.first.placeName()} · 直线约 ${java.lang.String.format(java.util.Locale.CHINA,"%.1f",far.second)} 公里 ›")
                }
            }
            item {
                HorizontalDivider()
                Text("城市足迹",style=MaterialTheme.typography.titleMedium)
                Text(if (stats.days.isEmpty()) "没有可识别的城市，照片仍在地图上点亮。"
                    else "按记录当地日期计数，同城同日算一天。",style=MaterialTheme.typography.bodySmall)
            }
            items(stats.days.keys.sortedByDescending { stats.days.getValue(it).size }) { city ->
                Row(Modifier.fillMaxWidth().clickable { choose(TripFilter(city=city)) }.padding(vertical=12.dp)) {
                    Text(city,Modifier.weight(1f))
                    if (period.year != null && city in stats.fresh) Text("首次  ",color=colors.primary)
                    Text("${stats.days.getValue(city).size} 天 ›")
                }
            }
        }
    },confirmButton={ TextButton({ details=false }) { Text("关闭") } })
}
