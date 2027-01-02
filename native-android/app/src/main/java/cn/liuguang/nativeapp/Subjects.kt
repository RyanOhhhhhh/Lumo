package cn.liuguang.nativeapp

import android.graphics.BitmapFactory
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.*

internal val subjects=listOf("人物","猫","狗","其他宠物","其他")
internal fun subjectOf(labels:List<String>):String {
    val keys=labels.map { it.lowercase() }
    return when {
        keys.any { it in listOf("cat","kitten") } -> "猫"
        keys.any { it in listOf("dog","puppy") } -> "狗"
        keys.any { it in listOf("pet","rabbit","hamster","parrot") } -> "其他宠物"
        keys.any { it in listOf("person","face","human","baby","child","selfie","smile","bride","portrait","crowd") } -> "人物"
        else -> "其他"
    }
}

private fun hasPortrait(bitmap:android.graphics.Bitmap):Boolean {
    if(bitmap.width<32 || bitmap.height<32) return false
    val even=android.graphics.Bitmap.createBitmap(bitmap.width/2*2,bitmap.height,android.graphics.Bitmap.Config.RGB_565)
    return try {
        android.graphics.Canvas(even).drawBitmap(bitmap,0f,0f,null)
        val faces=arrayOfNulls<android.media.FaceDetector.Face>(1)
        android.media.FaceDetector(even.width,even.height,1).findFaces(even,faces)>0
    } finally { even.recycle() }
}

@Composable
internal fun Subjects(entries:List<Entry>,reader:JournalReader,revision:Int) {
    val ctx=LocalContext.current
    val prefs=remember(reader) { ctx.getSharedPreferences("subjects-${reader.userId}",0) }
    val photos=remember(entries) { entries.flatMap { it.photos } }
    val tags=remember(reader) { mutableStateMapOf<String,String>().apply {
        prefs.all.forEach { (k,v) -> if(v is String && v in subjects) put(k,v) }
    } }
    var selected by remember { mutableStateOf("全部") }
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var clear by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<Photo?>(null) }
    var edit by remember { mutableStateOf<Photo?>(null) }
    fun label(p:Photo,value:String) {
        prefs.edit().putString(p.albumKey,value).apply()
        tags[p.albumKey]=value
    }
    LaunchedEffect(running,photos) {
        if(!running) return@LaunchedEffect
        val pending=photos.filter { it.albumKey !in tags }
        var skipped=0
        try {
            val client=ImageLabeling.getClient(ImageLabelerOptions.DEFAULT_OPTIONS)
            try {
                pending.forEachIndexed { index,p ->
                    status="本机分类 ${index+1} / ${pending.size}"
                    val result=withContext(Dispatchers.IO) {
                        val bytes=reader.thumbnail(p.id) ?: return@withContext null
                        val bmp=BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return@withContext null
                        try {
                            val labels=Tasks.await(client.process(InputImage.fromBitmap(bmp,0)))
                            val group=subjectOf(labels.filter { it.confidence>=.65f }.map { it.text })
                            if(group=="其他" && hasPortrait(bmp)) "人物" else group
                        } finally { bmp.recycle() }
                    }
                    if(result==null) skipped++ else label(p,result)
                }
                status="分类完成 · 跳过 $skipped 张未加载照片"
            } finally { client.close() }
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) { status="本机分类暂不可用，仍可手动标记" }
        finally { running=false }
    }
    val shown by remember(photos,selected) { derivedStateOf {
        photos.filter { selected=="全部" || (tags[it.albumKey] ?: "未分类")==selected }
    } }
    Column(Modifier.padding(14.dp)) {
        Text("人物与宠物",style=MaterialTheme.typography.headlineSmall)
        Text("按需读取缩略图并在手机上分类，不识别身份。标签仅存本机，点「纠正」可手动修改。",style=MaterialTheme.typography.bodySmall)
        Row {
            Button({running=!running},enabled=photos.isNotEmpty()) { Text(if(running) "停止" else "识别未分类照片") }
            TextButton({clear=true},enabled=!running && tags.isNotEmpty()) { Text("清空标签") }
        }
        Text(status)
        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
            items(listOf("全部","未分类")+subjects) { s ->
                FilterChip(s==selected,{selected=s},{Text(s)})
            }
        }
        Text("共 ${shown.size} 张")
        LazyColumn {
            items(shown,key={it.albumKey}) { photo ->
                Row {
                    Surface(onClick={view=photo},modifier=Modifier.size(90.dp).padding(4.dp)) {
                        Cover(photo,reader,revision,"查看照片",enableMotion=false)
                    }
                    Text(tags[photo.albumKey] ?: "未分类",Modifier.weight(1f).padding(14.dp))
                    TextButton({edit=photo},enabled=!running) { Text("纠正") }
                }
            }
        }
    }
    view?.let { photo ->
        if(photo in shown) PhotoViewer(shown,reader,shown.indexOf(photo),reader::photoLinks,
            { p -> entries.first { it.story.id==p.storyId } }) { view=null }
    }
    edit?.let { photo ->
        AlertDialog(onDismissRequest={edit=null},title={Text("修改分类")},text={Column {
            subjects.forEach { s -> TextButton({label(photo,s);edit=null}) { Text(s) } }
        }},confirmButton={TextButton({edit=null}) { Text("关闭") }})
    }
    if(clear) AlertDialog(onDismissRequest={clear=false},title={Text("清空本机识别和手动标签？")},
        text={Text("不会删除照片。清空后需手动重新启动识别。")},confirmButton={
            TextButton({prefs.edit().clear().apply();tags.clear();selected="全部";status="";clear=false}) { Text("清空") }
        },dismissButton={TextButton({clear=false}) { Text("取消") }})
}
