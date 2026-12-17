package cn.liuguang.nativeapp

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import coil.compose.AsyncImage
import kotlinx.coroutines.*

@Composable
internal fun AccountAvatar(reader: JournalReader, source: Any?, name: String, size: Int) {
    var failed by remember(source) { mutableStateOf(false) }
    Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center) {
        if (source == null || failed) Text(name.take(1), fontSize = (size / 3).sp)
        else AsyncImage(source, "个人头像", reader.images, Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop, onError = { failed = true })
    }
}

@Composable
internal fun ProfilePage(reader: JournalReader, initial: AccountProfile?, expired: () -> Unit,
                         passwordChanged: () -> Unit, back: () -> Unit, changed: (AccountProfile) -> Unit) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<Uri?>(null) }
    var reset by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf(false) }
    var nickname by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { selected = it }
    fun update(notice: String?, action: suspend () -> AccountProfile) {
        if (busy) return
        busy = true
        message = null
        scope.launch(Dispatchers.Main.immediate) {
            try {
                val result = action()
                info = result
                changed(result)
                message = notice
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e.needsLogin()) expired()
                else message = when {
                    e is PhotoIssue -> e.reason
                    e is ApiFailure && e.status == 413 -> "头像文件太大"
                    e is ApiFailure && e.status == 400 -> "无法识别图片，请重新选择"
                    else -> "未能确认资料，请刷新核对"
                }
            } finally { busy = false }
        }
    }
    LaunchedEffect(reader) { if (info == null) update(null) { reader.profile() } }
    if (password) {
        PasswordPage(reader, expired, passwordChanged) { password = false }
        return
    }
    BackHandler { if (!busy) back() }
    nickname?.let { value ->
        AlertDialog(onDismissRequest = { nickname = null }, title = { Text("修改昵称") },
            text = { OutlinedTextField(value, { nickname = it }, singleLine = true,
                label = { Text("昵称") }, supportingText = { Text("去除首尾空格后 1 至 24 个字符") }) },
            confirmButton = {
                TextButton({
                    nickname = null
                    update("昵称已保存") { reader.nickname(value.trim()) }
                }, enabled = value.trim().codePointsCount() in 1..24 && value.trim() != info?.nickname) { Text("保存昵称") }
            }, dismissButton = { TextButton({ nickname = null }) { Text("取消") } })
    }
    val uri = selected
    if (uri != null || reset) {
        fun dismiss() { selected = null; reset = false }
        AlertDialog(onDismissRequest = { dismiss() }, title = { Text(if (reset) "恢复默认头像？" else "使用这张头像？") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (uri != null) AccountAvatar(reader, uri, "", 112)
                    Text(if (reset) "现有自定义头像将被移除。" else "确认后上传到留光服务器，居中裁成 512 × 512 的头像。")
                }
            }, confirmButton = {
                TextButton({
                    dismiss()
                    update("头像已更新") { reader.avatar(uri) }
                }) { Text(if (reset) "确认恢复" else "确认上传") }
            }, dismissButton = { TextButton({ dismiss() }) { Text("取消") } })
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp)
        .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(back, enabled = !busy) { Text("‹  返回我的") }
            TextButton({ update(null) { reader.profile() } }, enabled = !busy) { Text("刷新资料") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        info?.let { profile ->
            AccountAvatar(reader, profile.avatar, profile.name, 100)
            Text(profile.name, style = MaterialTheme.typography.headlineSmall)
            Row {
                TextButton({
                    try { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                    catch (_: Exception) { message = "无法打开系统相册" }
                }, enabled = !busy) { Text("更换头像") }
                TextButton({ reset = true }, enabled = !busy) { Text("恢复默认头像") }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("用户名　" + profile.username.ifBlank { "未设置" })
                    Text("邮箱　" + profile.email)
                    Text("账号类型　" + if (profile.role == "admin") "管理员" else "普通用户")
                    Text("注册日期（UTC）　" + profile.created)
                }
            }
            OutlinedButton({ nickname = profile.nickname }, Modifier.fillMaxWidth(), enabled = !busy) { Text("修改昵称") }
            OutlinedButton({ password = true }, Modifier.fillMaxWidth().padding(bottom = 16.dp), enabled = !busy) { Text("修改密码") }
        }
    }
}

@Composable
private fun PasswordPage(reader: JournalReader, expired: () -> Unit, changed: () -> Unit, back: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun clear() { old = ""; next = ""; again = ""; confirm = false }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { clear() }
    BackHandler { if (!busy) back() }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("确认修改密码？") },
        text = { Text("所有设备都需重新登录。待同步记录保留在手机上，登录原账号后继续上传。") },
        confirmButton = {
            TextButton({
                val current = old
                val replacement = next
                clear()
                busy = true
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        reader.changePassword(current, replacement)
                        changed()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        if (e.needsLogin()) expired()
                        else error = when {
                            e is ApiFailure && e.status == 400 -> "当前密码不正确，密码未修改"
                            e is ApiFailure && e.status == 422 -> "新密码不符合要求"
                            else -> "修改结果未确认，请联网重新验证登录状态"
                        }
                    } finally { busy = false }
                }
            }) { Text("确认修改") }
        }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(18.dp)
        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(back, enabled = !busy) { Text("‹  返回资料") }
        Text("修改密码", style = MaterialTheme.typography.headlineSmall)
        Text("新密码需为 6 至 128 个字符。修改后本机和其他设备都需重新登录。")
        SecretField(old, "当前密码", busy) { old = it; error = null }
        SecretField(next, "新密码", busy) { next = it; error = null }
        SecretField(again, "再次输入新密码", busy) { again = it; error = null }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button({
            error = passwordIssue(old, next, again)
            confirm = error == null
        }, Modifier.fillMaxWidth(), enabled = !busy) { Text(if (busy) "正在修改" else "提交修改") }
    }
}
