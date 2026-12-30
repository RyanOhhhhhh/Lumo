package cn.liuguang.nativeapp

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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
    if (inline || show) LaunchedEffect(retry) {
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
        else StoryDialog(current,photo.id,{ next ->
            reader.stories.save(ref,current,next)
            story = next
        }) { show=false }
    }
}

@Composable
private fun StoryDialog(story: PhotoStory, photoId: Long, save: suspend (PhotoStory) -> Unit, close: () -> Unit) {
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
                enabled=!busy,label={ Text("写下此刻的感想") },supportingText={ Text(message.ifEmpty { "${value.length} / 3000 · 仅存本机" }) }) },
            confirmButton={ TextButton({ commit(story.replace(edit.previous,value,edit.description)) },
                enabled=!busy && value.isNotBlank()) { Text("保存文字") } },
            dismissButton={ TextButton(::cancel,enabled=!busy) { Text("取消") } })
        return
    }
    val line = deleting
    if (line != null) {
        AlertDialog(onDismissRequest={ if (!busy) deleting=null },title={ Text("删除这段文字？") },
            text={ Text(message.ifEmpty { "只删除本机的这段文字，照片和记录都会保留。" }) },
            confirmButton={ TextButton({ commit(story.remove(line)) },enabled=!busy) { Text("确认删除") } },
            dismissButton={ TextButton({ deleting=null; message="" },enabled=!busy) { Text("取消") } })
        return
    }
    AlertDialog(onDismissRequest={ if (!busy) close() },title={ Text("照片故事") },text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item {
                Text("仅保存在本机当前账号，不随服务器备份。卸载或清除应用数据会丢失，请及时导出文字。",style=MaterialTheme.typography.bodySmall)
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
