package cn.liuguang.nativeapp

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun VoicePage(owner:Long) {
    val ctx=LocalContext.current
    val shelf=remember(owner) { VoiceShelf(ctx,owner) }
    var ids by remember { mutableStateOf(emptyList<String>()) }
    var note by remember { mutableStateOf<Voice?>(null) }
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf("") }
    var elapsed by remember { mutableIntStateOf(0) }
    var stop by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    val scope=rememberCoroutineScope()
    var job by remember { mutableStateOf<Job?>(null) }
    fun show(v:Voice?) { note=v; text=v?.text.orEmpty() }
    fun run(label:String,block:suspend ()->Unit) {
        if(mode.isNotEmpty()) return
        message=""
        mode=label
        job=scope.launch {
            try {
                block()
                ids=withContext(Dispatchers.IO) { shelf.list() }
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) {
                message=when(label) {
                    "转写" -> "无法离线转写，请检查中文离线语音服务或手动填写。"
                    "录音" -> "录音未保存，请检查麦克风权限和可用空间。"
                    else -> "操作未完成，请检查文件、账号和密码。"
                }
            } finally { mode="" }
        }
    }
    fun record() {
        stop=false
        elapsed=0
        run("录音") {
            val v=Voice(sound=recordSound({stop}) { elapsed=it })
            withContext(Dispatchers.IO) { shelf.save(v) }
            show(v)
            message="原声已保存"
        }
    }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if(it) record() else message="需要麦克风权限才能录音"
    }
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose {
            stop=true
            if(mode=="播放" || mode=="转写") job?.cancel()
        }
    }
    LaunchedEffect(owner) { ids=withContext(Dispatchers.IO) { shelf.list() } }
    val save=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val v=note
        val pass=secret
        secret=""
        if(uri!=null && v!=null) run("导出") {
            withContext(Dispatchers.IO) {
                val data=shelf.backup(v,pass)
                requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use { it.write(data) }
            }
            message="已加密导出本条语音"
        }
    }
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pass=secret
        secret=""
        if(uri!=null) run("恢复") {
            show(withContext(Dispatchers.IO) {
                requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                    val out=java.io.ByteArrayOutputStream()
                    val buf=ByteArray(8192)
                    while(true) {
                        val n=input.read(buf)
                        if(n<0) break
                        require(n+out.size()<=4000052)
                        out.write(buf,0,n)
                    }
                    shelf.restore(out.toByteArray(),pass)
                }
            })
            message="已恢复为新副本"
        }
    }
    val v=note
    val idle=mode.isEmpty()
    val clean=v==null || v.text==text
    val fmt=remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA) }
    LazyColumn(Modifier.fillMaxSize().imePadding(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text("语音记录",style=MaterialTheme.typography.headlineSmall)
            Text("最长 60 秒，停止后自动保存。仅本机加密保存，换机前请逐条导出。",style=MaterialTheme.typography.bodySmall)
            Row {
                if(mode=="录音") Button({ stop=true }) { Text("停止 · $elapsed 秒") }
                else Button({
                    if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) record()
                    else permission.launch(Manifest.permission.RECORD_AUDIO)
                },enabled=idle && clean) { Text("开始录音") }
                TextButton({confirm="恢复"},enabled=idle && clean) { Text("恢复备份") }
            }
            if(!idle && mode!="录音") Text("正在$mode…")
            if(message.isNotEmpty()) Text(message)
        }
        if(v!=null) item {
            Text(fmt.format(Date(v.time)))
            if(v.sound.isNotEmpty()) Row {
                if(mode=="播放") TextButton({job?.cancel()}) { Text("停止播放") }
                else TextButton({run("播放") { playSound(v.sound) }},enabled=idle) { Text("播放") }
                TextButton({
                    if(ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)
                        message="请在系统设置中允许麦克风权限后转写"
                    else if(Build.VERSION.SDK_INT>=33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) {
                        run("转写") { text=(text+" "+transcribe(ctx,v.sound)).trim().take(6000);message="请校对后保存文字" }
                    } else message="本机无可用离线转写服务，请手动填写"
                },enabled=idle) { Text("离线转写") }
                TextButton({confirm="删除原声"},enabled=idle && clean && text.isNotBlank()) { Text("删除原声") }
            }
            OutlinedTextField(text,{text=it.take(6000)},Modifier.fillMaxWidth(),enabled=idle,minLines=2,maxLines=5,
                label={Text("文字 · 清空后保存可移除文字")})
            Row {
                TextButton({run("保存") {
                    val updated=v.copy(text=text)
                    withContext(Dispatchers.IO) { shelf.save(updated) }
                    show(updated)
                }},enabled=idle && !clean && (text.isNotBlank() || v.sound.isNotEmpty())) { Text("保存文字") }
                TextButton({confirm="导出"},enabled=idle && clean) { Text("加密导出") }
                TextButton({confirm="删除整条"},enabled=idle) { Text("删除整条") }
            }
        }
        items(ids,key={it}) { id ->
            val title by produceState("读取中",id,note) {
                value=withContext(Dispatchers.IO) {
                    runCatching { val row=shelf.load(id); fmt.clone().let { (it as SimpleDateFormat).format(Date(row.time)) }+
                        if(row.sound.isEmpty()) " · 仅文字" else " · ${(row.sound.size+31999)/32000} 秒" }.getOrDefault("无法读取")
                }
            }
            TextButton({run("读取") { show(withContext(Dispatchers.IO) { shelf.load(id) }) }},enabled=idle && clean) { Text(title) }
        }
    }
    if(confirm.isNotEmpty()) {
        val action=confirm
        val transfer=action=="恢复" || action=="导出"
        var again by remember { mutableStateOf("") }
        fun cancel() { confirm="";secret="" }
        AlertDialog(onDismissRequest={cancel()},title={Text(action)},text={
            if(transfer) Column {
                Text("同一账号恢复。密码至少 10 位，请另外保存。")
                OutlinedTextField(secret,{secret=it.take(128)},singleLine=true,visualTransformation=PasswordVisualTransformation())
                if(action=="导出") OutlinedTextField(again,{again=it},label={Text("再次输入")},singleLine=true,visualTransformation=PasswordVisualTransformation())
            } else Text("确定$action？此操作无法撤回，已导出的副本不受影响。")
        },dismissButton={TextButton({cancel()}) { Text("取消") }},confirmButton={
            TextButton({
                confirm=""
                when(action) {
                    "恢复" -> restore.launch(arrayOf("*/*"))
                    "导出" -> save.launch("lumo-voice-${v?.time}.lva")
                    else -> if(v!=null) run("删除") {
                        val next=if(action=="删除整条") null else v.copy(sound=byteArrayOf())
                        withContext(Dispatchers.IO) { if(next==null) shelf.delete(v.id) else shelf.save(next) }
                        show(next)
                    }
                }
            },enabled=!transfer || secret.trim().length>=10 && (action!="导出" || secret==again)) { Text("确认") }
        })
    }
}
