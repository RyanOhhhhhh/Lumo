package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

internal class EditConflict : Exception()

internal fun Entry.changes(text: String, place: String, time: LocalDateTime, mood: String?) = JSONObject().apply {
    if (text.trim() != story.content.trim()) put("content", text.trim())
    if (place.trim() != story.place.orEmpty().trim()) put("place_name", place.trim())
    if (mood.orEmpty() != story.mood.orEmpty()) put("mood", mood.orEmpty())
    if (time != localTime) {
        put("happened_at", time.toString())
        put("tz_offset_minutes", story.offset)
    }
}

@Composable
internal fun EditPage(entry: Entry, reader: JournalReader, expired: () -> Unit, close: () -> Unit,
                      saved: (RemoteEntry?) -> Unit) {
    var text by remember { mutableStateOf(entry.story.content) }
    var place by remember { mutableStateOf(entry.story.place.orEmpty()) }
    var mood by remember { mutableStateOf(entry.story.mood) }
    var time by remember { mutableStateOf(entry.localTime) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val patch = entry.changes(text, place, time, mood)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun leave() {
        if (!busy) {
            if (patch.length() > 0) confirm = true else close()
        }
    }
    BackHandler { leave() }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("放弃这次修改？") },
        confirmButton = { TextButton(close) { Text("放弃修改") } },
        dismissButton = { TextButton({ confirm = false }) { Text("继续编辑") } })
    if (picking) MoodPicker(mood, { picking = false }) { mood = it; picking = false }
    Column(Modifier.safeDrawingPadding().imePadding().fillMaxSize().padding(18.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton({ leave() }, enabled = !busy) { Text("取消") }
            Button({
                busy = true
                error = null
                scope.launch {
                    try { saved(reader.edit(entry, patch)) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        when {
                            e.needsLogin() -> expired()
                            e is ApiFailure && e.status == 404 -> saved(null)
                            e is EditConflict -> error = "这条记录已有变化，请复制修改内容，返回并重新打开记录。"
                            else -> error = "保存未确认，请检查网络后重试"
                        }
                    } finally { busy = false }
                }
            }, enabled = !busy && patch.length() > 0 && (text.isNotBlank() || entry.photos.isNotEmpty())) {
                Text(if (busy) "保存中" else "保存修改")
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("正文") }, minLines = 5)
        OutlinedTextField(place, { place = it }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("地点名称（保留坐标）") }, singleLine = true)
        TextButton({ chooseDate(context, time) { time = it } }, enabled = !busy) {
            Text(time.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日   HH:mm")) + " · 原时区")
        }
        TextButton({ picking = true }, enabled = !busy) { Text(mood?.moodLabel() ?: "选心情") }
    }
}
