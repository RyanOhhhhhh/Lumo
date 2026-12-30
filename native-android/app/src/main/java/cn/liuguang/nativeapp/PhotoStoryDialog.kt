package cn.liuguang.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

private data class LineEditor(val previous: StoryLine?, val description: Boolean)

@Composable
internal fun PhotoStoryButton(reader: JournalReader, photo: Photo, inline: Boolean = false,
                              pause: () -> Unit = {}) = key(reader,photo.storyId,photo.id) {
    var show by remember { mutableStateOf(false) }
    var story by remember { mutableStateOf<PhotoStory?>(null) }
    var id by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    if (inline || show) LaunchedEffect(retry,reader.stories.refreshed) {
        error = null
        try {
            val thumb = reader.thumbnail(photo.id)
            if (thumb == null) error = "请先联网载入这张照片的缩略图，再打开故事。"
            else {
                val key = withContext(Dispatchers.Default) { storyKey(photo,thumb) }
                id = key
                story = reader.stories.load(key)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "读取失败，请重试。已有文字不会被覆盖。" }
    }
    if (inline) {
        val saved = story
        saved?.caption?.let { Text(it.text) }
        saved?.notes?.firstOrNull()?.let { Text("${it.date} · ${it.text}",maxLines=3) }
    }
    TextButton({ pause(); show=true }) {
        Text(if (inline) "照片故事 · ${story?.notes?.size ?: 0} 条补记" else "故事",
            color=if (inline) MaterialTheme.colorScheme.primary else Color.White)
    }
    if (show) {
        val current = story
        val ref = id
        if (current == null || ref == null || error != null) AlertDialog(onDismissRequest={show=false},
            title={ Text("照片故事") },text={ Text(error ?: "读取中…") },
            confirmButton={ if (error != null) TextButton({ retry++ }) { Text("重试") } },
            dismissButton={ TextButton({ show=false }) { Text("关闭") } })
        else StoryDialog(current,photo.id,reader.stories,ref,{ next ->
            reader.stories.save(ref,current,next)
            story = next
        }) { show=false }
    }
}

@Composable
private fun StoryDialog(story: PhotoStory, photoId: Long, store: PhotoStories, ref: String, save: suspend (PhotoStory) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var editor by remember { mutableStateOf<LineEditor?>(null) }
    var deleting by remember { mutableStateOf<StoryLine?>(null) }
    var message by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun commit(next: PhotoStory) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                save(next)
                message=""
                deleting=null
                editor=null
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message="保存失败，请检查手机存储空间或重新打开。" }
            finally { busy=false }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            busy=true
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(context.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use {
                        it.write(story.export())
                    }
                }
                message="已导出文字"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message="导出失败，请重新选择位置" }
            finally { busy=false }
        }
    }
    val edit = editor
    if (edit != null) {
        var value by remember(edit) { mutableStateOf(edit.previous?.text.orEmpty()) }
        fun cancel() { if (!busy) { editor=null; message="" } }
        AlertDialog(onDismissRequest=::cancel,title={ Text(if (edit.description) "照片描述" else "照片补记") },
            text={ OutlinedTextField(value,{ if (it.length<=3000) value=it },minLines=3,maxLines=8,
                enabled=!busy,label={ Text("写下此刻的感想") },supportingText={ Text(message.ifEmpty { "${value.length} / 3000 · " + if (store.enabled) "保存后待同步" else "仅存本机" }) }) },
            confirmButton={ TextButton({
                val changed = if (edit.description) story.caption != edit.previous
                    else edit.previous != null && edit.previous !in story.notes
                // An incoming edit while typing must not replace either author's wording.
                commit(if (changed) story.replace(null,value,false)
                    else story.replace(edit.previous,value,edit.description))
            },
                enabled=!busy && value.isNotBlank()) { Text("保存文字") } },
            dismissButton={ TextButton(::cancel,enabled=!busy) { Text("取消") } })
        return
    }
    val line = deleting
    if (line != null) {
        AlertDialog(onDismissRequest={ if (!busy) deleting=null },title={ Text("删除这段文字？") },
            text={ Text(message.ifEmpty { if (store.enabled) "删除会同步到其他设备，照片和记录保留。" else "先在本机删除，开启同步后会提交修改。照片和记录保留。" }) },
            confirmButton={ TextButton({
                if (line != story.caption && line !in story.notes) message="文字已变化，请取消并重新确认"
                else commit(story.remove(line))
            },enabled=!busy) { Text("确认删除") } },
            dismissButton={ TextButton({ deleting=null; message="" },enabled=!busy) { Text("取消") } })
        return
    }
    AlertDialog(onDismissRequest={ if (!busy) close() },title={ Text("照片故事") },text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item {
                Text(if (store.enabled) store.status.ifBlank { "联网后同步" }
                    else "仅存本机。可在「我的 → 存储与导出」开启照片故事同步。",style=MaterialTheme.typography.bodySmall)
                if (store.enabled) store.conflicts[ref]?.let { other ->
                    StoryConflict(store,ref,story,other)
                }
                if (message.isNotEmpty()) Text(message,color=MaterialTheme.colorScheme.primary)
                Row {
                    if (story.caption == null) TextButton({ message=""; editor=LineEditor(null,true) },enabled=!busy) { Text("写描述") }
                    TextButton({ message=""; editor=LineEditor(null,false) },enabled=!busy) { Text("添补记") }
                }
            }
            items(listOfNotNull(story.caption)+story.notes,key={ it.id }) { entry ->
                val caption = entry == story.caption
                HorizontalDivider()
                Text("${if (caption) "描述" else "补记"} · ${entry.date}",color=MaterialTheme.colorScheme.primary)
                Text(entry.text)
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End) {
                    TextButton({ message=""; editor=LineEditor(entry,caption) },enabled=!busy) { Text("修改") }
                    TextButton({ message=""; deleting=entry },enabled=!busy) { Text("删除") }
                }
            }
        }
    },confirmButton={ TextButton(close,enabled=!busy) { Text("完成") } },
        dismissButton={ if (!story.empty) TextButton({ export.launch("留光-照片故事-$photoId.txt") },enabled=!busy) { Text("导出纯文本") } })
}


@Composable
internal fun StorySyncSettings(reader: JournalReader, offline: Boolean, entries: List<Entry>) {
    val store = reader.stories
    var confirm by remember { mutableStateOf(false) }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Text("照片故事同步",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
        Switch(store.enabled,{ if (it) confirm=true else store.enable(false) })
    }
    if (confirm) AlertDialog(onDismissRequest={ confirm=false },title={ Text("同步这个账号的照片故事？") },
        text={ Text("本机已有和今后写下的可见照片描述、补记都会同步到留光服务器，随数据库备份。其他开启同步的设备可读取。关闭后服务器副本仍会保留。") },
        confirmButton={ TextButton({ store.enable(true); confirm=false }) { Text("开启同步") } },
        dismissButton={ TextButton({ confirm=false }) { Text("取消") } })
    if (store.enabled) {
        Text(if (offline) "离线 · 联网后刷新同步" else store.status.ifBlank { "等待同步" })
        if (store.conflicts.isNotEmpty()) {
            val visible = remember(entries) { entries.flatMap { entry ->
                entry.photos.mapIndexed { index,p -> p.albumKey to (p to "${entry.localTime.toLocalDate()} · 第 ${index+1} 张") }
            }.toMap() }
            for ((ref,other) in store.conflicts) {
                val item = visible[ref.substringBeforeLast('-')] ?: continue
                key(ref) {
                    val copy by produceState<PhotoStory?>(null,ref,store.revision,store.refreshed) {
                        try {
                            val thumb = reader.thumbnail(item.first.id) ?: return@produceState
                            if (storyKey(item.first,thumb) == ref) value = store.load(ref)
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { value=null }
                    }
                    copy?.let { mine ->
                        Text(item.second)
                        StoryConflict(store,ref,mine,other)
                    }
                }
            }
        }
        TextButton(store::retry,enabled=!offline) { Text("立即同步故事") }
        Text("关闭只暂停本机同步，已上传的故事仍随服务器备份。",style=MaterialTheme.typography.bodySmall)
    } else Text("默认仅保存在本机。开启后可跨设备查看，换机时在新手机上也要开启。")
}

@Composable
private fun StoryConflict(store: PhotoStories,key: String,mine: PhotoStory,other: StoryCopy) {
    var compare by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun choose(next: PhotoStory) {
        if (busy) return
        busy=true
        scope.launch {
            try { store.resolve(key,mine,other,next); compare=false }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed=true }
            finally { busy=false }
        }
    }
    FilledTonalButton({ compare=true }) { Text("比较两个版本") }
    if (compare) AlertDialog(onDismissRequest={ if (!busy) compare=false },title={ Text("选择要同步的文字") },
        text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("本机",color=MaterialTheme.colorScheme.primary)
                Text(if (mine.empty) "已清空" else mine.export())
                Text("服务器",color=MaterialTheme.colorScheme.primary)
                Text(if (other.story.empty) "已清空" else other.story.export())
                Text("合并会保留两边的文字，不同的另一份描述会转为补记。单选一个版本会替换另一份。")
                if (failed) Text("保存失败，请重新打开。")
                Button({ choose(combineStories(mine,other.story)) },enabled=!busy) { Text("合并保留") }
                TextButton({ choose(mine) },enabled=!busy) { Text("只保留本机") }
                TextButton({ choose(other.story) },enabled=!busy) { Text("只保留服务器") }
            }
        },confirmButton={ TextButton({ compare=false },enabled=!busy) { Text("稍后处理") } })
}
