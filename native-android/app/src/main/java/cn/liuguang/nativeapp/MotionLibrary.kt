package cn.liuguang.nativeapp

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

internal class MotionLibrary(context: Context, user: Long, private val fixedLimit: Long? = null) {
    private val prefs = context.getSharedPreferences("$HOST-$user-motion", 0)
    private val dir = context.cacheDir.resolve("$HOST-$user-motion")
    private fun key(photo: Photo) = "${photo.storyId}-${photo.id}"
    private fun clip(photo: Photo) = dir.resolve(key(photo) + ".mp4")

    // Readers and upload workers can own separate library instances for the same account.
    companion object {
        private val filesLock = Any()
        val budgets = listOf(0, 32, 64, 128, 256)
    }
    val budgetMb get() = prefs.getInt("budgetMb", 64).takeIf { it in budgets } ?: 64
    private val limit get() = fixedLimit ?: budgetMb.toLong() * 1024 * 1024

    fun changeBudget(mb: Int) = synchronized(filesLock) {
        require(mb in budgets)
        check(prefs.edit().putInt("budgetMb", mb).commit())
        trim()
        check(clips().sumOf { it.length() } <= limit)
    }

    private fun trim() {
        val items = clips()
        var total = items.sumOf { it.length() }
        val cap = limit
        for (file in items.sortedBy { it.lastModified() }) {
            if (total <= cap && cap > 0) break
            val bytes = file.length()
            if (file.delete()) total -= bytes
        }
    }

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

    fun cached(photo: Photo) = clip(photo).length() > 0
    fun clips() = dir.listFiles()?.filter { it.extension == "mp4" }.orEmpty()
    fun clear(): Unit = synchronized(filesLock) {
        for (file in clips()) check(file.delete() || !file.exists())
    }
    fun prune(ids: Set<String>): Unit = synchronized(filesLock) {
        for (file in clips()) if (file.nameWithoutExtension !in ids) file.delete()
    }
    fun copyCached(photo: Photo, target: File): Boolean = synchronized(filesLock) {
        val source = clip(photo)
        if (!source.isFile || source.length() !in 1..limit) return false
        source.copyTo(target, overwrite = true)
        source.setLastModified(System.currentTimeMillis())
        return true
    }
    fun copyForPlayback(photo: Photo, target: File): Boolean = synchronized(filesLock) {
        if (!copyCached(photo, target)) return false
        if (playableContainer(target)) return true
        clip(photo).delete()
        false
    }

    fun store(photo: Photo, source: File): Unit = synchronized(filesLock) {
        mark(photo.storyId, photo.id)
        if (source.length() !in 1..limit) return
        dir.mkdirs()
        val temp = File.createTempFile("part-", ".tmp", dir)
        try {
            source.copyTo(temp, overwrite = true)
            check(temp.renameTo(clip(photo)))
            trim()
        } finally { temp.delete() }
    }
}

@Composable
internal fun BoxScope.MotionBadge(reader: JournalReader, photo: Photo, crop: Boolean = true,
    enabled: Boolean = true, offline: Boolean = LocalPhotoOffline.current, signed: Links? = null,wall:Boolean=false) {
    if (!reader.motion.known(photo)) return
    val play = remember(reader,photo) { InlinePlayback() }
    var holding by remember(play) { mutableStateOf(false) }
    if (enabled) Box(Modifier.matchParentSize().pointerInput(play) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Leave taps and movement to the parent card or scrolling container.
            val cancelled = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val finger = awaitPointerEvent(PointerEventPass.Final).changes.singleOrNull() ?: break
                    if (finger.id != down.id || !finger.pressed ||
                        (finger.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        (finger.isConsumed && finger.position != finger.previousPosition)) break
                }
                true
            }
            if (cancelled == true) return@awaitEachGesture
            holding = true
            play.playing = true
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val finger = event.changes.firstOrNull { it.id == down.id } ?: break
                    finger.consume()
                    if (!finger.pressed || event.changes.size != 1) break
                }
            } finally {
                holding = false
                play.stop()
            }
        }
    })
    if (enabled && play.playing) {
        StopOnBackground(play)
        DisposableEffect(play) {
            reader.motion.inline?.stop()
            reader.motion.inline = play
            onDispose { if (reader.motion.inline === play) reader.motion.inline = null }
        }
        Box(Modifier.matchParentSize(),contentAlignment = Alignment.Center) {
            MotionLayer(play,photo,reader.motion,true,offline,crop,loop=holding) {
                val link = signed ?: reader.photoLinks(photo.id) ?: reader.detail(photo.storyId).links.getValue(photo.id)
                reader.originalFile(photo,link).file
            }
        }
    }
    val badge = Modifier.align(if(wall) Alignment.TopStart else Alignment.BottomStart).padding(5.dp)
    Text(if (holding) "松开停止" else if (play.playing && enabled) "停止" else "实况",
        badge.background(Color.Black.copy(alpha=.64f),CircleShape)
            .then(if (enabled) Modifier.clickable(onClickLabel = if (play.playing) "停止" else "原位播放实况") {
                if (play.playing) play.stop() else play.playing = true
            } else Modifier).padding(horizontal=if(wall) 6.dp else 9.dp,vertical=if(wall) 4.dp else 6.dp),
        color=Color.White,style=MaterialTheme.typography.labelSmall)
}

internal val LocalPhotoOffline = compositionLocalOf { false }
