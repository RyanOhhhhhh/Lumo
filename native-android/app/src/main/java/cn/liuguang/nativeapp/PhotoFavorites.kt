package cn.liuguang.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val Photo.albumKey get() = "$storyId-$id"

internal class PhotoFavorites(context: Context,owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-photo-favorites",0)
    var keys by mutableStateOf(prefs.getStringSet("ids",emptySet()).orEmpty().toSet())
        private set

    // 0.28 only stored positive IDs. Import them once without clearing other devices' stars.
    private var pending = prefs.getStringSet("pending",keys).orEmpty().toSet()
    private val lock = Mutex()
    var revision by mutableIntStateOf(0)
        private set
    var waiting by mutableStateOf(pending.isNotEmpty())
        private set

    private fun persist() {
        prefs.edit {
            putStringSet("ids",keys)
            putStringSet("pending",pending)
        }
    }

    suspend fun sync(visible: Set<String>,send: (Map<String,Boolean>) -> Set<String>) = lock.withLock {
        val version = revision
        val updates = pending.intersect(visible).associateWith { it in keys }
        val remote = withContext(Dispatchers.IO) {
            if (updates.isEmpty()) send(emptyMap())
            else {
                var result = emptySet<String>()
                for (chunk in updates.keys.chunked(200)) result = send(chunk.associateWith(updates::getValue))
                result
            }
        }
        if (version == revision) {
            pending = pending - updates.keys
            keys = remote + keys.intersect(pending)
            waiting = false
            persist()
        }
    }

    fun contains(photo: Photo) = photo.albumKey in keys
    fun toggle(photo: Photo) = setSaved(setOf(photo.albumKey),!contains(photo))
    fun setSaved(ids: Set<String>, saved: Boolean) {
        keys = if (saved) keys + ids else keys - ids
        pending = pending + ids
        waiting = true
        revision++
        persist()
    }
}

@Composable
internal fun FavoriteButton(favorites: PhotoFavorites,photo: Photo) {
    val saved = favorites.contains(photo)
    TextButton({ favorites.toggle(photo) }) {
        Text(if (saved) "已收藏" else "收藏",color=if (saved) Color(0xffffda87) else Color.White)
    }
}

internal fun wallMonths(entries: List<Entry>,stars: Set<String>?,live: Set<String>?,album: Set<String>? = null) =
    entries.mapNotNull { entry ->
        val visible = entry.photos.filter { photo ->
            (album == null || photo.albumKey in album) &&
            (stars == null || photo.albumKey in stars) && (live == null || photo.albumKey in live)
        }
        when (visible.size) {
            0 -> null
            entry.photos.size -> entry
            else -> entry.copy(photos=visible)
        }
    }.groupBy { YearMonth.from(it.localTime) }

internal fun monthIndex(months: Map<YearMonth,List<Entry>>,collapsed: List<String>,target: YearMonth): Int {
    var index = 1 // Grid controls precede the first month.
    for ((month,records) in months) {
        if (month == target) return index
        index++
        if (month.toString() !in collapsed) index += records.sumOf { it.photos.size }
    }
    return 0
}

@Composable
internal fun MonthPicker(months: List<YearMonth>,close: () -> Unit,choose: (YearMonth) -> Unit) {
    AlertDialog(onDismissRequest=close,title={ Text("跳转年月") },text={
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=400.dp)) {
            months.groupBy { it.year }.forEach { (year,available) ->
                item { Text("$year 年",style=MaterialTheme.typography.titleMedium) }
                items(available.chunked(4)) { group ->
                    Row(Modifier.fillMaxWidth()) {
                        for (month in group) Box(Modifier.weight(1f)) {
                            TextButton({ choose(month) },contentPadding=PaddingValues(0.dp)) { Text("${month.monthValue} 月") }
                        }
                        if (group.size < 4) Spacer(Modifier.weight((4-group.size).toFloat()))
                    }
                }
            }
        }
    },confirmButton={ TextButton(close) { Text("取消") } })
}
