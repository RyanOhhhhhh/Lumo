package cn.liuguang.nativeapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

// Local content and the server stamp must agree even if a detail update or a crash
// separated the Room transaction from writing preferences. Never persist signed URLs.
internal fun Entry.localStamp(): String {
    val s = story
    val fields = JSONArray().put(s.id).put(s.content).put(s.happenedAt).put(s.offset)
        .put(s.place ?: JSONObject.NULL).put(s.mood ?: JSONObject.NULL).put(s.edits)
        .put(s.lat ?: JSONObject.NULL).put(s.lng ?: JSONObject.NULL)
    for (p in photos.sortedBy { it.position }) fields.put(JSONArray()
        .put(p.id).put(p.storyId).put(p.position).put(p.width).put(p.height))
    val bytes = MessageDigest.getInstance("SHA-256").digest(fields.toString().toByteArray())
    return java.util.Base64.getEncoder().encodeToString(bytes)
}

internal class JournalManifest(context: Context, owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-manifest",0)

    fun reusable(rows: List<Entry>, cached: Set<Long>): Map<Long,RemoteEntry> {
        if (rows.size !in 1..20000 || prefs.all.isEmpty()) return emptyMap()
        val result = mutableMapOf<Long, RemoteEntry>()
        for (entry in rows) {
            val id = entry.story.id
            val value = prefs.getString(id.toString(),null) ?: continue
            if (entry.photos.any { it.id !in cached }) continue
            if (value.length > 64 && value.substring(64) == entry.localStamp())
                result[id] = RemoteEntry(entry,emptyMap(),value.take(64))
        }
        return result
    }

    fun save(rows: List<RemoteEntry>) {
        val edit = prefs.edit().clear()
        for (row in rows) if (row.stamp.length == 64) {
            edit.putString(row.entry.story.id.toString(),row.stamp + row.entry.localStamp())
        }
        edit.apply()
    }
}

internal fun mergeChanges(known: Map<Long, RemoteEntry>, delta: JSONObject): List<RemoteEntry>? {
    if (delta.getBoolean("full")) return null
    val keep = delta.getJSONArray("keep")
    val items = delta.getJSONArray("items")
    val result = linkedMapOf<Long, RemoteEntry>()
    for (i in 0 until keep.length()) {
        val id = keep.getLong(i)
        check(result.put(id,checkNotNull(known[id])) == null)
    }
    for (i in 0 until items.length()) {
        val row = parseEntry(items.getJSONObject(i))
        check(row.stamp.length == 64 && result.put(row.entry.story.id,row) == null)
    }
    check(result.size == delta.getInt("total"))
    val photos = mutableSetOf<Long>()
    check(result.values.all { row -> row.entry.photos.all { photos.add(it.id) } })
    return result.values.toList()
}
