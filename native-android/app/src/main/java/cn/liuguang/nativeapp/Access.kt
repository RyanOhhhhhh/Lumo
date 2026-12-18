package cn.liuguang.nativeapp

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

internal enum class Verification { ENABLE, DISABLE, ENTER, OFFLINE }

internal class Privacy(private val prefs: SharedPreferences) {
    var enabled by mutableStateOf(prefs.getBoolean("enabled", false))
        private set
    var locked by mutableStateOf(enabled)
        private set
    var pending: Verification? = null
    fun background() { if (enabled) locked = true }
    fun success(): Verification? {
        val action = pending ?: return null
        pending = null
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
            FilledIconButton(
                onClick = unlock,
                modifier = Modifier.size(84.dp).semantics { contentDescription = "解锁留光" }
            ) {
                FingerprintMark()
            }
            Spacer(Modifier.height(12.dp))
            Text("轻触解锁", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun FingerprintMark() {
    val ink = LocalContentColor.current
    androidx.compose.foundation.Canvas(Modifier.size(46.dp)) {
        val u = size.minDimension / 48f
        val ridges = Path().apply {
            moveTo(12*u, 8*u)
            cubicTo(19*u, 2*u, 29*u, 2*u, 36*u, 8*u)
            moveTo(5*u, 23*u)
            cubicTo(9*u, 5*u, 39*u, 5*u, 43*u, 23*u)
            moveTo(7*u, 35*u)
            cubicTo(11*u, 31*u, 8*u, 24*u, 14*u, 19*u)
            cubicTo(22*u, 12*u, 37*u, 16*u, 37*u, 28*u)
            cubicTo(37*u, 31*u, 39*u, 33*u, 41*u, 34*u)
            moveTo(13*u, 40*u)
            cubicTo(20*u, 32*u, 13*u, 22*u, 24*u, 22*u)
            cubicTo(34*u, 22*u, 27*u, 34*u, 37*u, 39*u)
            moveTo(19*u, 44*u)
            cubicTo(22*u, 40*u, 24*u, 35*u, 24*u, 28*u)
            moveTo(26*u, 39*u)
            quadraticTo(28*u, 42*u, 30*u, 44*u)
        }
        drawPath(ridges, ink, style = Stroke(2.5f*u, cap = StrokeCap.Round))
    }
}

internal const val QUICK_NOTE = "cn.liuguang.nativeapp.WRITE_NOTE"
internal data class Incoming(val photos: List<Uri>, val owner: Long?)

@Suppress("DEPRECATION")
internal fun incoming(intent: Intent, owner: Long?): Incoming? {
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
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
internal fun IncomingPrompt(request: Incoming, name: String, editor: Editor, done: () -> Unit) {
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
