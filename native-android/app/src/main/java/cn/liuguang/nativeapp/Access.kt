package cn.liuguang.nativeapp

import kotlinx.coroutines.flow.first

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal enum class Verification { ENABLE, DISABLE, ENTER, OFFLINE }

internal class Privacy(private val prefs: SharedPreferences) {
    var enabled by mutableStateOf(prefs.getBoolean("enabled", false))
        private set
    var locked by mutableStateOf(enabled)
        private set
    var pending: Verification? = null
    // Deliberately process-local. A new task must authenticate even inside the grace period.
    private var leftAt: Long? = null
    fun background(now: Long = android.os.SystemClock.elapsedRealtime()) {
        if (enabled && !locked && leftAt == null) leftAt = now
    }
    fun foreground(now: Long = android.os.SystemClock.elapsedRealtime()) {
        val start = leftAt ?: return
        leftAt = null
        if (enabled && now - start !in 0L until 600_000L) locked = true
    }
    fun exit() {
        leftAt = null
        if (enabled) locked = true
    }
    fun success(): Verification? {
        val action = pending ?: return null
        pending = null
        if (action != Verification.OFFLINE) leftAt = null
        when (action) {
            Verification.ENABLE, Verification.DISABLE -> {
                enabled = action == Verification.ENABLE
                prefs.edit { putBoolean("enabled", enabled) }
                locked = false
            }
            Verification.ENTER -> locked = false
            Verification.OFFLINE -> Unit
        }
        return action
    }
}

internal val LocalPrivacy = compositionLocalOf<Pair<Boolean, () -> Unit>?> { null }

@Composable
internal fun PrivacyGate(unlock: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Lake(Modifier.widthIn(max = 480.dp).fillMaxWidth().aspectRatio(400f / 184))
            Text("留光已锁定", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(18.dp))
            Button(unlock) { Text("验证并解锁") }
        }
    }
}

internal const val QUICK_CAMERA = "cn.liuguang.nativeapp.QUICK_CAMERA"
internal const val QUICK_NOTE = "cn.liuguang.nativeapp.WRITE_NOTE"
internal data class Incoming(val photos: List<Uri>, val owner: Long?, val camera: Boolean = false)

@Suppress("DEPRECATION")
internal fun incoming(intent: Intent, owner: Long?): Incoming? {
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    if (intent.action == QUICK_CAMERA) return Incoming(emptyList(),owner,camera=true)
    if (intent.action == QUICK_NOTE) return Incoming(emptyList(), owner)
    if (intent.action !in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return null
    require(intent.type?.startsWith("image/") == true)
    val images = buildList {
        if (intent.action == Intent.ACTION_SEND) intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { add(it) }
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)?.let { addAll(it) }
        if (isEmpty()) intent.clipData?.let { clip ->
            require(clip.itemCount <= 20)
            repeat(clip.itemCount) { clip.getItemAt(it).uri?.let { uri -> add(uri) } }
        }
    }.distinct()
    require(images.size in 1..20 && images.all {
        it.scheme == "content" && !it.authority.isNullOrBlank() &&
            it.authority?.substringAfterLast('@') != BuildConfig.APPLICATION_ID + ".camera"
    })
    return Incoming(images, owner)
}

@Composable
internal fun IncomingPrompt(request: Incoming, name: String, editor: Editor, take: () -> Unit = {}, done: () -> Unit) {
    if (request.camera) {
        LaunchedEffect(request,editor) {
            if (request.owner != null && request.owner != editor.user) {
                done()
                return@LaunchedEffect
            }
            editor.open()
            snapshotFlow { editor.loading }.first { !it }
            done()
            if (editor.visible && editor.editable) take()
            else editor.notice = "当前草稿暂时无法拍照"
        }
        return
    }
    LaunchedEffect(request, editor) {
        if (request.owner != null && request.owner != editor.user) done()
        else if (request.photos.isEmpty()) {
            editor.open()
            done()
        }
    }
    if (request.photos.isEmpty() || (request.owner != null && request.owner != editor.user)) return
    var ready by remember(request) { mutableStateOf(false) }
    LaunchedEffect(ready, editor.loaded, editor.loading, editor.editable) {
        if (ready && !editor.loading) {
            if (editor.editable) editor.importPhotos(request.photos)
            else editor.notice = "暂时无法追加照片，处理完当前草稿后请重新分享"
            done()
        }
    }
    if (!ready) AlertDialog(onDismissRequest = done, title = { Text("收到 ${request.photos.size} 张照片") },
        text = { Text("添加到「$name」的草稿？已有文字和照片会保留，确认发布前不会上传照片。") },
        dismissButton = { TextButton(done) { Text("取消") } },
        confirmButton = { TextButton({ editor.open(); ready = true }, enabled = !editor.sending && !editor.importing) {
            Text("添加到草稿")
        } })
}
