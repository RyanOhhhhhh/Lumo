package cn.liuguang.nativeapp

import android.widget.Toast
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import java.io.File

internal const val MOTION_HINT = "「选照片」连接相机文件夹后，带实况标记的照片会自动包含视频和声音。"

@Composable
internal fun hasMotion(file: File): Boolean = produceState(false, file) {
    value = withContext(Dispatchers.IO) { runCatching { motionOffset(file) != null }.getOrDefault(false) }
}.value

@Composable
internal fun MotionButton(id: Any, temporary: Boolean = false, library: MotionLibrary? = null,
    offline: Boolean = false, held: Boolean = false, load: suspend () -> File) = key(id) {
    val photoId = id as? Photo
    val known = if (photoId != null && library != null) library.known(photoId) else false
    val available by produceState(false, library, photoId, offline) {
        if (offline && library != null && photoId != null)
            value = withContext(Dispatchers.IO) { library.cached(photoId) }
    }
    val play = requireNotNull(LocalPlayback.current)
    if (!held) {
        if (!offline || available) TextButton({ play.playing = true }) {
            Text(if (known || available) "播放实况" else if (temporary) "查实况" else "播放", color = Color.White)
        }
    } else {
        MotionLayer(play,photoId,library,temporary,offline,crop=false,loop=true,load=load)
    }
}

@Composable
internal fun MotionLayer(play: InlinePlayback,photoId: Photo?,library: MotionLibrary?,
    temporary: Boolean,offline: Boolean,crop: Boolean,loop: Boolean,load: suspend () -> File) {
    val context = LocalContext.current
    var movie by remember { mutableStateOf<File?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        var source: File? = null
        var target: File? = null
        try {
            val hit = withContext(Dispatchers.IO) {
                if (library == null || photoId == null) return@withContext false
                val tmp = File.createTempFile("motion-", ".mp4", context.cacheDir)
                target = tmp
                if (library.copyForPlayback(photoId,tmp)) true else {
                    tmp.delete()
                    target = null
                    false
                }
            }
            if (!hit && offline) throw java.io.IOException()
            if (!hit) source = load()
            if (!hit) withContext(Dispatchers.IO) {
                val photo = requireNotNull(source)
                val offset = motionOffset(photo) ?: return@withContext
                val clip = File.createTempFile("motion-", ".mp4", context.cacheDir)
                target = clip
                photo.inputStream().use { stream ->
                    stream.channel.position(offset)
                    clip.outputStream().use { output -> stream.copyTo(output) }
                }
                ensureActive()
                if (photoId != null && library != null) runCatching {
                    if (playableContainer(clip)) library.store(photoId,clip)
                    else library.mark(photoId.storyId, photoId.id)
                }
            }
            if (target == null) {
                if (photoId != null && library != null) library.recordCheck(photoId,false)
                Toast.makeText(context, "未检测到可播放的实况片段", Toast.LENGTH_SHORT).show()
            } else {
                if (temporary) source?.delete()
                movie = target
                awaitCancellation()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(context, "无法读取实况，请联网后重试", Toast.LENGTH_SHORT).show()
        } finally {
            movie = null
            target?.delete()
            if (temporary) source?.delete()
            loading = false
            play.stop()
        }
    }
    movie?.let { InlineClip(it,play,crop,loop) }
    if (loading && !play.ready) CircularProgressIndicator(color = Color.White,modifier = Modifier.size(28.dp))
}
