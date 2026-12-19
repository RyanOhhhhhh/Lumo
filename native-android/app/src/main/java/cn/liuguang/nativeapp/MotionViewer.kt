package cn.liuguang.nativeapp

import android.widget.Toast
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.*
import java.io.File

internal const val MOTION_HINT = "照片和实况可混选。若实况变成静态图，用「选文件」同时选同名 JPG 和 MP4。原图含视频和声音。"

@Composable
internal fun hasMotion(file: File): Boolean = produceState(false, file) {
    value = withContext(Dispatchers.IO) { runCatching { motionOffset(file) != null }.getOrDefault(false) }
}.value

@Composable
internal fun MotionButton(id: Any, temporary: Boolean = false, load: suspend () -> File) = key(id) {
    val context = LocalContext.current
    var requested by remember { mutableStateOf(false) }
    var movie by remember { mutableStateOf<File?>(null) }
    var still by remember { mutableStateOf(false) }
    if (requested) LaunchedEffect(Unit) {
        var source: File? = null
        var target: File? = null
        try {
            source = load()
            val photo = requireNotNull(source)
            withContext(Dispatchers.IO) {
                val offset = motionOffset(photo) ?: return@withContext
                val clip = File.createTempFile("motion-", ".mp4", context.cacheDir)
                target = clip
                photo.inputStream().use { stream ->
                    stream.channel.position(offset)
                    clip.outputStream().use { output -> stream.copyTo(output) }
                }
            }
            if (target == null) {
                still = true
                Toast.makeText(context, "未检测到可播放的实况片段", Toast.LENGTH_SHORT).show()
            } else {
                if (temporary) source.delete()
                movie = target
                awaitCancellation()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toast.makeText(context, "无法读取原图，请联网后重试", Toast.LENGTH_SHORT).show()
        } finally {
            movie = null
            target?.delete()
            if (temporary) source?.delete()
            requested = false
        }
    }
    if (!still) TextButton({ requested = !requested }) {
        Text(if (requested) "取消" else if (temporary) "查实况" else "播放", color = Color.White)
    }
    movie?.let { file ->
        Dialog({ requested = false }) {
            var muted by remember { mutableStateOf(true) }
            var started by remember { mutableStateOf(false) }
            var player by remember { mutableStateOf<android.media.MediaPlayer?>(null) }
            var view by remember { mutableStateOf<VideoView?>(null) }
            DisposableEffect(Unit) { onDispose { view?.stopPlayback() } }
            Column(Modifier.background(Color.Black), horizontalAlignment = Alignment.CenterHorizontally) {
                AndroidView(modifier = Modifier.weight(1f, fill = false), factory = { ctx ->
                    VideoView(ctx).apply {
                        view = this
                        setOnInfoListener { _, what, _ ->
                            if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) started = true
                            false
                        }
                        setOnPreparedListener { mp ->
                            player = mp
                            val level = if (muted) 0f else 1f
                            mp.setVolume(level,level)
                            mp.isLooping = true
                            start()
                        }
                        setOnErrorListener { _,_,_ ->
                            Toast.makeText(ctx, "设备无法播放这段实况", Toast.LENGTH_SHORT).show()
                            requested = false
                            true
                        }
                        setVideoPath(file.path)
                    }
                })
                Row {
                    if (player == null) Text("准备播放…", color = Color.White)
                    if (started && player != null) TextButton({
                        muted = !muted
                        val volume = if (muted) 0f else 1f
                        player?.setVolume(volume, volume)
                    }) { Text(if (muted) "开启声音" else "静音", color = Color.White) }
                    TextButton({ requested = false }) { Text("关闭", color = Color.White) }
                }
            }
        }
    }
}
