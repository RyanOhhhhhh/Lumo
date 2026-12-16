package cn.liuguang.nativeapp

import java.time.*
import java.time.format.DateTimeFormatter
import org.json.JSONObject

internal fun List<Entry>.search(query: String): List<Entry> {
    if (query.isBlank()) return emptyList()
    val words = query.trim().split(Regex("\\s+"))
    return filter { entry ->
        val story = entry.story
        val fields = listOfNotNull(story.content, story.place, story.mood?.moodLabel(), entry.localTime.toLocalDate().toString())
        words.all { word -> fields.any { it.contains(word, ignoreCase = true) } }
    }
}

internal val periods = linkedMapOf("daily" to "日", "weekly" to "周", "monthly" to "月", "yearly" to "年")
internal val reportZone = ZoneOffset.ofHours(8)
internal data class Summary(val id: Long, val title: String, val text: String, val stale: Boolean, val count: Int)

internal fun summary(json: JSONObject): Summary {
    val raw = json.getString("period_start")
    val instant = runCatching { OffsetDateTime.parse(raw).toInstant() }
        .getOrElse { LocalDateTime.parse(raw).toInstant(ZoneOffset.UTC) }
    val date = instant.atOffset(reportZone).toLocalDate()
    val title = when (json.getString("kind")) {
        "yearly" -> "${date.year} 年"
        "monthly" -> "${date.year} 年 ${date.monthValue} 月"
        "weekly" -> "$date 至 ${date.plusDays(6)}"
        else -> date.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日"))
    }
    val text = if (json.getString("status") == "done") json.optString("content_md").ifBlank { "暂无正文" }
        else "这份总结尚未生成成功"
    return Summary(json.getLong("id"), title, text, json.optBoolean("stale"), json.optInt("source_entry_count"))
}

internal fun ComposePrefs.diff(value: ComposePrefs) = JSONObject().apply {
    if (drafts != value.drafts) put("compose_draft", value.drafts)
    if (photoInfo != value.photoInfo) put("compose_use_photo_exif", value.photoInfo)
    if (locate != value.locate) put("compose_auto_location", value.locate)
    if (stay != value.stay) put("compose_after_save", if (value.stay) "stay" else "timeline")
}
