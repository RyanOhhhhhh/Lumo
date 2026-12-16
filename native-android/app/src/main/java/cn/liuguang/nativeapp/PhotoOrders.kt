package cn.liuguang.nativeapp

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray

// Device preferences hold IDs only. The server's positions stay untouched in Room.
internal class PhotoOrders(context: Context, userId: Long) {
    private val file = AtomicFile(context.noBackupFilesDir.resolve("$HOST-$userId-photo-order.json"))
    private val data by lazy {
        if (file.baseFile.exists()) runCatching {
            org.json.JSONObject(file.readFully().decodeToString())
        }.getOrNull() ?: org.json.JSONObject() else org.json.JSONObject()
    }

    @Synchronized fun applyTo(entry: Entry): Entry {
        val ids = data.optJSONArray(entry.story.id.toString()) ?: return entry
        val rank = (0 until ids.length()).associate { ids.getLong(it) to it }
        return entry.copy(photos = entry.photos.sortedBy { rank[it.id] ?: Int.MAX_VALUE })
    }

    @Synchronized fun save(id: Long, ids: List<Long>) {
        val key = id.toString()
        val next = org.json.JSONObject(data.toString()).put(key, JSONArray(ids))
        val stream = file.startWrite()
        try {
            stream.write(next.toString().toByteArray())
            file.finishWrite(stream)
            data.put(key, JSONArray(ids))
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
}
