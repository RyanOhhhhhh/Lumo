package cn.liuguang.nativeapp

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoField
import org.json.JSONObject

@Entity
internal data class Story(
    @PrimaryKey val id: Long, val content: String, val happenedAt: String, val offset: Int,
    val place: String?, val mood: String?, val edits: Int, val lat: Double?, val lng: Double?
)

@Entity
internal data class Photo(
    @PrimaryKey val id: Long, val storyId: Long, val position: Int, val width: Int, val height: Int
)

internal data class Entry(val story: Story, val photos: List<Photo>) {
    // SQLite serializes UTC without a suffix. An explicit ISO offset already describes an instant.
    val localTime: LocalDateTime = DateTimeFormatter.ISO_DATE_TIME.parse(story.happenedAt) {
        val utc = if (it.isSupported(ChronoField.OFFSET_SECONDS)) OffsetDateTime.from(it).toInstant()
            else LocalDateTime.from(it).toInstant(ZoneOffset.UTC)
        LocalDateTime.ofInstant(utc, ZoneOffset.ofTotalSeconds(story.offset * 60))
    }
}

// Signed URLs are short-lived capabilities. Only Story and Photo go into Room.
internal data class Links(val thumb: String, val display: String, val original: String)
internal data class RemoteEntry(val entry: Entry, val links: Map<Long, Links>, val stamp: String = "")

private fun JSONObject.text(name: String): String? =
    if (isNull(name)) null else getString(name).trim().ifBlank { null }

internal fun parseEntry(json: JSONObject): RemoteEntry {
    require(json.optString("status", "normal") == "normal")
    val story = Story(
        json.getLong("id"), json.getString("content"), json.getString("happened_at"),
        json.getInt("happened_tz_offset"), json.text("place_name"), json.text("mood"),
        json.optInt("edit_count"), if (json.isNull("lat")) null else json.getDouble("lat"),
        if (json.isNull("lng")) null else json.getDouble("lng")
    )
    val links = mutableMapOf<Long, Links>()
    val media = json.getJSONArray("media")
    val photos = List(media.length()) { i ->
        val item = media.getJSONObject(i)
        val id = item.getLong("id")
        links[id] = Links(item.getString("thumb_url"), item.getString("display_url"), item.getString("original_url"))
        Photo(id, story.id, item.optInt("sort", i), item.getInt("width"), item.getInt("height"))
    }
    return RemoteEntry(Entry(story, photos.sortedBy { it.position }), links, json.optString("sync_stamp",""))
}

internal val moods = mapOf(
    "happy" to "😄 开心", "content" to "😊 满足", "excited" to "🤩 期待", "surprised" to "😲 惊喜",
    "moved" to "🥹 感动", "calm" to "😌 平静", "relaxed" to "🌿 放松", "focused" to "🎯 专注",
    "tired" to "😪 疲惫", "down" to "😔 有点丧", "annoyed" to "😤 烦躁", "angry" to "😠 生气",
    "speechless" to "😑 无语", "missing" to "🥺 想念"
)

internal fun String.moodLabel() = moods[lowercase()] ?: this

internal fun List<Entry>.chronological() = sortedWith(
    compareByDescending<Entry> { it.localTime }.thenByDescending { it.story.id }
)
