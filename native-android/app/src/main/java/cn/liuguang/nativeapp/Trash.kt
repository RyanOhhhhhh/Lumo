package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.*
import java.time.LocalDate

internal class PasswordRejected : Exception()
internal class AdminSession(val token: String, val owner: Long) {
    fun alertOwner(current: Long): Long? = owner.takeIf { it > 0 && it == current }
}
internal data class DeletedRow(val id: Long, val owner: Long, val name: String, val date: LocalDate,
                               val excerpt: String, val photos: Int) {
    val label get() = "$name #$owner · $date · ${photos} 张照片"
}
internal data class TrashPage(val rows: List<DeletedRow>, val total: Int)

@Composable
internal fun SecretField(value: String, label: String, busy: Boolean, update: (String) -> Unit) {
    OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
        label = { Text(label) }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
}

@Composable
internal fun DeleteAction(entry: Entry, reader: JournalReader, expired: () -> Unit,
                          missing: () -> Unit, removed: () -> Unit) {
    var show by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun close() { password = ""; show = false; error = null }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { password = ""; if (!busy) close() }
    TextButton({ show = true }, Modifier.fillMaxWidth()) {
        Text("删除记录", color = MaterialTheme.colorScheme.error)
    }
    if (show) AlertDialog(onDismissRequest = { if (!busy) close() },
        title = { Text("移入回收站？") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${entry.localTime.toLocalDate()} · ${entry.photos.size} 张照片")
                Text("记录和照片会保留在服务器，仅管理员能恢复。已有总结不会自动改写。若想自行恢复，请使用隐藏。")
                SecretField(password, "当前账号密码", busy) { password = it; error = null }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }, dismissButton = { TextButton({ close() }, enabled = !busy) { Text("取消") } },
        confirmButton = {
            TextButton({
                val input = password
                password = ""
                busy = true
                scope.launch(Dispatchers.Main.immediate) {
                    try {
                        reader.delete(entry, input)
                        removed()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        when {
                            e is PasswordRejected -> error = "密码不正确，记录未删除"
                            e.needsLogin() -> expired()
                            e is ApiFailure && e.status == 404 -> missing()
                            else -> error = "删除结果未确认，请返回刷新核对"
                        }
                    } finally { busy = false }
                }
            }, enabled = password.isNotEmpty() && !busy) {
                Text(if (busy) "处理中" else "确认删除", color = MaterialTheme.colorScheme.error)
            }
        })
}

@Composable
private fun BackupStatus(data: org.json.JSONObject, owner: Long?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val host = data.optJSONObject("host")
    val cloud = host?.optJSONObject("cloud")
    val audit = host?.optJSONObject("audit")
    fun stamp(value: Long?): String = if (value == null || value <= 0) "暂无记录"
        else java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(value * 1000))
    fun capacity(bytes: Long) = android.text.format.Formatter.formatFileSize(
        context, bytes)
    val warnings = data.optJSONArray("warnings")
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (warnings != null) for (i in 0 until warnings.length()) {
            Text(warnings.getString(i), color = MaterialTheme.colorScheme.error)
        }
        Text("NAS · 最近同步", style = MaterialTheme.typography.titleMedium)
        Text(stamp(host?.optLong("last_sync")))
        HorizontalDivider()
        Text("百度网盘 · 最近成功检查", style = MaterialTheme.typography.titleMedium)
        Text(stamp(cloud?.optLong("success")))
        if (cloud != null) Text("保留快照 ${cloud.optInt("versions")} 份 · 引用数据 ${capacity(cloud.optLong("size"))}")
        else Text("暂未收到网盘状态")
        host?.optJSONObject("space")?.let { space ->
            val total = space.optLong("total")
            val pending = space.optLong("pending")
            Text("网盘备份目录 · ${space.optInt("files")} 个文件 · ${capacity(total)}")
            if (space.optBoolean("blocked")) {
                Text("目录或快照引用异常，已暂停清理")
            } else {
                Text("保留版本占用 ${capacity(total - pending)} · 历史文件 ${capacity(pending)}")
                Text("已过 30 天保护期可清理 ${capacity(space.optLong("eligible"))}")
            }
        }
        val verify = host?.optJSONObject("verify")
        Text("密文回读 · 最近成功校验",style=MaterialTheme.typography.titleMedium)
        Text(stamp(verify?.optLong("success")))
        if (verify != null && !verify.optBoolean("failed"))
            Text("校验 ${verify.optInt("files")} 个文件 · ${capacity(verify.optLong("size"))}")
        HorizontalDivider()
        Text("数据库与媒体巡检", style = MaterialTheme.typography.titleMedium)
        Text(stamp(audit?.optLong("checked")))
        if (audit != null && !audit.optBoolean("failed")) {
            Text("共 ${audit.optInt("files")} 个文件 · 缺失 ${audit.optInt("missing")} · 异常 ${audit.optInt("invalid")} · 未引用 ${audit.optInt("orphan")}")
        }
        if (audit != null && !audit.optBoolean("failed"))
            Text("本次补回原图 ${audit.optInt("recovered")} 张 · 重建展示图与缩略图 ${audit.optInt("rebuilt")} 张")
        Text("数据盘可用 ${capacity(data.optLong("disk_free"))}")
        HorizontalDivider()
        if (owner != null) BackupAlertControl(owner)
        else Text("切换到管理员的日常账号后可开启后台异常通知。")
    }
}

@Composable
internal fun AdminTrash(reader: JournalReader, back: () -> Unit, backups: Boolean = false, recovered: (Long) -> Unit) {
    var health by remember { mutableStateOf<org.json.JSONObject?>(null) }
    // Never store the admin credential in the journal session, saved state, or account cache.
    var session by remember { mutableStateOf<AdminSession?>(null) }
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<TrashPage?>(null) }
    var page by remember { mutableIntStateOf(1) }
    var selected by remember { mutableStateOf<DeletedRow?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var task by remember { mutableStateOf<Job?>(null) }
    fun forget() {
        session = null
        health = null
        account = ""
        password = ""
        selected = null
        result = null
        page = 1
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        task?.cancel()
        forget()
        back()
    }
    BackHandler { if (!busy) back() }
    fun request(target: Int, restore: DeletedRow? = null) {
        if (busy) return
        val input = password
        password = ""
        busy = true
        message = null
        task = scope.launch(Dispatchers.Main.immediate) {
            try {
                val admin = session ?: reader.adminLogin(account, input).also { session = it }
                if (backups) {
                    health = null
                    health = reader.backupStatus(admin)
                    return@launch
                }
                var next = target
                if (restore != null) {
                    val hidden = reader.recover(admin, restore)
                    result = null
                    selected = null
                    message = if (hidden) "已恢复，原记录仍为隐藏状态" else "已恢复到原账号的时间轴"
                    recovered(restore.owner)
                }
                var loaded = reader.trash(admin, next)
                if (loaded.rows.isEmpty() && next > 1) {
                    next = maxOf(1, (loaded.total + 19) / 20)
                    loaded = reader.trash(admin, next)
                }
                page = next
                result = loaded
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                selected = null
                if (e.needsLogin()) {
                    val login = session == null
                    forget()
                    message = if (login) "请核对管理员账号、密码和权限" else "管理会话已失效，请重新登录"
                } else message = when {
                    e is ApiFailure && e.status == 429 -> explain(e)
                    message != null -> "已恢复，请刷新列表"
                    restore != null -> "恢复结果未确认，请刷新核对"
                    backups -> "暂时无法获取备份状态，请刷新重试"
                    else -> "暂时无法访问回收站，请重试"
                }
            } finally { busy = false }
        }
    }
    selected?.let { row ->
        AlertDialog(onDismissRequest = { if (!busy) selected = null },
            title = { Text("恢复到原账号？") },
            text = { Text("${row.label}\n${row.excerpt}\n\n原本隐藏的记录会继续隐藏。") },
            dismissButton = { TextButton({ selected = null }, enabled = !busy) { Text("取消") } },
            confirmButton = { TextButton({ request(page, row) }, enabled = !busy) { Text("确认恢复") } })
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(back, enabled = !busy) { Text(if (session == null) "‹  返回我的" else "退出管理") }
            if (session != null) TextButton({ request(page) }, enabled = !busy) { Text("刷新") }
        }
        Text(if (backups) "数据与备份" else "回收站", style = MaterialTheme.typography.headlineMedium)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (session == null) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (backups) "管理员验证后可查看 NAS、百度网盘和媒体巡检结果。退出页面或切到后台后需重新验证。"
                    else "仅管理员可查看和恢复各账号已删除的记录。此处独立登录，退出页面或进入后台后需重新验证。")
                OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(), enabled = !busy,
                    label = { Text("管理员用户名或邮箱") }, singleLine = true)
                SecretField(password, "管理员密码", busy) { password = it }
                Button({ request(1) }, enabled = !busy && account.isNotBlank() && password.isNotEmpty()) {
                    Text("登录管理")
                }
            }
        } else if (backups) {
            health?.let { BackupStatus(it,session?.alertOwner(reader.currentOwner)) }
        } else result?.let { data ->
            if (data.total == 0) Text("回收站为空")
            else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TextButton({ request(page-1) }, enabled = !busy && page > 1) { Text("上一页") }
                    Text("第 $page 页 · 共 ${data.total} 条")
                    TextButton({ request(page+1) }, enabled = !busy && page*20 < data.total) { Text("下一页") }
                }
                key(page) {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 20.dp)) {
                        items(data.rows, key = { it.id }) { row ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp)) {
                                    Text(row.label, color = MaterialTheme.colorScheme.primary)
                                    Text(row.excerpt.ifBlank { "记录 #${row.id}" }, Modifier.padding(vertical = 6.dp))
                                    TextButton({ selected = row }, enabled = !busy) { Text("恢复记录") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
