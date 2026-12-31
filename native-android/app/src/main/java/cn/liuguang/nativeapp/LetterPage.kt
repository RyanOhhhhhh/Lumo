package cn.liuguang.nativeapp

import android.app.DatePickerDialog
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.temporal.ChronoUnit

@Composable
internal fun Letters(reader:JournalReader,entries:List<Entry>,revision:Int,offline:Boolean=false) {
    val ctx=LocalContext.current
    val sync=reader.letterSync
    val box=sync.box
    val scope=rememberCoroutineScope()
    var rows by remember(box) { mutableStateOf<List<Letter>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<Letter?>(null) }
    var today by remember { mutableStateOf(LocalDate.now()) }
    var msg by remember { mutableStateOf("") }
    var notify by remember { mutableStateOf(mailSettings(ctx).getLong("owner",0)==box.owner) }
    val photos=remember(entries) { entries.flatMap { it.photos } }
    var transfer by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    fun runJob(success:String, work:()->List<Letter>) {
        if (busy) return
        busy=true
        msg=""
        scope.launch {
            try {
                rows=withContext(Dispatchers.IO) { work() }
                if (success.isNotEmpty()) sync.schedule()
                writing=false
                msg=success
            } catch(e:CancellationException) { throw e }
            catch(e:Exception) { msg="操作失败，请检查账号、文件、密码和可用空间" }
            finally { busy=false }
        }
    }
    LaunchedEffect(sync.version,busy) {
        if (sync.version>0 && !busy) {
            try { rows=withContext(Dispatchers.IO) { box.load() } }
            catch (e:java.io.IOException) { msg="请重新打开信箱" }
        }
    }
    LaunchedEffect(box) {
        runJob("") { synchronized(LetterBox.lock) { box.load() } }
        while (true) { today=LocalDate.now(); delay(30000) }
    }
    fun reminder(enable:Boolean) {
        notify=enable && mailAllowed(ctx)
        mailReminder(ctx,if (notify) box.owner else 0)
        if (enable && !notify) msg="请先在系统设置中允许留光通知"
    }
    val permission=rememberLauncherForActivityResult(RequestPermission()) { reminder(it) }
    val save=rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        val pass=password
        password=""
        if (uri!=null) runJob("已导出，请将文件和密码分开保管") {
            val bytes=box.export(pass)
            requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use { it.write(bytes) }
            box.load()
        }
    }
    val restore=rememberLauncherForActivityResult(OpenDocument()) { uri ->
        val pass=password
        password=""
        if (uri!=null) runJob("已合并恢复，重复的信件只保留一份") {
            val bytes=java.io.ByteArrayOutputStream()
            requireNotNull(ctx.contentResolver.openInputStream(uri)).use { input ->
                val buf=ByteArray(8192)
                while (true) {
                    val n=input.read(buf)
                    if (n<0) break
                    require(bytes.size()+n<=4000052)
                    bytes.write(buf,0,n)
                }
            }
            box.restore(bytes.toByteArray(),pass)
        }
    }
    LazyColumn(Modifier.widthIn(max=660.dp).fillMaxWidth(),contentPadding=PaddingValues(16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item {
            Text("写给未来的信",style=MaterialTheme.typography.headlineSmall)
            Text("默认本机加密保存。换机可用同步密码恢复，也可手动导出备份。照片关联原记录，隐藏或删除后不可见。")
            Row {
                Button({ msg=""; writing=true },enabled=rows!=null && !busy) { Text("写信") }
                TextButton({ transfer="导出" },enabled=!rows.isNullOrEmpty() && !busy) { Text("导出") }
                TextButton({ transfer="恢复" },enabled=rows!=null && !busy) { Text("恢复") }
            }
            LetterSyncPanel(sync,offline)
            TextButton({
                if (!notify && Build.VERSION.SDK_INT>=33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                else reminder(!notify)
            }) { Text(if (notify) "关闭到期提醒" else "开启到期提醒") }
            Text("系统约每小时检查一次，省电模式可能延迟。退出账号后需重新开启。",style=MaterialTheme.typography.bodySmall)
            if (busy) LinearProgressIndicator()
            if (msg.isNotEmpty()) Text(msg)
        }
        items(rows.orEmpty(),key={it.id}) { letter ->
            val ready=letter.ready(today)
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("${letter.written} 寄出   ·   ${letter.due} 开启")
                    if (!ready) Text("还有 ${ChronoUnit.DAYS.between(today,letter.due)} 天")
                    else TextButton({
                        if (letter.ready(LocalDate.now())) {
                            opened=letter
                            if (!letter.read) runJob("") { box.update(listOf(letter.copy(read=true))) }
                        }
                    },enabled=!busy) { Text(if (letter.read) "重读" else "拆信") }
                }
            }
        }
    }
    if (writing) WriteLetter(photos,reader,revision,busy,msg,{ writing=false }) { letter ->
        runJob("已封存，请确认同步或导出备份") { box.update(listOf(letter)) }
    }
    opened?.takeIf { it.ready(today) }?.let { letter ->
        Dialog({ opened=null }) {
            Surface(shape=MaterialTheme.shapes.large) {
                LazyColumn(Modifier.padding(18.dp)) {
                    item { Text("来自 ${letter.written}",style=MaterialTheme.typography.titleMedium); Text(letter.body) }
                    items(letter.photos) { id ->
                        val photo=photos.find { it.albumKey==id }
                        if (photo==null) Text("关联照片暂不可见")
                        else Box(Modifier.fillMaxWidth().height(270.dp)) {
                            val urls=reader.photoLinks(photo.id)
                            if (urls==null) Cover(photo,reader,revision,"随信照片",enableMotion=false)
                            else LargePhoto(reader,photo,urls,false,"随信照片")
                        }
                    }
                    item { TextButton({ opened=null }) { Text("收起") } }
                }
            }
        }
    }
    if (transfer.isNotEmpty()) {
        var repeat by remember { mutableStateOf("") }
        val exporting=transfer=="导出"
        fun cancel() { password=""; transfer="" }
        AlertDialog(onDismissRequest={ cancel() },title={ Text(transfer+"未来信") },text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("包含全部信件和照片关联，不含原图。密码至少 10 位，忘记无法找回。")
                OutlinedTextField(password,{ password=it.take(128) },singleLine=true,label={ Text("备份密码") },visualTransformation=PasswordVisualTransformation())
                if (exporting) OutlinedTextField(repeat,{ repeat=it },singleLine=true,label={ Text("再次输入") },visualTransformation=PasswordVisualTransformation())
            }
        },dismissButton={ TextButton({ cancel() }) { Text("取消") } },confirmButton={
            TextButton({
                transfer=""
                if (exporting) save.launch("lumo-letters-$today.ltr") else restore.launch(arrayOf("*/*"))
            },enabled=password.trim().length>=10 && (!exporting || repeat==password)) { Text("选择文件") }
        })
    }
}

@Composable
private fun WriteLetter(photos:List<Photo>,reader:JournalReader,revision:Int,busy:Boolean,msg:String,
                        close:()->Unit,seal:(Letter)->Unit) {
    val ctx=LocalContext.current
    var due by remember { mutableStateOf(LocalDate.now().plusYears(1)) }
    var body by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    val chosen=remember { mutableStateListOf<String>() }
    fun leave() {
        if (!busy) {
            if (body.isEmpty() && chosen.isEmpty()) close() else discard=true
        }
    }
    Dialog({ leave() },properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)) {
                Row {
                    TextButton({ leave() }) { Text("取消") }
                    Spacer(Modifier.weight(1f))
                    Button({ confirm=true },enabled=body.isNotBlank() && due>LocalDate.now() && !busy) { Text("封信") }
                }
                Text("致未来的我",style=MaterialTheme.typography.headlineMedium)
                TextButton({
                    DatePickerDialog(ctx,{ _,y,m,d -> due=LocalDate.of(y,m+1,d) },due.year,due.monthValue-1,due.dayOfMonth)
                        .apply { datePicker.minDate=LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.show()
                }) { Text("开启日 · $due") }
                OutlinedTextField(body,{ if (it.length<=6000) body=it },Modifier.fillMaxWidth(),minLines=6,maxLines=10,
                    placeholder={ Text("今天，有什么想告诉未来的自己？") },supportingText={ Text("${body.length} / 6000") })
                if (photos.isNotEmpty()) {
                    Text("从记录附上照片 · ${chosen.size} / 6")
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        items(photos,key={it.albumKey}) { photo ->
                            val id=photo.albumKey
                            val selected=id in chosen
                            Box(Modifier.size(80.dp).clickable {
                                if (selected) chosen.remove(id) else if (chosen.size<6) chosen.add(id)
                            }) {
                                Cover(photo,reader,revision,"随信照片",enableMotion=false)
                                if (selected) Surface(color=MaterialTheme.colorScheme.primary) { Text(" ✓ ") }
                            }
                        }
                    }
                }
                if (msg.isNotEmpty()) Text(msg)
                if (busy) LinearProgressIndicator()
            }
        }
        if (discard || confirm) AlertDialog(onDismissRequest={ discard=false; confirm=false },
            title={ Text(if (discard) "放弃这封信？" else "在 $due 开启？") },
            text={ Text(if (discard) "未封存的内容将丢失。" else "封存后无法修改或提前拆信。开启按手机本地日期判断，调整系统时间可能提前开启。请确认同步成功或另行导出。") },
            dismissButton={ TextButton({ discard=false; confirm=false }) { Text("继续写") } },
            confirmButton={ TextButton({
                if (discard) close() else {
                    confirm=false
                    val today=LocalDate.now()
                    if (due>today) seal(Letter(today,due,body,chosen.toList()))
                }
            }) { Text(if (discard) "放弃" else "确认封存") } })
    }
}
