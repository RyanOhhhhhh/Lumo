package cn.liuguang.nativeapp

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    suspend fun load(key: String): PhotoStory = withContext(Dispatchers.IO) { read(key) }
    @Synchronized private fun read(key: String): PhotoStory {
        val file = file(key)
        return if ((file.baseFile.exists() || File(file.baseFile.path + ".bak").exists())) PhotoStory.read(file.readFully().decodeToString()) else PhotoStory()
    }
    suspend fun save(key: String, current: PhotoStory, next: PhotoStory) = withContext(Dispatchers.IO) {
        write(key,current,next)
    }
    @Synchronized private fun write(key: String, current: PhotoStory, next: PhotoStory) {
        check(read(key) == current)
        val file = file(key)
        if (next.empty) {
            file.delete()
            check(!(file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()))
        } else {
            check(dir.isDirectory || dir.mkdirs())
            val stream = file.startWrite()
            try {
                stream.write(next.encode().toByteArray())
                file.finishWrite(stream)
            } catch (e: Exception) {
                file.failWrite(stream)
                throw e
            }
            check(read(key) == next)
        }
    }
}
