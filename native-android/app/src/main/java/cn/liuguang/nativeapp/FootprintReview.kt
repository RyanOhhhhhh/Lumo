package cn.liuguang.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.MonthDay
import java.time.format.DateTimeFormatter

internal class MemoryDeck {
    private var members = emptySet<Long>()
    private val remaining = mutableListOf<Long>()

    fun next(ids: List<Long>,current: Long?): Long? {
        val pool = ids.toSet()
        if (pool.isEmpty()) return null
        if (pool != members || remaining.isEmpty()) {
            members = pool
            remaining.clear()
            remaining.addAll(pool.shuffled())
        }
        if (remaining.size > 1 && remaining.last() == current) {
            java.util.Collections.swap(remaining,0,remaining.lastIndex)
        }
        return remaining.removeAt(remaining.lastIndex)
    }
}

internal fun List<Entry>.sameDayHistory(anchor: LocalDate,today: LocalDate): List<Entry> {
    val target = MonthDay.from(anchor)
    return filter {
        val day = it.localTime.toLocalDate()
        day <= today && MonthDay.from(day) == target
    }.chronological()
}

internal fun List<Pin>.reviewDays() = sortedByDescending { it.entry.localTime }
    .groupBy { it.entry.localTime.toLocalDate() }

@Composable
internal fun FootprintReview(state: MemoryState,entries: List<Entry>,reader: JournalReader,revision: Int,
                            offline: Boolean,open: (Entry) -> Unit) {
    val period = state.footprintPeriod
    val all = remember(entries) { entries.mapNotNull { it.pin() } }
    val visible = remember(all,period) { all.filter(period::matches) }
    val days = remember(visible) { visible.reviewDays() }
    val camera = remember(period) { MapCamera() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.widthIn(max=660.dp).fillMaxSize()) {
        if (all.isEmpty()) {
            Text("还没有带照片和定位的记录。添加照片并保留定位后，就可以在这里回顾。",Modifier.padding(24.dp))
            return@Column
        }
        FootprintTools(all,visible,period) {
            state.footprintPeriod = it
            state.trips.requestScrollToItem(0)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("${days.size} 天 · ${visible.size} 条 · ${visible.sumOf { it.entry.photos.size }} 张照片",
                Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
            TextButton({ state.mapVisible = !state.mapVisible }) { Text(if (state.mapVisible) "按日回看" else "在地图看") }
        }
        if (state.mapVisible) Footprints(visible,camera,reader,revision,offline,open)
        else if (days.isEmpty()) Text("这段时间还没有足迹",Modifier.padding(18.dp))
        else LazyColumn(state=state.trips,contentPadding=PaddingValues(horizontal=16.dp,vertical=6.dp),
            verticalArrangement=Arrangement.spacedBy(8.dp)) {
            days.forEach { (day,pins) ->
                item("day-$day") {
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(day.toString(),Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                        TextButton({ state.visit(day) }) { Text("看当天") }
                    }
                }
                items(pins,key={ it.entry.story.id }) { pin ->
                    val entry = pin.entry
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(colors.surface)
                        .clickable { open(entry) }.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(76.dp).clip(RoundedCornerShape(12.dp))) {
                            Cover(entry.photos.first(),reader,revision,"足迹封面")
                        }
                        Column(Modifier.weight(1f).padding(horizontal=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                            Text(entry.story.place?.takeIf { it.isNotBlank() } ?: "未命名地点",
                                style=MaterialTheme.typography.titleSmall,maxLines=1,overflow=TextOverflow.Ellipsis)
                            if (entry.story.content.isNotBlank()) Text(entry.story.content,maxLines=2,
                                style=MaterialTheme.typography.bodyMedium,overflow=TextOverflow.Ellipsis)
                            Text(entry.localTime.format(DateTimeFormatter.ofPattern("HH:mm")) + " · ${entry.photos.size} 张照片",
                                color=colors.onSurfaceVariant,style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
