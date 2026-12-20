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
internal fun EditPage(entry: Entry, reader: JournalReader, expired: () -> Unit, close: () -> Unit, offline: Boolean = false,
                      saved: (RemoteEntry?) -> Unit) {
    val id = entry.story.id
    val pending = remember(id) { reader.edits.read(id) }
    val base = remember(entry) { entry.localStamp() }
    val conflict = pending != null && pending.base != base
    var text by remember { mutableStateOf(pending?.text ?: entry.story.content) }
    var place by remember { mutableStateOf(pending?.place ?: entry.story.place.orEmpty()) }
    var mood by remember { mutableStateOf(if (pending != null) pending.mood else entry.story.mood) }
    var time by remember { mutableStateOf(pending?.time ?: entry.localTime) }
    var discardLocal by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val patch = entry.changes(text, place, time, mood)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun leave() {
        if (!busy) {
            if (patch.length() > 0 && pending != LocalEdit(pending?.base ?: base,text,place,time,mood)) confirm = true else close()
        }
    }
    BackHandler { leave() }
    if (discardLocal) AlertDialog(onDismissRequest={ discardLocal=false },
        title={ Text("丢弃本机修改？") }, text={ Text("这条记录在服务器上的内容不会改变。") },
        dismissButton={ TextButton({ discardLocal=false }) { Text("取消") } },
        confirmButton={ TextButton({
            discardLocal=false
            scope.launch {
                try { reader.edits.save(id,null); close() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error="未能清除本机修改" }
            }
        }) { Text("确认丢弃") } })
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
                    try {
                        if (offline) {
                            reader.edits.save(id,LocalEdit(base,text,place,time,mood))
                            close()
                        } else {
                            val result = reader.edit(entry,patch)
                            if (pending != null) reader.edits.save(id,null)
                            saved(result)
                        }
                    }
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
            }, enabled = !busy && !conflict && patch.length() > 0 && (text.isNotBlank() || entry.photos.isNotEmpty())) {
                Text(if (busy) "保存中" else if (offline) "保存到本机" else "保存修改")
            }
        }
        if (offline) Text("仅保存在本机。联网后打开「继续修改」，核对并点「保存修改」提交。")
        if (conflict) {
            Text("原记录已经变化，已阻止覆盖。请先复制需要保留的本机修改，再丢弃并重新编辑。",color=MaterialTheme.colorScheme.error)
            androidx.compose.foundation.text.selection.SelectionContainer { Text("当前正文 · ${entry.story.content}") }
        }
        if (pending != null) TextButton({ discardLocal=true },enabled=!busy) { Text("丢弃本机修改") }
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
