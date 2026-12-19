package cn.liuguang.nativeapp

import android.content.Context
import android.net.ConnectivityManager
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import okhttp3.Request
import java.io.IOException

// Our paired files retain the original JPEG and append a complete MP4.
// A non-JPEG ending is only a candidate, never sufficient evidence for a badge.
internal fun LumoApi.mayHaveClip(id: Long, link: Links): Boolean {
    val url = mediaUrl(id,"original",link.original)
    val request = Request.Builder().url(url).header("Range","bytes=-2")
        .header("Accept-Encoding","identity").build()
    client.newCall(request).execute().use { response ->
        if (response.code != 206) throw IOException("Partial content unavailable")
        val body = response.body ?: throw IOException("Missing body")
        val range = response.header("Content-Range").orEmpty()
        val parts = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)").matchEntire(range)?.groupValues
            ?: throw IOException("Invalid range")
        val total = parts[3].toLong()
        if (total !in 2L..(32L*1024*1024) || parts[1].toLong() != total-2 ||
            parts[2].toLong() != total-1 || body.contentLength() != 2L) throw IOException("Incomplete range")
        val mime = body.contentType() ?: throw IOException("Missing image type")
        if (mime.type != "image") throw IOException("Unexpected content")
        val end = body.bytes()
        return mime.subtype == "jpeg" && !(end[0] == (-1).toByte() && end[1] == (-39).toByte())
    }
}

internal fun Context.unmetered(): Boolean = runCatching {
    val manager = getSystemService(ConnectivityManager::class.java)
    manager.activeNetwork != null && !manager.isActiveNetworkMetered
}.getOrDefault(false)

internal data class ScanProgress(val checked: Int, val total: Int, val found: Int, val failed: Int)

@Composable
internal fun MotionScanCard(reader: JournalReader, offline: Boolean) {
    val scope = rememberCoroutineScope()
    var task by remember(reader) { mutableStateOf<Job?>(null) }
    var progress by remember(reader) { mutableStateOf<ScanProgress?>(null) }
    var notice by remember(reader) { mutableStateOf("") }
    var automatic by remember(reader) { mutableStateOf(reader.motion.auto) }
    ToolCard {
        Text("实况识别",style=MaterialTheme.typography.titleMedium)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("打开详情时自动识别",Modifier.weight(1f))
            Switch(automatic,{ automatic=it; reader.motion.auto=it })
        }
        Text("仅在非计费网络下检查。先读取文件末尾，疑似实况才下载原图核实。批量检查会跳过已识别的照片，离开此页暂停。",
            style=MaterialTheme.typography.bodySmall)
        progress?.let {
            if (it.total > 0) LinearProgressIndicator(progress={ it.checked.toFloat()/it.total },modifier=Modifier.fillMaxWidth())
            Text("已检查 ${it.checked} / ${it.total} · 实况 ${it.found} · 未完成 ${it.failed}")
        }
        if (notice.isNotBlank()) Text(notice)
        if (task != null) {
            OutlinedButton({ task?.cancel() }) { Text("暂停检查") }
        } else OutlinedButton({
            task = scope.launch(start = CoroutineStart.LAZY) {
                notice = "正在准备照片清单…"
                progress = null
                try {
                    reader.scanMotion { progress = it; notice = "" }
                    val result = progress
                    notice = when {
                        result == null || result.total == 0 -> "没有待检查的照片"
                        result.failed > 0 -> "部分照片未完成，可稍后继续检查"
                        else -> "检查完成"
                    }
                } catch (e: CancellationException) {
                    notice = "已暂停，检查结果已保留"
                    throw e
                } catch (_: Exception) { notice = "检查暂停，请连接非计费网络并刷新时光后重试" }
                finally { task = null }
            }
            task?.start()
        },enabled=!offline) { Text(if(offline) "联网后可检查" else "检查历史照片") }
    }
}
