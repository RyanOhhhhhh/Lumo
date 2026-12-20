package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

@Composable
internal fun QueueBanner(rows: List<Pending>, open: () -> Unit) {
    if (rows.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val issues = rows.count { it.phase == Phase.FAILED || it.phase == Phase.SIGN_IN }
    val active = rows.firstOrNull { it.phase == Phase.SENDING }
    val caption = when {
        issues > 0 -> "$issues 条需要处理"
        active != null -> "正在同步"
        rows.any { it.phase == Phase.RETRY } -> "将自动重试"
        else -> "等待联网"
    }
    Surface(onClick = open, color = colors.secondaryContainer, shape = RoundedCornerShape(15.dp),
        modifier = Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(16.dp, 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("待同步 ${rows.size} 条", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Text("$caption  ›", fontSize = 13.sp)
        }
    }
}

@Composable
internal fun QueuePage(outbox: Outbox, rows: List<Pending>, back: () -> Unit, reconnect: () -> Unit) {
    BackHandler { back() }
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    var discard by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    fun perform(action: suspend () -> Unit) {
        scope.launch { error = runCatching { action() }.isFailure }
    }
    discard?.let { key ->
        AlertDialog(onDismissRequest = { discard = null }, title = { Text("移除本机待发记录？") },
            text = { Text("未上传的文字和照片副本将从本机移除，已上传的部分仍留在服务器上。") },
            dismissButton = { TextButton({ discard = null }) { Text("取消") } },
            confirmButton = {
                TextButton({ discard = null; perform { outbox.discard(key) } }) {
                    Text("移除", color = colors.error)
                }
            })
    }
    Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(10.dp, 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("‹  返回时光") }
            Text("同步队列", Modifier.padding(start = 12.dp), fontSize = 21.sp, fontWeight = FontWeight.Bold)
        }
        val interrupted = rows.count { it.phase == Phase.RETRY }
        if (interrupted > 0) TextButton({ perform { outbox.retryInterrupted() } }) {
            Text("重试中断的上传 · $interrupted 条")
        }
        if (error) Text("操作未能完成，请稍后再试", color = colors.error)
        if (rows.isEmpty()) {
            Lake(Modifier.widthIn(max = 520.dp).fillMaxWidth().aspectRatio(400f / 184))
            Text("没有待同步的记录", color = colors.onSurfaceVariant)
        }
        LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(rows, key = { it.id }) { row ->
                val draft = remember(row.payload) { row.draft() }
                val active = row.phase == Phase.SENDING
                Surface(shape = RoundedCornerShape(20.dp), color = colors.surface,
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(draft.time?.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日  HH:mm")) ?: "按首次发布时刻记录",
                            color = colors.onSurfaceVariant, fontSize = 13.sp)
                        if (draft.text.isNotBlank()) Text(draft.text, lineHeight = 24.sp)
                        if (draft.photos.isNotEmpty()) {
                            Text("已确认 ${draft.uploaded} / ${draft.photos.size} 张照片", color = colors.onSurfaceVariant)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(draft.photos, key = { it.key }) {
                                    AsyncImage(it.file(outbox.directory), "待发照片",
                                        Modifier.size(88.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                                }
                            }
                        }
                        val total = draft.photos.size + 1
                        val done = draft.uploaded + if (draft.entryId != null) 1 else 0
                        LinearProgressIndicator(progress = { done.toFloat() / total }, Modifier.fillMaxWidth())
                        val state = when (row.phase) {
                            Phase.WAITING -> "等待同步"
                            Phase.SENDING -> if (done == total) "正在核对记录" else "正在上传"
                            Phase.RETRY -> row.reason ?: "稍后自动重试"
                            Phase.SIGN_IN -> "需要联网验证原账号"
                            Phase.FAILED -> row.reason ?: "同步失败"
                        }
                        val photos = if (draft.photos.isEmpty()) "" else " · 照片 ${draft.uploaded}/${draft.photos.size}"
                        Text(state + photos, fontSize = 14.sp, color = if (row.phase == Phase.FAILED) colors.error else colors.primary)
                        if (!active) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton({ discard = row.id }) { Text("移除", color = colors.onSurfaceVariant) }
                            if (row.phase == Phase.SIGN_IN) TextButton(reconnect) { Text("重新验证") }
                            else TextButton({ perform { outbox.retry(row.id) } }) { Text("立即重试") }
                        }
                    }
                }
            }
        }
    }
}
