package cn.liuguang.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*

internal class MotionLibrary(context: Context, user: Long, private val limit: Long = 64L * 1024 * 1024) {
    private val prefs = context.getSharedPreferences("$HOST-$user-motion", 0)
    private val dir = context.cacheDir.resolve("$HOST-$user-motion")
    private fun key(photo: Photo) = "${photo.storyId}-${photo.id}"
    private fun clip(photo: Photo) = dir.resolve(key(photo) + ".mp4")

    var auto: Boolean
        get() = prefs.getBoolean("auto",false)
        set(value) { prefs.edit().putBoolean("auto",value).apply() }

    fun checked(photo: Photo): Boolean? {
        val name = key(photo)
        return if (prefs.contains(name)) prefs.getBoolean(name,false) else null
    }

    fun recordCheck(photo: Photo, found: Boolean) {
        if (found || checked(photo) != true) prefs.edit().putBoolean(key(photo),found).apply()
    }

    var inline by mutableStateOf<InlinePlayback?>(null)
    fun mark(story: Long, id: Long) {
        prefs.edit().putBoolean("$story-$id", true).apply()
    }

    @Composable
    fun known(photo: Photo): Boolean {
        val name = key(photo)
        return produceState(false, this, name) {
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
                if (changed == name) value = prefs.getBoolean(name, false)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            try {
                value = withContext(Dispatchers.IO) { prefs.getBoolean(name, false) }
                awaitCancellation()
            } finally { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }.value
    }

    @Composable
    fun detected(): Set<String> = produceState(emptySet<String>(),this) {
        val changes = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changes.trySend(Unit) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            changes.trySend(Unit)
            for (event in changes) value = withContext(Dispatchers.IO) {
                prefs.all.filter { (name,found) -> '-' in name && found == true }.keys.toSet()
            }
        } finally { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }.value

    fun synced() { prefs.edit().putLong("sync",System.currentTimeMillis()).apply() }
    suspend fun lastSync() = withContext(Dispatchers.IO) {
        prefs.getLong("sync",0L).takeIf { it > 0 }?.let {
            java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(it))
        }
    }

    fun cached(photo: Photo) = clip(photo).isFile
    fun clips() = dir.listFiles()?.filter { it.extension == "mp4" }.orEmpty()
    @Synchronized fun clear() {
        for (file in clips()) check(file.delete() || !file.exists())
    }
    @Synchronized fun prune(ids: Set<String>) {
        for (file in clips()) if (file.nameWithoutExtension !in ids) file.delete()
    }
    @Synchronized fun copyCached(photo: Photo, target: File): Boolean {
        val source = clip(photo)
        if (!source.isFile) return false
        source.copyTo(target, overwrite = true)
        source.setLastModified(System.currentTimeMillis())
        return true
    }
    @Synchronized fun store(photo: Photo, source: File) {
        mark(photo.storyId, photo.id)
        if (source.length() !in 1..limit) return
        dir.mkdirs()
        val temp = File.createTempFile("part-", ".tmp", dir)
        try {
            source.copyTo(temp, overwrite = true)
            check(temp.renameTo(clip(photo)))
            val items = clips()
            var total = items.sumOf { it.length() }
            for (file in items.sortedBy { it.lastModified() }) {
                if (total <= limit) break
                val bytes = file.length()
                if (file.delete()) total -= bytes
            }
        } finally { temp.delete() }
    }
}

@Composable
internal fun BoxScope.MotionBadge(reader: JournalReader, photo: Photo, crop: Boolean = true,
    enabled: Boolean = true, offline: Boolean = LocalPhotoOffline.current, signed: Links? = null) {
    if (!reader.motion.known(photo)) return
    val play = remember(reader,photo) { InlinePlayback() }
    if (enabled && play.playing) {
        StopOnBackground(play)
        DisposableEffect(play) {
            reader.motion.inline?.stop()
            reader.motion.inline = play
            onDispose { if (reader.motion.inline === play) reader.motion.inline = null }
        }
        Box(Modifier.matchParentSize(),contentAlignment = Alignment.Center) {
            MotionLayer(play,photo,reader.motion,true,offline,crop,loop=false) {
                val link = signed ?: reader.photoLinks(photo.id) ?: reader.detail(photo.storyId).links.getValue(photo.id)
                reader.originalFile(photo,link).file
            }
        }
    }
    val badge = Modifier.align(Alignment.BottomStart).padding(5.dp)
    Text(if (play.playing && enabled) "停止" else "实况",
        badge.background(Color.Black.copy(alpha=.64f),CircleShape)
            .then(if (enabled) Modifier.clickable(onClickLabel = if (play.playing) "停止" else "原位播放实况") {
                if (play.playing) play.stop() else play.playing = true
            } else Modifier).padding(horizontal=9.dp,vertical=6.dp),
        color=Color.White,style=MaterialTheme.typography.labelSmall)
}

internal val LocalPhotoOffline = compositionLocalOf { false }
