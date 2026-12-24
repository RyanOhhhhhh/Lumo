package cn.liuguang.nativeapp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.io.File

internal data class Poster(val file: File, val height: Int)

internal suspend fun renderSummary(context: Context, report: Summary): List<Poster> = withContext(Dispatchers.Default) {
    val body = report.text.lineSequence().joinToString("\n") { it.trimStart('#').trimStart().replace("**", "") }
    val ink = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff392d29.toInt(); textSize = 36f }
    val layout = StaticLayout.Builder.obtain(body,0,body.length,ink,816).setLineSpacing(15f,1f).build()
    val dir = context.cacheDir.resolve("shared-images").apply { mkdirs() }
    val result = mutableListOf<Poster>()
    var line = 0
    try {
        while (line < layout.lineCount) {
            ensureActive()
            val top = layout.getLineTop(line)
            var next = line + 1
            while (next < layout.lineCount && layout.getLineBottom(next) - top <= 4600) next++
            val bottom = layout.getLineBottom(next-1)
            val height = bottom - top + 400
            val bitmap = Bitmap.createBitmap(960,height,Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(0xfffff9f1.toInt())
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffac482b.toInt(); textSize = 32f }
                canvas.drawText("留 光   /   生活总结",72f,94f,paint)
                paint.color = 0xffffbf6a.toInt()
                canvas.drawCircle(826f,94f,48f,paint)
                paint.color = 0xffe78a59.toInt()
                canvas.drawRoundRect(750f,112f,902f,121f,5f,5f,paint)
                paint.color = 0xff392d29.toInt()
                paint.textSize = 52f
                paint.isFakeBoldText = true
                canvas.drawText(report.title,72f,209f,paint)
                canvas.save()
                canvas.clipRect(72,270,888,270+bottom-top)
                canvas.translate(72f,270f-top)
                layout.draw(canvas)
                canvas.restore()
                paint.isFakeBoldText = false
                paint.textSize = 28f
                paint.color = 0xff78675d.toInt()
                canvas.drawText("来自 ${report.count} 条记录",72f,height-57f,paint)
                if (line != 0 || next < layout.lineCount) canvas.drawText("第 ${result.size+1} 页",742f,height-57f,paint)
                val file = File.createTempFile("Lumo-summary-", ".png", dir)
                result.add(Poster(file,height))
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG,100,it)) }
            } finally { bitmap.recycle() }
            line = next
        }
        result.toList()
    } catch (failure: Throwable) {
        result.forEach { it.file.delete() }
        throw failure
    }
}

internal fun posterShare(context: Context, pages: List<Poster>, title: String = "分享总结长图"): Intent {
    require(pages.isNotEmpty())
    val uris = ArrayList(pages.map { FileProvider.getUriForFile(context, context.packageName + ".camera", it.file) })
    val intent = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM,uris.first())
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
    return Intent.createChooser(intent.setType("image/png").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),title)
}

@Composable
internal fun ReportPoster(report: Summary, close: () -> Unit) {
    val context = LocalContext.current
    var pages by remember(report) { mutableStateOf(emptyList<Poster>()) }
    var error by remember(report) { mutableStateOf("") }
    val shared = remember(report) { java.util.concurrent.atomic.AtomicBoolean() }
    LaunchedEffect(report) {
        try { pages = renderSummary(context, report) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "长图生成失败，请检查存储空间。" }
    }
    DisposableEffect(report) { onDispose { if (!shared.get()) pages.forEach { it.file.delete() } } }
    AlertDialog(onDismissRequest = close, title = { Text("总结长图预览") },
        text = {
            Column {
                Text(if (report.stale) "原记录已有变化，请先核对内容。" else "长图含总结正文，请确认内容和接收方。")
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                else if (pages.isEmpty()) LinearProgressIndicator()
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(pages) { i, page ->
                        AsyncImage(page.file, "总结长图第 ${i+1} 页",
                            Modifier.fillMaxWidth().aspectRatio(960f/page.height), contentScale = ContentScale.Fit)
                    }
                }
            }
        },
        dismissButton = { TextButton(close) { Text("取消") } },
        confirmButton = { TextButton({
            try {
                context.startActivity(posterShare(context,pages))
                shared.set(true)
                close()
            } catch (_: Exception) { error = "无法打开系统分享面板。" }
        }, enabled = pages.isNotEmpty()) { Text("选择接收方") } })
}
