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

internal data class SearchFilters(val from: LocalDate? = null, val until: LocalDate? = null, val hasPhotos: Boolean? = null) {
    val active get() = from != null || until != null || hasPhotos != null
    fun apply(entries: List<Entry>, query: String): List<Entry> {
        if (!active) return entries.search(query)
        val source = if (query.isBlank()) entries else entries.search(query)
        return source.filter {
            val date = it.localTime.toLocalDate()
            (from == null || date >= from) && (until == null || date <= until) &&
                (hasPhotos == null || it.photos.isNotEmpty() == hasPhotos)
        }
    }
}

@Composable
internal fun FilterBar(filters: SearchFilters, change: (SearchFilters) -> Unit) {
    val context = LocalContext.current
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
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(filters.from != null, { pick(true) }, { Text(filters.from?.let { "从 $it" } ?: "开始日期") })
        FilterChip(filters.until != null, { pick(false) }, { Text(filters.until?.let { "至 $it" } ?: "结束日期") })
        TextButton({ warning = false; change(SearchFilters()) }) { Text("重置筛选") }
    }
    if (warning) Text("结束日期不能早于开始日期", color = MaterialTheme.colorScheme.error)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(true, false).forEach { photo ->
            FilterChip(filters.hasPhotos == photo, {
                change(filters.copy(hasPhotos = if (filters.hasPhotos == photo) null else photo))
            }, { Text(if (photo) "有照片" else "纯文字") })
        }
    }
}
