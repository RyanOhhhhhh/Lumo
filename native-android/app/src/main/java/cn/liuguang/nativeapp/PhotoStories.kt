package cn.liuguang.nativeapp

import android.content.Context
import android.util.AtomicFile
import java.io.File
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class StoryLine(val text: String, val date: LocalDate = LocalDate.now(),
                              val id: String = UUID.randomUUID().toString()) {
    init { require(text.isNotBlank() && text.length <= 3000) }
    fun json() = JSONObject().put("date",date.toString()).put("id",id).put("text",text)
    companion object {
        fun read(o: JSONObject) = StoryLine(o.getString("text"), LocalDate.parse(o.getString("date")),o.getString("id"))
    }
}

internal data class PhotoStory(val caption: StoryLine? = null, val notes: List<StoryLine> = emptyList()) {
    val empty get() = caption == null && notes.isEmpty()
    fun replace(previous: StoryLine?, content: String, description: Boolean): PhotoStory {
        val line = previous?.copy(text=content.trim()) ?: StoryLine(content.trim())
        return when {
            description -> copy(caption=line)
            previous == null -> copy(notes=listOf(line)+notes)
            else -> copy(notes=notes.map { if (it.id == previous.id) line else it })
        }
    }
    fun remove(line: StoryLine) = if (caption?.id == line.id) copy(caption=null)
        else copy(notes=notes.filterNot { it.id == line.id })
    fun encode() = JSONObject().put("caption",caption?.json()).put("notes",
        JSONArray(notes.map { it.json() })).toString()
    fun export() = buildString {
        appendLine("留光 · 照片故事")
        caption?.let { appendLine("\n描述 · ${it.date}"); appendLine(it.text) }
        for (note in notes.asReversed()) {
            appendLine("\n补记 · ${note.date}")
            appendLine(note.text)
        }
    }
    companion object {
        fun read(text: String): PhotoStory {
            val o = JSONObject(text)
            val notes = o.getJSONArray("notes")
            return PhotoStory(o.optJSONObject("caption")?.let { StoryLine.read(it) },
                List(notes.length()) { StoryLine.read(notes.getJSONObject(it)) })
        }
    }
}

// Stable across reordering. Check thumbnail content as SQLite can reuse deleted media IDs.
internal fun storyKey(photo: Photo, thumb: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(thumb)
        .joinToString("") { "%02x".format(it) }
    return "${photo.storyId}-${photo.id}-$digest"
}

internal class PhotoStories(context: Context, user: Long) {
    private val dir = File(context.noBackupFilesDir,"$HOST-$user-photo-stories")
    private fun file(key: String): AtomicFile {
        require(key.matches(Regex("[0-9]+-[0-9]+-[a-f0-9]{64}")))
        return AtomicFile(File(dir,"$key.json"))
    }
    private val prefs = context.getSharedPreferences("$HOST-$user-story-sync",0)
    var enabled by mutableStateOf(prefs.getBoolean("enabled",false))
        private set
    var revision by mutableIntStateOf(0)
        private set
    var refreshed by mutableIntStateOf(0)
        private set
    var status by mutableStateOf("")
        private set
    var conflicts by mutableStateOf<Map<String,StoryCopy>>(emptyMap())
        private set
    private val syncLock = Mutex()

    fun enable(value: Boolean) {
        prefs.edit().putBoolean("enabled",value).apply()
        enabled=value
        conflicts=emptyMap()
        status=""
        revision++
    }
    fun retry() { revision++ }

    suspend fun load(key: String): PhotoStory = withContext(Dispatchers.IO) { read(key).story }

    @Synchronized private fun read(key: String): StoryCopy {
        val file = file(key)
        if (!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists()) return StoryCopy()
        val text = file.readFully().decodeToString()
        val obj = JSONObject(text)
        // 0.57 saved plain stories. Treat each of those as an unsubmitted local edit.
        return StoryCopy(PhotoStory.read(text),obj.optString("version",""),obj.optBoolean("pending",true))
    }
    suspend fun save(key: String, current: PhotoStory, next: PhotoStory) {
        withContext(Dispatchers.IO) {
            val stored = read(key)
            check(stored.story == current)
            write(key,stored,stored.copy(story=next,pending=true))
        }
        if (enabled) status="本机已保存，等待同步"
        revision++
    }
    @Synchronized private fun write(key: String, expected: StoryCopy, next: StoryCopy) {
        check(read(key)==expected)
        val file = file(key)
        if (next.story.empty && next.version.isEmpty() && !enabled) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        check(dir.isDirectory || dir.mkdirs())
        val bytes = JSONObject(next.story.encode()).put("version",next.version)
            .put("pending",next.pending).toString().toByteArray()
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        check(read(key)==next)
    }
    suspend fun resolve(key: String, current: PhotoStory, other: StoryCopy, choice: PhotoStory) {
        check(enabled && conflicts[key] == other)
        withContext(Dispatchers.IO) {
            val local = read(key)
            check(local.story==current)
            write(key,local,StoryCopy(choice,other.version,choice!=other.story))
        }
        conflicts=conflicts-key
        refreshed++
        revision++
    }

    suspend fun sync(entries: List<Entry>, index: () -> Map<String,String>, get: (Long) -> JSONObject,
                     put: (Long,JSONObject) -> String) = syncLock.withLock {
        if (!enabled) return@withLock
        status="正在同步照片故事…"
        try {
            val visible = entries.flatMap { it.photos }.associateBy { it.albumKey }
            val remote = withContext(Dispatchers.IO) { index() }
            val local = withContext(Dispatchers.IO) {
                dir.listFiles().orEmpty().mapNotNull { file ->
                    val key = file.name.removeSuffix(".bak").removeSuffix(".json")
                    key.takeIf { it.matches(Regex("[0-9]+-[0-9]+-[a-f0-9]{64}")) }
                }.distinct().groupBy { it.substringBeforeLast('-') }
            }
            var failed=0
            val collisions=mutableMapOf<String,StoryCopy>()
            for (ref in (local.keys+remote.keys)) {
                val photo = visible[ref] ?: continue
                currentCoroutineContext().ensureActive()
                if (!enabled) return@withLock
                try {
                    val keys = local[ref].orEmpty()
                    val key = keys.singleOrNull()
                    val copy = key?.let { withContext(Dispatchers.IO) { read(it) } }
                    if (copy != null && !copy.pending && copy.version == remote[ref].orEmpty()) continue
                    val wire = withContext(Dispatchers.IO) { get(photo.id) }
                    val target = wire.getString("key")
                    require(target.substringBeforeLast('-') == ref)
                    val server = StoryCopy(PhotoStory.read(wire.getJSONObject("story").toString()),wire.getString("revision"))
                    val mine = withContext(Dispatchers.IO) { read(target) }
                    if (keys.any { it != target }) failed++
                    if (!enabled) return@withLock
                    val next = when {
                        mine.story == server.story -> server
                        !mine.pending && server.version.isNotEmpty() -> server
                        mine.version != server.version -> {
                            collisions[target]=server
                            continue
                        }
                        mine.pending -> {
                            val body = JSONObject().put("key",target).put("revision",mine.version)
                                .put("story",JSONObject(mine.story.encode()))
                            val token = withContext(Dispatchers.IO) { put(photo.id,body) }
                            mine.copy(version=token,pending=false)
                        }
                        else -> continue
                    }
                    if (mine != next) {
                        withContext(Dispatchers.IO) { write(target,mine,next) }
                        if (mine.story != next.story) refreshed++
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    if (e is ApiFailure && e.status == 401) throw e
                    failed++
                }
            }
            conflicts=collisions
            status=when {
                failed>0 -> "$failed 张未完成同步，请检查网络和照片后重试。"
                collisions.isNotEmpty() -> "${collisions.size} 张有冲突，可在存储与导出中比较版本。"
                else -> "照片故事已同步"
            }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            status="暂未同步，请检查网络后重试。"
            throw e
        }
    }
}

internal data class StoryCopy(val story: PhotoStory=PhotoStory(),val version: String="",val pending: Boolean=false)

internal fun combineStories(local: PhotoStory, remote: PhotoStory): PhotoStory {
    val caption = local.caption ?: remote.caption
    val lines = mutableListOf<StoryLine>()
    val ids = mutableSetOf<String>()
    if (caption != null) ids.add(caption.id)
    for (line in local.notes + listOfNotNull(remote.caption) + remote.notes) {
        if (line == caption || line in lines) continue
        lines.add(if (ids.add(line.id)) line else line.copy(id=UUID.randomUUID().toString()))
    }
    return PhotoStory(caption,lines.sortedByDescending { it.date })
}
