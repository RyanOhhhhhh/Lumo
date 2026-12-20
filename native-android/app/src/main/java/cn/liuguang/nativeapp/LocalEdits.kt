package cn.liuguang.nativeapp

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDateTime
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

internal enum class EditField(val label: String) {
    BODY("正文"), PLACE("地点名称"), TIME("记录时间"), MOOD("心情")
}

internal fun LocalEdit.display(field: EditField) = when (field) {
    EditField.BODY -> text
    EditField.PLACE -> place
    EditField.TIME -> time.toString().replace('T',' ')
    EditField.MOOD -> mood?.moodLabel().orEmpty()
}.ifBlank { "（空）" }

internal fun LocalEdit.differences(other: LocalEdit) = EditField.values().filter {
    when (it) {
        EditField.BODY -> text != other.text
        EditField.PLACE -> place != other.place
        EditField.TIME -> time != other.time
        EditField.MOOD -> mood != other.mood
    }
}

internal fun LocalEdit.resolve(latest: LocalEdit, useLocal: Map<EditField, Boolean>): LocalEdit {
    require(useLocal.keys.containsAll(differences(latest)))
    return latest.copy(
        text = if (useLocal[EditField.BODY] == true) text else latest.text,
        place = if (useLocal[EditField.PLACE] == true) place else latest.place,
        time = if (useLocal[EditField.TIME] == true) time else latest.time,
        mood = if (useLocal[EditField.MOOD] == true) mood else latest.mood
    )
}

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
