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
    var pending by remember(id) { mutableStateOf(reader.edits.read(id)) }
    val draft = pending
    val base = remember(entry) { entry.localStamp() }
    var reviewed by remember(base) { mutableStateOf(false) }
    val conflict = !reviewed && draft != null && draft.base != base
    var text by remember { mutableStateOf(pending?.text ?: entry.story.content) }
    var place by remember { mutableStateOf(pending?.place ?: entry.story.place.orEmpty()) }
    var mood by remember { mutableStateOf(if (draft != null) draft.mood else entry.story.mood) }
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
                        val copy = LocalEdit(base,text,place,time,mood)
                        reader.edits.save(id,copy)
                        pending = copy
                        if (offline) {
                            close()
                        } else {
                            val result = reader.edit(entry,patch)
                            reader.edits.save(id,null)
                            saved(result)
                        }
                    }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        when {
                            e.needsLogin() -> expired()
                            e is ApiFailure && e.status == 404 -> saved(null)
                            e is EditConflict -> error = "线上记录有变化，修改已暂存。返回详情刷新后点「继续修改」核对。"
                            pending == LocalEdit(base,text,place,time,mood) -> error = "提交未确认，本机已保留修改，请联网后核对。"
                            else -> error = "本机保存失败，请检查存储空间后重试"
                        }
                    } finally { busy = false }
                }
            }, enabled = !busy && !conflict && patch.length() > 0 && (text.isNotBlank() || entry.photos.isNotEmpty())) {
                Text(if (busy) "保存中" else if (offline) "保存到本机" else "保存修改")
            }
        }
        if (offline) Text("仅保存在本机。联网后打开「继续修改」，核对并点「保存修改」提交。")
        if (pending != null) TextButton({ discardLocal=true },enabled=!busy) { Text("丢弃本机修改") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (conflict && draft != null) {
            val latest = LocalEdit(base,entry.story.content,entry.story.place.orEmpty(),entry.localTime,entry.story.mood)
            val fields = draft.differences(latest)
            val choices = remember(base) { androidx.compose.runtime.mutableStateMapOf<EditField,Boolean>() }
            Text("原记录有变化。逐项选择要保留的内容，应用后仍需保存。照片和坐标沿用当前记录。")
            if (fields.isEmpty()) Text("可编辑内容已一致，可丢弃本机副本。")
            for (field in fields) {
                Text(field.label, style = MaterialTheme.typography.titleMedium)
                for (local in listOf(true,false)) {
                    val source = if (local) "本机" else "当前记录"
                    val value = if (local) draft else latest
                    ToolCard {
                        androidx.compose.foundation.text.selection.SelectionContainer { Text(value.display(field)) }
                        androidx.compose.material3.FilterChip(choices[field] == local,
                            { choices[field] = local }, { Text(if (choices[field] == local) "已选 · $source" else "保留$source") })
                    }
                }
            }
            Button({
                val merged = draft.resolve(latest,choices)
                text = merged.text
                place = merged.place
                time = merged.time
                mood = merged.mood
                reviewed = true
            }, enabled = choices.size == fields.size) { Text("应用选择并继续编辑") }
            return@Column
        }
        if (reviewed && patch.length() == 0) Text("内容与当前记录一致，无需提交。可丢弃本机修改。")
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("正文") }, minLines = 5,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = LocalDisplay.current.family, fontWeight = LocalDisplay.current.weight,
                        lineHeight = LocalDisplay.current.leading(25)))
        WritingTools(text, !busy) { text = it }
        OutlinedTextField(place, { place = it }, Modifier.fillMaxWidth(), enabled = !busy,
            label = { Text("地点名称（保留坐标）") }, singleLine = true)
        TextButton({ chooseDate(context, time) { time = it } }, enabled = !busy) {
            Text(time.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日   HH:mm")) + " · 原时区")
        }
        TextButton({ picking = true }, enabled = !busy) { Text(mood?.moodLabel() ?: "选心情") }
    }
}
