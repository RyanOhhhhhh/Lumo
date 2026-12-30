package cn.liuguang.nativeapp

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.LocalDate

internal data class StorageUsage(val count: Int, val thumbnails: Long, val drafts: Long, val queued: Long, val clips: Long = 0)

@Composable
internal fun ToolPage(title: String, back: () -> Unit, busy: Boolean, content: @Composable ColumnScope.() -> Unit) {
    BackHandler { if (!busy) back() }
    Column(Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 580.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(back, enabled = !busy) { Text("‹  返回我的") }
            Text(title, style = MaterialTheme.typography.headlineSmall)
            content()
        }
    }
}

@Composable
internal fun ToolCard(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun DataPage(reader: JournalReader, offline: Boolean, expired: () -> Unit, back: () -> Unit, entries: List<Entry> = emptyList()) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var usage by remember(reader) { mutableStateOf<StorageUsage?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var confirmClips by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var budget by remember(reader) { mutableIntStateOf(reader.motion.budgetMb) }
    val lastSync by produceState<String?>(null, reader) { value = reader.motion.lastSync() }
    var status by remember { mutableStateOf("") }
    fun read(clear: Boolean) {
        busy = true
        scope.launch {
            try {
                if (clear) reader.clearThumbnails()
                usage = reader.storage()
                status = if (clear) "已清除缩略图，联网浏览时会重新加载。" else ""
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = "暂时无法访问本机缓存，请重试。" }
            finally { busy = false }
        }
    }
    LaunchedEffect(reader) { read(false) }
    fun export(format: String, uri: Uri?) {
        if (uri == null) return
        busy = true
        status = "正在导出，请稍候…"
        scope.launch {
            try {
                reader.exportRecords(format, uri)
                status = "已导出到所选位置，请妥善保管。"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e.needsLogin()) expired()
                else status = "导出失败，所选文件可能不完整。请检查网络和存储空间后重新导出。"
            } finally { busy = false }
        }
    }
    val json = rememberLauncherForActivityResult(CreateDocument("application/json")) { export("json", it) }
    val md = rememberLauncherForActivityResult(CreateDocument("text/markdown")) { export("md", it) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("清除本账号的缩略图？") },
        text = { Text("重新联网加载前，离线时将看不到这些缩略图。记录、原图、照片顺序、草稿和待同步文件都会保留。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({ confirm = false; read(true) }) { Text("确认清除") } })
    if (choosing) AlertDialog(onDismissRequest = { choosing = false },
        title = { Text("实况缓存上限") },
        text = {
            Column {
                Text("调低后立即清理较久未播放的片段。关闭将清空缓存，仅支持联网播放。原图、草稿和待发文件不受影响。")
                for (mb in MotionLibrary.budgets) {
                    TextButton(onClick = {
                        choosing = false
                        busy = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { reader.motion.changeBudget(mb) }
                                usage = reader.storage()
                                status = if (mb == 0) "已关闭实况缓存" else "实况缓存上限已调整为 $mb MB"
                            } catch (e: CancellationException) { throw e }
                            catch (_: Exception) { status = "缓存调整未完成，请重新统计后重试" }
                            finally { budget = reader.motion.budgetMb; busy = false }
                        }
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (mb == 0) "关闭并清空" else "$mb MB") + if (mb == budget) " · 当前" else "")
                    }
                }
            }
        },
        confirmButton = { TextButton({ choosing = false }) { Text("取消") } })
    if (confirmClips) AlertDialog(onDismissRequest = { confirmClips = false },
        title = { Text("清除实况缓存？") },
        text = { Text("只清除当前账号已播放的本机片段。联网后可重新播放，服务器原图和草稿不受影响。") },
        dismissButton = { TextButton({ confirmClips = false }) { Text("取消") } },
        confirmButton = { TextButton({
            confirmClips = false
            busy = true
            scope.launch {
                try {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { reader.motion.clear() }
                    usage = reader.storage()
                    status = "已清除实况缓存"
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { status = "清除失败，请重试" }
                finally { busy = false }
            }
        }) { Text("清除片段") } })
    ToolPage("存储与导出", back, busy) {
        ToolCard { StorySyncSettings(reader,offline,entries) }
        ToolCard {
            Text("本机 · 当前账号", style = MaterialTheme.typography.titleMedium)
            lastSync?.let { Text("上次完整同步  $it",style = MaterialTheme.typography.bodySmall) }
            usage?.let { data ->
                for ((label, size) in listOf("缩略图 · ${data.count} 张" to data.thumbnails,
                    (if (budget == 0) "实况缓存 · 已关闭" else "实况缓存 · 上限 $budget MB") to data.clips,
                    "草稿文件" to data.drafts, "待同步文件" to data.queued)) {
                    Row {
                        Text(label, Modifier.weight(1f))
                        Text(Formatter.formatFileSize(context, size), color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Row {
                OutlinedButton({ confirm = true }, enabled = !busy && (usage?.count ?: 0) > 0) { Text("清除缩略图") }
                TextButton({ read(false) }, enabled = !busy) { Text("重新统计") }
            }
            OutlinedButton({ choosing = true }, enabled = !busy) { Text("调整实况缓存上限") }
            if ((usage?.clips ?: 0L) > 0L) OutlinedButton({ confirmClips = true }, enabled = !busy) { Text("清除实况缓存") }
            Text("仅统计以上内容，不含数据库空闲空间和已存入相册的照片。", style = MaterialTheme.typography.bodySmall)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (status.isNotEmpty()) Text(status, color = MaterialTheme.colorScheme.primary)
        MotionScanCard(reader, offline)
        ToolCard {
            Text("个人记录导出", style = MaterialTheme.typography.titleMedium)
            Text("包括已同步的隐藏记录和地点，不含回收站或本机待发记录。照片仅提供一小时有效的链接，文件请保存在可信位置。")
            if (offline) Text("重新联网后可导出")
            for ((format, label) in listOf("md" to "Markdown · 适合阅读", "json" to "JSON · 适合数据迁移")) {
                FilledTonalButton({
                    try {
                        val filename = "留光-${LocalDate.now()}.$format"
                        if (format == "md") md.launch(filename) else json.launch(filename)
                    } catch (_: android.content.ActivityNotFoundException) { status = "系统未提供文件选择器" }
                }, Modifier.fillMaxWidth(), enabled = !busy && !offline) { Text(label) }
            }
        }
    }
}
