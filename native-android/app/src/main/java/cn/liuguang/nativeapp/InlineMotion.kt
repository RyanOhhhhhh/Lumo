package cn.liuguang.nativeapp

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.io.File

internal class InlinePlayback {
    var playing by mutableStateOf(false)
    var muted by mutableStateOf(true)
    var ready by mutableStateOf(false)
    fun stop() {
        playing = false
        muted = true
        ready = false
    }
}

internal val LocalPlayback = staticCompositionLocalOf<InlinePlayback?> { null }

@Composable
internal fun PlaybackActions(play: InlinePlayback) {
    if (play.ready) TextButton({ play.muted = !play.muted }) {
        Text(if (play.muted) "开启声音" else "静音",color = Color.White)
    }
    TextButton({ play.stop() }) { Text("停止",color = Color.White) }
}

// TextureView follows Compose clipping and transforms, including rounded tiles and pager zoom.
@Composable
internal fun InlineClip(file: File, play: InlinePlayback, crop: Boolean, loop: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val texture = remember(file) { TextureView(context).apply { isOpaque = false; alpha = 0f } }
    var player by remember(file) { mutableStateOf<MediaPlayer?>(null) }
    val muted = play.muted
    LaunchedEffect(player,loop) { player?.isLooping = loop }
    LaunchedEffect(player,muted) {
        val level = if (muted) 0f else 1f
        player?.setVolume(level,level)
    }
    DisposableEffect(texture) {
        var active: MediaPlayer? = null
        fun release() {
            player = null
            active?.release()
            active = null
            texture.alpha = 0f
        }
        fun fail() {
            release()
            play.stop()
            Toast.makeText(context,"设备无法播放这段实况",Toast.LENGTH_SHORT).show()
        }
        fun resize(mp: MediaPlayer) {
            val w = texture.width.toFloat()
            val h = texture.height.toFloat()
            if (w <= 0 || h <= 0 || mp.videoWidth <= 0 || mp.videoHeight <= 0) return
            val x = w / mp.videoWidth
            val y = h / mp.videoHeight
            val factor = if (crop) maxOf(x,y) else minOf(x,y)
            texture.setTransform(Matrix().apply { setScale(factor/x,factor/y,w/2,h/2) })
        }
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture,w: Int,h: Int) {
                try {
                    val mp = MediaPlayer()
                    active = mp
                    val output = Surface(surface)
                    try { mp.setSurface(output) } finally { output.release() }
                    mp.setDataSource(file.path)
                    mp.setOnErrorListener { p,_,_ -> if (p == active) fail(); true }
                    mp.setOnPreparedListener { p ->
                        if (active == p) try {
                            resize(p)
                            p.isLooping = loop
                            p.setVolume(0f,0f)
                            player = p
                            p.start()
                        } catch (_: IllegalStateException) { fail() }
                    }
                    mp.setOnInfoListener { p,what,_ ->
                        if (active == p && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                            texture.alpha = 1f
                            play.ready = true
                        }
                        false
                    }
                    mp.setOnCompletionListener { if (active == it) play.stop() }
                    mp.prepareAsync()
                } catch (_: Exception) { fail() }
            }
            override fun onSurfaceTextureSizeChanged(s: SurfaceTexture,w: Int,h: Int) { player?.let { resize(it) } }
            override fun onSurfaceTextureUpdated(s: SurfaceTexture) = Unit
            override fun onSurfaceTextureDestroyed(s: SurfaceTexture): Boolean { release(); return true }
        }
        texture.surfaceTextureListener = listener
        texture.surfaceTexture?.let { listener.onSurfaceTextureAvailable(it,texture.width,texture.height) }
        onDispose { texture.surfaceTextureListener = null; release() }
    }
    AndroidView(factory = { texture },modifier = Modifier.fillMaxSize())
}

@Composable
internal fun StopOnBackground(play: InlinePlayback) {
    LifecycleResumeEffect(play) { onPauseOrDispose { play.stop() } }
}
