package cn.liuguang.nativeapp

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
private fun Preview(reader: JournalReader, photo: Photo, modifier: Modifier) {
    val bytes by produceState<ByteArray?>(null, reader, photo.id) { value = reader.thumbnail(photo.id) }
    Box(modifier.clip(RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
        if (bytes == null) Text("照片 #${photo.id}")
        else AsyncImage(bytes, "照片 #${photo.id}", reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
internal fun PhotoManager(entry: Entry, reader: JournalReader, outbox: Outbox, expired: () -> Unit,
                          close: () -> Unit, queued: () -> Unit, changed: (Entry) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(emptyList<Uri>()) }
    var target by remember { mutableStateOf<Photo?>(null) }
    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(20)) { selected = it.distinct() }
    val list = rememberLazyListState()
    fun runChange(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch(Dispatchers.Main.immediate) {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e.needsLogin()) expired()
                else error = when (e) {
                    is PhotoIssue -> e.reason
                    is EditConflict -> "其他设备已修改照片，请返回并重新打开这条记录"
                    else -> "操作结果未确认，请返回刷新核对"
                }
            } finally { busy = false }
        }
    }
    val photos = entry.photos
    fun move(from: Int, to: Int) = runChange {
        val ids = photos.map { it.id }.toMutableList()
        ids.add(to, ids.removeAt(from))
        changed(reader.reorder(entry, ids))
        if (to == 0) list.requestScrollToItem(0)
    }
    BackHandler { if (!busy) close() }
    if (selected.isNotEmpty()) AlertDialog(onDismissRequest = { selected = emptyList() },
        title = { Text("追加 ${selected.size} 张照片？") },
        text = { Text("照片会加入同步队列，联网后自动上传到这条记录。如果记录没有照片和位置，服务器可能从第一张照片补充地点。") },
        dismissButton = { TextButton({ selected = emptyList() }) { Text("取消") } },
        confirmButton = {
            TextButton({
                val batch = selected
                selected = emptyList()
                runChange {
                    outbox.append(entry, batch)
                    android.widget.Toast.makeText(context, "照片已加入同步队列", android.widget.Toast.LENGTH_SHORT).show()
                    queued()
                }
            }) { Text("确认追加") }
        })
    target?.let { photo ->
        AlertDialog(onDismissRequest = { target = null }, title = { Text("永久删除这张照片？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Preview(reader, photo, Modifier.fillMaxWidth().height(160.dp))
                    Text("将删除服务器中的原图和缩略图，不进入回收站，管理员也无法从回收站恢复。")
                }
            },
            dismissButton = { TextButton({ target = null }) { Text("取消") } },
            confirmButton = {
                TextButton({
                    target = null
                    runChange { changed(reader.removePhoto(entry, photo).entry) }
                }) { Text("永久删除", color = MaterialTheme.colorScheme.error) }
            })
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(close, enabled = !busy) { Text("‹  返回详情") }
            Button({
                try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                catch (_: Exception) { error = "无法打开相册" }
            }, enabled = !busy) { Text("追加照片") }
        }
        Text("管理照片 · ${photos.size} 张", style = MaterialTheme.typography.headlineSmall)
        Text("排序与封面自动保存在本机。追加和删除会同步到所有设备。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (photos.size == 1 && entry.story.content.isBlank()) Text("仅有一张照片，请先添加正文再删除。")
        LazyColumn(state = list, verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 18.dp)) {
            itemsIndexed(photos, key = { _, photo -> photo.id }) { index, photo ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Preview(reader, photo, Modifier.size(98.dp))
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text("第 ${index+1} 张 · ${photo.width} × ${photo.height}")
                                if (index == 0) Text("封面", color = MaterialTheme.colorScheme.primary)
                                else TextButton({ move(index,0) }, enabled = !busy) { Text("设为封面") }
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({ move(index,index-1) }, enabled = !busy && index > 0) { Text("上移") }
                            TextButton({ move(index,index+1) }, enabled = !busy && index < photos.lastIndex) { Text("下移") }
                            TextButton({ target = photo }, enabled = !busy && (photos.size > 1 || entry.story.content.isNotBlank())) {
                                Text("移除照片", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
}
