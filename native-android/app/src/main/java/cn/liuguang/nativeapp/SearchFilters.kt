package cn.liuguang.nativeapp

import android.app.DatePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal data class SearchFilters(val from: LocalDate? = null, val until: LocalDate? = null,
    val hasPhotos: Boolean? = null, val place: String = "", val mood: String? = null) {
    val active get() = from != null || until != null || hasPhotos != null || place.isNotBlank() || mood != null
    fun apply(entries: List<Entry>, query: String): List<Entry> {
        if (!active) return entries.search(query)
        val source = if (query.isBlank()) entries else entries.search(query)
        return source.filter {
            val date = it.localTime.toLocalDate()
            (from == null || date >= from) && (until == null || date <= until) &&
                (hasPhotos == null || it.photos.isNotEmpty() == hasPhotos) &&
                (place.isBlank() || it.story.place.orEmpty().contains(place.trim(),ignoreCase=true)) &&
                (mood == null || mood.equals(it.story.mood,ignoreCase=true))
        }
    }
}

@Composable
internal fun FilterBar(filters: SearchFilters, entries: List<Entry>, change: (SearchFilters) -> Unit) {
    val context = LocalContext.current
    var dates by remember { mutableStateOf(false) }
    var location by remember { mutableStateOf(false) }
    var feeling by remember { mutableStateOf(false) }
    if (feeling) MoodPicker(filters.mood,{ feeling=false },title="按心情筛选") {
        change(filters.copy(mood=it))
        feeling=false
    }
    if (location) PlaceFilter(entries,filters.place,{ location=false }) {
        change(filters.copy(place=it))
        location=false
    }
    var warning by remember { mutableStateOf(false) }
    fun pick(start: Boolean) {
        val initial = (if (start) filters.from ?: filters.until else filters.until ?: filters.from) ?: LocalDate.now()
        DatePickerDialog(context, { _, y, m, d ->
            val day = LocalDate.of(y, m + 1, d)
            val next = if (start) filters.copy(from = day) else filters.copy(until = day)
            warning = next.from != null && next.until != null && next.from > next.until
            if (!warning) change(next)
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }
    if (dates) AlertDialog(onDismissRequest={ dates=false },title={ Text("时间范围") },text={
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val today = LocalDate.now()
            for ((label,first) in listOf("近 7 天" to today.minusDays(6),"近 30 天" to today.minusDays(29),
                "本月" to today.withDayOfMonth(1),"今年" to today.withDayOfYear(1))) {
                TextButton({ change(filters.copy(from=first,until=today)); dates=false },Modifier.fillMaxWidth()) { Text(label) }
            }
            HorizontalDivider()
            TextButton({ pick(true) }) { Text(filters.from?.let { "从 $it" } ?: "开始日期") }
            TextButton({ pick(false) }) { Text(filters.until?.let { "至 $it" } ?: "结束日期") }
            if (warning) Text("结束日期不能早于开始日期",color=MaterialTheme.colorScheme.error)
        }
    },dismissButton={ TextButton({ change(filters.copy(from=null,until=null)); dates=false }) { Text("不限时间") } },
        confirmButton={ TextButton({ dates=false }) { Text("完成") } })
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        val range = filters.from != null || filters.until != null
        FilterChip(range,{ warning=false; dates=true },{ Text(if (range) "${filters.from ?: "不限"} 至 ${filters.until ?: "不限"}" else "时间范围") })
        FilterChip(filters.place.isNotBlank(),{ location=true },{
            Text(filters.place.ifBlank { "地点" },Modifier.widthIn(max=140.dp),maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        })
        FilterChip(filters.mood!=null,{ feeling=true },{ Text(filters.mood?.moodLabel() ?: "心情") })
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(true, false).forEach { photo ->
            FilterChip(filters.hasPhotos == photo, {
                change(filters.copy(hasPhotos = if (filters.hasPhotos == photo) null else photo))
            }, { Text(if (photo) "有照片" else "纯文字") })
        }
        Spacer(Modifier.weight(1f))
        TextButton({ warning=false; change(SearchFilters()) }) { Text("重置筛选") }
    }
}

@Composable
private fun PlaceFilter(entries: List<Entry>, initial: String, dismiss: () -> Unit, select: (String) -> Unit) {
    var value by remember { mutableStateOf(initial) }
    val places = remember(entries) { entries.mapNotNull { it.story.place?.trim()?.ifBlank { null } }.distinct() }
    AlertDialog(onDismissRequest=dismiss,title={ Text("按地点筛选") },text={
        Column {
            OutlinedTextField(value,{ value=it },singleLine=true,label={ Text("地点名称或部分文字") })
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=240.dp)) {
                val matches = places.filter { it.contains(value.trim(),ignoreCase=true) }
                items(matches.size) { i ->
                    Text(matches[i],Modifier.fillMaxWidth().clickable { select(matches[i]) }.padding(vertical=12.dp))
                }
            }
        }
    },dismissButton={ TextButton({ select("") }) { Text("不限地点") } },
        confirmButton={ TextButton({ select(value.trim()) }) { Text("应用") } })
}
