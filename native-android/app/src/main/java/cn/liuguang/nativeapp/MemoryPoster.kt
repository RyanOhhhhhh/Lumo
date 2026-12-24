package cn.liuguang.nativeapp

import android.content.Context
import android.graphics.*
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.io.File
import java.time.format.DateTimeFormatter

internal suspend fun renderMemory(context: Context, rows: List<MemoryLeaf>, captions: Boolean,
    thumbnail: suspend (Photo) -> ByteArray?): Poster {
    require(rows.size in 1..6)
    var output: File? = null
    try {
        return withContext(Dispatchers.Default) {
            val height = 232 + rows.sumOf { 104 + (if (it.photo != null) 494 else 0) +
                (if (it.photo == null || captions) 156 else 0) }
            val image = Bitmap.createBitmap(960,height,Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(image)
                canvas.drawColor(0xfffff8ed.toInt())
                val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                ink.color = 0xff94462d.toInt()
                ink.textSize = 42f
                canvas.drawText(if (rows.size == 1) "留光   /   回忆卡片" else "留光   /   时光片段",56f,86f,ink)
                ink.color = 0xffed9861.toInt()
                canvas.drawCircle(858f,70f,33f,ink)
                var y = 126f
                for (leaf in rows) {
                    ensureActive()
                    ink.color = 0xff765345.toInt()
                    ink.textSize = 32f
                    canvas.drawText(leaf.entry.localTime.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日")),56f,y+56f,ink)
                    y += 94f
                    val photo = leaf.photo
                    if (photo != null) {
                        val bytes = requireNotNull(thumbnail(photo))
                        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                        try {
                            val frame = RectF(56f,y,904f,y+478f)
                            ink.color = 0xfff2e8da.toInt()
                            canvas.drawRoundRect(frame,24f,24f,ink)
                            val scale = minOf(frame.width()/bitmap.width,frame.height()/bitmap.height)
                            val dx = bitmap.width*scale/2
                            val dy = bitmap.height*scale/2
                            canvas.save()
                            canvas.clipPath(Path().apply { addRoundRect(frame,24f,24f,Path.Direction.CW) })
                            canvas.drawBitmap(bitmap,null,RectF(480-dx,y+239-dy,480+dx,y+239+dy),ink)
                            canvas.restore()
                        } finally { bitmap.recycle() }
                        y += 494f
                    }
                    if (photo == null || captions) {
                        val text = leaf.entry.story.content.trim().take(600)
                        ink.color = 0xff3e3029.toInt()
                        ink.textSize = 34f
                        val layout = StaticLayout.Builder.obtain(text,0,text.length,ink,848)
                            .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build()
                        canvas.save()
                        canvas.translate(56f,y)
                        canvas.clipRect(0f,0f,848f,156f)
                        layout.draw(canvas)
                        canvas.restore()
                        y += 156f
                    }
                    y += 10f
                }
                ensureActive()
                val dir = context.cacheDir.resolve("shared-images").apply { mkdirs() }
                val file = File.createTempFile("Lumo-memory-",".png",dir)
                output = file
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG,100,it)) }
                Poster(file,height)
            } finally { image.recycle() }
        }
    } catch (failure: Throwable) {
        output?.delete()
        throw failure
    }
}

@Composable
internal fun MemoryPoster(options: List<MemoryLeaf>,reader: JournalReader,offline: Boolean,close: () -> Unit) {
    val context = LocalContext.current
    var count by remember { mutableIntStateOf(1) }
    var captions by remember { mutableStateOf(false) }
    val rows = options.take(count)
    AlertDialog(onDismissRequest = close,title = { Text(if (count == 1) "回忆卡片" else "回忆长图") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ count-- },enabled = count > 1) { Text("−") }
                    Text("从当前页起 $count 页")
                    TextButton({ count++ },enabled = count < options.size) { Text("＋") }
                }
                if (rows.any { it.photo != null && it.entry.story.content.isNotBlank() })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(captions,{ captions = it })
                        Text("附上照片的正文摘录")
                    }
                Text("包含日期，纯文字页显示正文摘录。照片使用静态缩略图，不附带定位和实况声音。请先核对预览。",
                    style = MaterialTheme.typography.bodySmall)
                key(count,captions) {
                    PosterPreview(rows,captions,reader,offline,context,close)
                }
            }
        },confirmButton = { TextButton(close) { Text("返回") } })
}

@Composable
private fun ColumnScope.PosterPreview(rows: List<MemoryLeaf>, captions: Boolean, reader: JournalReader,
    offline: Boolean, context: Context, close: () -> Unit) {
    var result by remember { mutableStateOf<Poster?>(null) }
    var error by remember { mutableStateOf("") }
    val sent = remember { java.util.concurrent.atomic.AtomicBoolean() }
    LaunchedEffect(Unit) {
        try {
            delay(180)
            result = renderMemory(context,rows,captions) {
                if (offline) reader.cachedThumbnail(it.id) else reader.thumbnail(it.id)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "无法生成预览，请确认照片已缓存或联网后再试。" }
    }
    DisposableEffect(Unit) { onDispose { if (!sent.get()) result?.file?.delete() } }
    val poster = result
    if (error.isNotEmpty()) Text(error,color = MaterialTheme.colorScheme.error)
    if (poster == null && error.isEmpty()) LinearProgressIndicator()
    if (poster != null) {
        var loaded by remember { mutableStateOf(false) }
        Column(Modifier.weight(1f,false).verticalScroll(rememberScrollState())) {
            AsyncImage(poster.file,"分享预览",Modifier.fillMaxWidth().aspectRatio(960f/poster.height),
                onSuccess = { loaded = true },onError = { error = "预览加载失败，请返回重试。" })
        }
        Button(enabled = loaded,onClick = {
            try {
                context.startActivity(posterShare(context,listOf(poster),"分享回忆"))
                sent.set(true)
                close()
            } catch (_: Exception) { error = "无法打开系统分享面板" }
        }) { Text("选择接收方") }
    }
}
