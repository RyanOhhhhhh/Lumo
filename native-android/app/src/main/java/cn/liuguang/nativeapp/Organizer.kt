package cn.liuguang.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class Marks(val pinned: Boolean = false, val starred: Boolean = false,
    val tags: List<String> = emptyList()) {
    fun label() = (listOfNotNull(if (pinned) "置顶" else null, if (starred) "★ 收藏" else null) +
        tags.map { "#$it" }).joinToString("   ")
}

private fun JSONArray.strings() = List(length()) { getString(it) }

internal class Organizer(context: Context, owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-organize",0)
    private val lock = Mutex()
    private val dirty = mutableMapOf<Long, Set<String>>()
    var rows by mutableStateOf<Map<Long,Marks>>(emptyMap())
        private set
    var revision by mutableIntStateOf(0)
        private set

    init {
        rows = decode(JSONArray(prefs.getString("rows","[]")),true)
    }

    private fun decode(array: JSONArray, restore: Boolean = false) = buildMap {
        repeat(array.length()) {
            val obj = array.getJSONObject(it)
            val id = obj.getLong("id")
            put(id, Marks(obj.getBoolean("pinned"),obj.getBoolean("starred"),obj.getJSONArray("tags").strings()))
            if (restore) obj.optJSONArray("dirty")?.let { fields -> dirty[id] = fields.strings().toSet() }
        }
    }

    private fun encode(id: Long, partial: Boolean): JSONObject {
        val m = rows.getValue(id)
        val fields = dirty[id].orEmpty()
        return JSONObject().apply {
            put("id",id)
            if (!partial || "pinned" in fields) put("pinned",m.pinned)
            if (!partial || "starred" in fields) put("starred",m.starred)
            if (!partial || "tags" in fields) put("tags",JSONArray(m.tags))
            if (!partial && fields.isNotEmpty()) put("dirty",JSONArray(fields))
        }
    }

    private fun save() {
        prefs.edit { putString("rows",JSONArray(rows.keys.map { encode(it,false) }).toString()) }
    }

    fun change(ids: Set<Long>, field: String, enabled: Boolean, tag: String = ""): Boolean {
        val name = tag.trim()
        if (field == "tags" && (name.length !in 1..24 || name.any { it.isISOControl() ||
            it.category in setOf(CharCategory.FORMAT,CharCategory.LINE_SEPARATOR,CharCategory.PARAGRAPH_SEPARATOR) ||
            (it != ' ' && it.isWhitespace()) })) return false
        val updates = ids.associateWith { id ->
            val old = rows[id] ?: Marks()
            when (field) {
                "pinned" -> old.copy(pinned = enabled)
                "starred" -> old.copy(starred = enabled)
                "tags" -> old.copy(tags = if (enabled) (old.tags + name).distinct() else old.tags - name)
                else -> error("Unknown field")
            }
        }
        if (updates.values.any { it.tags.size > 20 }) return false
        ids.forEach { dirty[it] = dirty[it].orEmpty() + field }
        rows = rows + updates
        revision++
        save()
        return true
    }

    suspend fun sync(visible: Set<Long>, send: (JSONArray) -> JSONArray) = lock.withLock {
        if (visible.isEmpty()) return@withLock
        val version = revision
        val ids = dirty.keys.intersect(visible)
        val batches = ids.map { encode(it,true) }.chunked(200).ifEmpty { listOf(emptyList()) }
        val remote = withContext(Dispatchers.IO) {
            var result = JSONArray()
            for (batch in batches) result = send(JSONArray(batch))
            decode(result)
        }
        if (version == revision) {
            ids.forEach { dirty.remove(it) }
            rows = remote + rows.filterKeys { it in dirty }
            save()
        }
    }
}
