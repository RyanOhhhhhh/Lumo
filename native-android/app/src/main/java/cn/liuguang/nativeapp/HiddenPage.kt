package cn.liuguang.nativeapp

import android.util.JsonReader
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal data class HiddenEntry(val id: Long, val time: LocalDateTime, val excerpt: String, val photos: Int)

// The account export is streamed. Skip signed photo URLs and keep only hidden previews.
internal fun readHidden(input: JsonReader, active: () -> Unit): List<HiddenEntry> {
    val rows = mutableListOf<HiddenEntry>()
    var found = false
    input.beginObject()
    while (input.hasNext()) {
        if (input.nextName() != "entries") {
            input.skipValue()
            continue
        }
        found = true
        input.beginArray()
        while (input.hasNext()) {
            active()
            var id = 0L
            var hidden = false
            var time = ""
            var offset = 0
            var content = ""
            var photos = 0
            input.beginObject()
            while (input.hasNext()) {
                when (input.nextName()) {
                    "id" -> id = input.nextLong()
                    "hidden" -> hidden = input.nextBoolean()
                    "happened_at" -> time = input.nextString()
                    "happened_tz_offset" -> offset = input.nextInt()
                    "content" -> content = input.nextString().trim().take(180)
                    "media" -> {
                        input.beginArray()
                        while (input.hasNext()) { input.skipValue(); photos++ }
                        input.endArray()
                    }
                    else -> input.skipValue()
                }
            }
            input.endObject()
            if (hidden) {
                require(id > 0)
                val utc = LocalDateTime.parse(time.removeSuffix("Z"), DateTimeFormatter.ISO_DATE_TIME)
                val local = utc.atOffset(ZoneOffset.UTC).withOffsetSameInstant(ZoneOffset.ofTotalSeconds(offset*60))
                rows.add(HiddenEntry(id, local.toLocalDateTime(), content, photos))
            }
        }
        input.endArray()
    }
    input.endObject()
    check(found)
    return rows.sortedByDescending { it.time }
}

@Composable
internal fun HideAction(entry: Entry, reader: JournalReader, expired: () -> Unit,
                        missing: () -> Unit, hidden: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    TextButton({ failed = false; confirm = true }) { Text("隐藏") }
    if (confirm) AlertDialog(onDismissRequest = { if (!busy) confirm = false },
        title = { Text("隐藏这条记录？") },
        text = { Text(if (failed) "隐藏结果未确认，请刷新或到「我的 → 已隐藏」核对。"
            else "记录和照片将从时间轴、搜索、照片墙和地图移除。已有总结不会自动改写。以后可以在「我的 → 已隐藏」恢复。") },
        confirmButton = {
            TextButton({
                busy = true
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        reader.hide(entry)
                        hidden()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        when {
                            e.needsLogin() -> expired()
                            e is ApiFailure && e.status == 404 -> missing()
                            else -> failed = true
                        }
                    } finally { busy = false }
                }
            }, enabled = !busy) { Text(if (busy) "处理中" else "确认隐藏") }
        }, dismissButton = { TextButton({ confirm = false }, enabled = !busy) { Text("取消") } })
}

@Composable
internal fun HiddenPage(reader: JournalReader, expired: () -> Unit, back: () -> Unit, restored: (Entry) -> Unit) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<HiddenEntry>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by remember { mutableStateOf<HiddenEntry?>(null) }
    var busy by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(reader, revision) {
        rows = null
        message = null
        try { rows = reader.hidden() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (e.needsLogin()) expired() else message = "暂时无法读取隐藏记录，请刷新重试"
        }
    }
    BackHandler { if (!busy) back() }
    confirming?.let { row ->
        AlertDialog(onDismissRequest = { if (!busy) confirming = null },
            title = { Text("恢复这条记录？") },
            text = { Text("恢复后，记录和照片会按原日期重新显示，并参与后续总结。") },
            confirmButton = {
                TextButton({
                    busy = true
                    scope.launch(Dispatchers.Main.immediate) {
                        try {
                            val result = reader.restoreHidden(row.id)
                            rows = rows.orEmpty().filterNot { it.id == row.id }
                            message = "已恢复到 ${row.time.toLocalDate()} 的时间轴"
                            restored(result)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            if (e.needsLogin()) expired()
                            else message = "恢复结果未确认，请刷新核对"
                        } finally { busy = false; confirming = null }
                    }
                }, enabled = !busy) { Text(if (busy) "恢复中" else "确认恢复") }
            }, dismissButton = { TextButton({ confirming = null }, enabled = !busy) { Text("取消") } })
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(back, enabled = !busy) { Text("‹  返回我的") }
            TextButton({ revision++ }, enabled = !busy && (rows != null || message != null)) { Text("刷新") }
        }
        Text("已隐藏", fontSize = 25.sp, fontWeight = FontWeight.Bold)
        Text("这里只显示隐藏记录。已删除的记录需由管理员恢复。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (rows == null && message == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (rows?.isEmpty() == true) Text("没有隐藏记录", Modifier.padding(vertical = 24.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(rows.orEmpty(), key = { it.id }) { row ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.time.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日  HH:mm")), fontWeight = FontWeight.Bold)
                        if (row.excerpt.isNotBlank()) Text(row.excerpt, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("${row.photos} 张照片")
                            TextButton({ confirming = row }) { Text("恢复") }
                        }
                    }
                }
            }
        }
    }
}
