package cn.liuguang.nativeapp

import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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

internal suspend fun renderMemory(context: Context, rows: List<MemoryLeaf>, captions: Boolean,date: Boolean = true,
    thumbnail: suspend (Photo) -> ByteArray?): Poster {
    require(rows.size in 1..6)
    val dateHeight = if (date) 94 else 20
    var output: File? = null
    try {
        return withContext(Dispatchers.Default) {
            val height = 232 + rows.sumOf { dateHeight + 10 + (if (it.photo != null) 494 else 0) +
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
                    if (date) canvas.drawText(leaf.entry.localTime.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日")),56f,y+56f,ink)
                    y += dateHeight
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
internal fun MemoryPoster(options: List<MemoryLeaf>,start: Int,reader: JournalReader,offline: Boolean,close: () -> Unit) {
    val context = LocalContext.current
    var selected by remember { mutableStateOf(listOf(start)) }
    var choosing by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf(true) }
    var captions by remember { mutableStateOf(false) }
    val count = selected.size
    val rows = selected.map { options[it] }
    if (choosing) {
        ChoosePages(options,selected,reader,offline,{ choosing = false }) {
            selected = it
            captions = false
            choosing = false
        }
        return
    }
    AlertDialog(onDismissRequest = close,title = { Text(if (count == 1) "回忆卡片" else "回忆长图") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val next = selected.last()+1
                    TextButton({ selected = selected.dropLast(1) },enabled = count > 1) { Text("−") }
                    Text("$count / 6 页")
                    TextButton({ selected = selected + next; captions = false },
                        enabled = count < 6 && next in options.indices && next !in selected) { Text("＋") }
                    TextButton({ choosing = true }) { Text("选页") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(date,{ date = it })
                    Text("日期")
                    if (rows.any { it.photo != null && it.entry.story.content.isNotBlank() }) {
                        Checkbox(captions,{ captions = it })
                        Text("照片配文")
                    }
                }
                Text("纯文字页会显示摘录。照片使用静态缩略图，不附定位和声音。请核对预览。",
                    style = MaterialTheme.typography.bodySmall)
                key(selected,captions,date) {
                    PosterPreview(rows,captions,date,reader,offline,context,close)
                }
            }
        },confirmButton = { TextButton(close) { Text("返回") } })
}

@Composable
private fun ColumnScope.PosterPreview(rows: List<MemoryLeaf>, captions: Boolean, date: Boolean, reader: JournalReader,
    offline: Boolean, context: Context, close: () -> Unit) {
    var result by remember { mutableStateOf<Poster?>(null) }
    var error by remember { mutableStateOf("") }
    val sent = remember { java.util.concurrent.atomic.AtomicBoolean() }
    LaunchedEffect(Unit) {
        try {
            delay(180)
            result = renderMemory(context,rows,captions,date) {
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
        val scope = rememberCoroutineScope()
        var saving by remember { mutableStateOf(false) }
        val save = rememberLauncherForActivityResult(CreateDocument("image/png")) { uri ->
            if (uri != null) scope.launch {
                saving = true
                try {
                    withContext(Dispatchers.IO) { OriginalFile(poster.file,"image/png").write(context,uri) }
                    Toast.makeText(context,"回忆图片已保存",Toast.LENGTH_SHORT).show()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { Toast.makeText(context,"保存失败，请检查存储空间",Toast.LENGTH_SHORT).show() }
                finally { saving = false }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = loaded && !saving,onClick = {
                save.launch("留光回忆-${System.currentTimeMillis()}.png")
            }) { Text(if (saving) "保存中" else "保存图片") }
        Button(enabled = loaded && !saving,onClick = {
            try {
                context.startActivity(posterShare(context,listOf(poster),"分享回忆"))
                sent.set(true)
                close()
            } catch (_: Exception) { error = "无法打开系统分享面板" }
        }) { Text("选择接收方") }
        }
    }
}

@Composable
private fun ChoosePages(options: List<MemoryLeaf>,current: List<Int>,reader: JournalReader,offline: Boolean,
    close: () -> Unit, apply: (List<Int>) -> Unit) {
    var picks by remember { mutableStateOf(current) }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current.first())
    AlertDialog(onDismissRequest = close,title = { Text("选择回忆 · ${picks.size} / 6") },text = {
        Column {
            Text("按点选顺序排列。再次点选可移除。",style = MaterialTheme.typography.bodySmall)
            LazyColumn(state = list,modifier = Modifier.heightIn(max = 380.dp)) {
                itemsIndexed(options) { index,leaf ->
                    val rank = picks.indexOf(index)
                    Row(Modifier.fillMaxWidth().clickable(enabled = rank >= 0 || picks.size < 6) {
                        picks = if (rank >= 0) picks - index else picks + index
                    }.padding(vertical = 8.dp),verticalAlignment = Alignment.CenterVertically) {
                        val p = leaf.photo
                        if (p != null) {
                            val bytes by produceState<ByteArray?>(null,p.id) {
                                value = if (offline) reader.cachedThumbnail(p.id) else reader.thumbnail(p.id)
                            }
                            AsyncImage(bytes,"照片",Modifier.size(44.dp))
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                            Text("第 ${index+1} 页",style = MaterialTheme.typography.labelMedium)
                            Text(leaf.entry.localTime.toLocalDate().toString())
                            Text(leaf.entry.story.content,maxLines = 1)
                        }
                        Text(if (rank >= 0) "已选 ${rank+1}" else "○",color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    },dismissButton = { TextButton(close) { Text("取消") } },confirmButton = {
        Button({ apply(picks) },enabled = picks.isNotEmpty()) { Text("应用顺序") }
    })
}
