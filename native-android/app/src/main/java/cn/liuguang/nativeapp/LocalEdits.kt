package cn.liuguang.nativeapp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal data class LocalEdit(
    val base: String, val text: String, val place: String, val time: LocalDateTime, val mood: String?
) {
    fun encode() = JSONObject().put("base",base).put("text",text).put("place",place)
        .put("time",time.toString()).put("mood",mood).toString()
    companion object {
        fun decode(raw: String): LocalEdit {
            val json = JSONObject(raw)
            return LocalEdit(json.getString("base"),json.getString("text"),json.getString("place"),
                LocalDateTime.parse(json.getString("time")),if (json.isNull("mood")) null else json.getString("mood"))
        }
    }
}

// Offline modifications never replace the confirmed Room snapshot. Submit after reviewing online.
internal class LocalEdits(context: Context, owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-edits",0)
    var ids by mutableStateOf(prefs.all.keys.mapNotNull { it.toLongOrNull() }.toSet())
        private set
    fun read(id: Long) = prefs.getString(id.toString(),null)?.let(LocalEdit::decode)
    suspend fun save(id: Long, value: LocalEdit?) {
        withContext(Dispatchers.IO) {
            check(prefs.edit().putString(id.toString(),value?.encode()).commit())
        }
        ids = if (value == null) ids - id else ids + id
    }
}
