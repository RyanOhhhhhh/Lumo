package cn.liuguang.nativeapp

import android.app.DatePickerDialog
import android.net.Uri
import android.widget.VideoView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.*

internal fun filmPhotos(entries:List<Entry>,start:LocalDate,end:LocalDate)=entries
    .filter { it.localTime.toLocalDate() in start..end }.sortedBy { it.localTime }.flatMap { it.photos }

@Composable
internal fun Cinema(entries:List<Entry>,reader:JournalReader,revision:Int,offline:Boolean) {
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var start by remember { mutableStateOf(entries.minOfOrNull { it.localTime.toLocalDate() } ?: LocalDate.now()) }
    var end by remember { mutableStateOf(entries.maxOfOrNull { it.localTime.toLocalDate() } ?: LocalDate.now()) }
    val photos=remember(entries,start,end) { filmPhotos(entries,start,end) }
    val scenes=remember(photos,reader) { mutableStateListOf<Scene>() }
    var music by remember { mutableStateOf<Uri?>(null) }
    var live by remember { mutableStateOf(false) }
    var preview by remember(photos) { mutableStateOf<File?>(null) }
    var message by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if(it!=null) music=it }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { dest ->
        val file=preview
        if(dest!=null && file!=null) job=scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(ctx.contentResolver.openOutputStream(dest,"wt")).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }
                message="视频已保存"
                preview=null
            } catch(e:Exception) { message="保存失败，请检查目标位置" }
            finally { job=null }
        }
    }
    DisposableEffect(photos) { onDispose { job?.cancel(); preview?.delete() } }
    fun date(value:LocalDate,choose:(LocalDate)->Unit) {
        DatePickerDialog(ctx,{_,y,m,d -> choose(LocalDate.of(y,m+1,d))},value.year,value.monthValue-1,value.dayOfMonth).show()
    }
    fun generate() {
        val list=scenes.toList()
        job=scope.launch {
            val file=try { File.createTempFile("film-", ".mp4",ctx.cacheDir) }
                catch(e:java.io.IOException) { message="无法创建视频，请检查空间";job=null;return@launch }
            try {
                message="生成中 0 / ${list.size}"
                renderFilm(ctx,reader,file,list,music,live,offline) { message="生成中 $it / ${list.size}" }
                ensureActive()
                preview=file
                message=""
            } catch(e:CancellationException) { message="已取消";throw e }
            catch(e:Exception) { message="生成失败，请检查照片、实况缓存或 AAC 配乐，也可关闭实况和配乐重试" }
            finally { if(preview!=file) file.delete();job=null }
        }
    }
    val idle=job==null
    LazyColumn(Modifier.fillMaxSize().imePadding(),contentPadding=PaddingValues(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text("时光放映机",style=MaterialTheme.typography.headlineSmall)
            Text("每张 3 秒，最多 30 张。修改日期将重置选片。静态画面使用缩略图，导出 640 × 480 MP4。",style=MaterialTheme.typography.bodySmall)
            Row {
                TextButton({date(start) {start=it}},enabled=idle) { Text("$start") }
                Text("至",Modifier.padding(top=12.dp))
                TextButton({date(end) {end=it}},enabled=idle) { Text("$end") }
            }
            if(start>end) Text("开始日期应早于或等于结束日期")
            else if(photos.isEmpty()) Text("这段时间还没有照片")
            LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                items(photos,key={it.albumKey}) { p ->
                    val i=scenes.indexOfFirst { it.photo==p }
                    Surface(onClick={ if(i>=0) scenes.removeAt(i) else scenes.add(Scene(p,"")) },
                        enabled=idle && (i>=0 || scenes.size<30),modifier=Modifier.size(84.dp)) {
                        Box {
                            Cover(p,reader,revision,"加入放映",enableMotion=false)
                            if(i>=0) Surface(color=MaterialTheme.colorScheme.primary) { Text(" ${i+1} ") }
                        }
                    }
                }
            }
            TextButton({
                scenes.clear()
                scenes.addAll(photos.take(30).map { Scene(it,"") })
            },enabled=idle && scenes.isEmpty() && photos.isNotEmpty()) { Text("按时间选取前 30 张") }
            Row {
                Checkbox(live,{live=it},enabled=idle)
                Text("使用已识别的实况片段（静音）",Modifier.padding(top=12.dp))
            }
            TextButton({if(music==null) pick.launch(arrayOf("audio/*")) else music=null},enabled=idle) {
                Text(if(music==null) "选用有授权的 M4A 配乐（AAC）" else "移除配乐")
            }
            Text("全片 ${scenes.size*SCENE_SECONDS} 秒 · 保存前请核对画面和字幕")
            if(idle) Button({generate()},enabled=scenes.isNotEmpty()) { Text("生成预览") }
            else TextButton({job?.cancel()}) { Text("取消生成") }
            Text(message)
        }
        itemsIndexed(scenes,key={_,s->s.photo.albumKey}) { i,s ->
            Row {
                Box(Modifier.size(60.dp)) { Cover(s.photo,reader,revision,"第 ${i+1} 张",enableMotion=false) }
                OutlinedTextField(s.caption,{scenes[i]=s.copy(caption=it.take(22))},Modifier.weight(1f),
                    enabled=idle,singleLine=true,label={Text("字幕 · ${i+1}")})
                TextButton({val item=scenes.removeAt(i);scenes.add(i-1,item)},enabled=idle && i>0) { Text("上移") }
                TextButton({scenes.removeAt(i)},enabled=idle) { Text("移除") }
            }
        }
    }
    preview?.let { file ->
        val video=remember(file) { VideoView(ctx) }
        DisposableEffect(file) { onDispose {video.stopPlayback();file.delete()} }
        LifecycleResumeEffect(file) { onPauseOrDispose {video.pause()} }
        Dialog({if(idle) preview=null}) {
            Surface(shape=MaterialTheme.shapes.large) {
                Column(Modifier.padding(16.dp)) {
                    AndroidView(factory={video.apply { setVideoPath(file.path);start() }},
                        modifier=Modifier.fillMaxWidth().aspectRatio(4f/3))
                    Text(message)
                    Row {
                        TextButton({preview=null},enabled=idle) { Text("返回") }
                        TextButton({if(video.isPlaying) video.pause() else video.start()}) { Text("播放/暂停") }
                        TextButton({save.launch("留光-$start.mp4")},enabled=idle) { Text("保存") }
                    }
                }
            }
        }
    }
}
