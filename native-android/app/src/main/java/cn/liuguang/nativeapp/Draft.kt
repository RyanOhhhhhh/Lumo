package cn.liuguang.nativeapp

import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal data class Point(val lat: Double, val lng: Double) {
    init { require(lat in -90.0..90.0 && lng in -180.0..180.0) }
}

internal data class Place(val point: Point, val photoKey: String? = null, val label: String? = null,
                          val manual: Boolean = false, val automatic: Boolean = false)
internal data class Attachment(
    val key: String, val mime: String, val gps: Point? = null, val taken: LocalDateTime? = null
) {
    init { require(UUID.fromString(key).toString() == key) }
    fun file(directory: File) = File(directory, key)
}

internal data class ComposePrefs(
    val drafts: Boolean = true, val photoInfo: Boolean = true,
    val locate: Boolean = false, val stay: Boolean = false
)

internal data class Draft(
    val key: String = UUID.randomUUID().toString(),
    val text: String = "",
    val mood: String? = null,
    val time: LocalDateTime? = null,
    val place: Place? = null,
    val photos: List<Attachment> = emptyList(),
    // Freeze the request before the first network call, even if its response is lost.
    val offset: Int? = null,
    val entryId: Long? = null,
    val uploaded: Int = 0,
    val skipPhotoLocation: Boolean = false
) {
    fun orderedPlace(enabled: Boolean): Place? {
        if (started) return place
        val existing = place?.takeIf { p -> p.photoKey == null || photos.any { it.key == p.photoKey } }
        if (existing != null && !existing.automatic) return existing
        if (!enabled || skipPhotoLocation) return existing?.takeIf { it.photoKey == null }
        val first = photos.firstOrNull { it.gps != null } ?: return existing?.takeIf { it.photoKey == null }
        return existing?.takeIf { it.photoKey == first.key }
            ?: Place(requireNotNull(first.gps), first.key, automatic = true)
    }

    val started get() = offset != null
    val publishable get() = text.isNotBlank() || photos.isNotEmpty()
    val hasChanges get() = publishable || mood != null || time != null || place != null

    fun forQueue(): Draft = if (started) this else copy(time = time ?: LocalDateTime.now().withNano(0)).start()

    fun start(zone: ZoneId = ZoneId.systemDefault()): Draft {
        require(publishable)
        if (started) return this
        val local = time ?: LocalDateTime.now(zone)
        return copy(offset = local.atZone(zone).offset.totalSeconds / 60)
    }

    fun payload(): JSONObject = JSONObject().apply {
        put("content", text.trim())
        put("tz_offset_minutes", requireNotNull(offset))
        time?.let { put("happened_at", it.toString()) }
        mood?.let { put("mood", it) }
        place?.let {
            put("lat", it.point.lat)
            put("lng", it.point.lng)
            put("coord_system", "wgs84")
            put("place_name", it.label)
        }
    }

    fun encode(): String = JSONObject().apply {
        put("key", key)
        put("text", text)
        put("mood", mood)
        put("time", time?.toString())
        put("offset", offset)
        put("entry", entryId)
        put("uploaded", uploaded)
        put("skipPhotoLocation", skipPhotoLocation)
        place?.let { put("place", pointJson(it.point).put("photo", it.photoKey).put("label", it.label)
            .put("manual", it.manual).put("automatic", it.automatic)) }
        put("photos", JSONArray().apply {
            photos.forEach { photo ->
                put(JSONObject().put("key", photo.key).put("mime", photo.mime)
                    .put("gps", photo.gps?.let(::pointJson)).put("taken", photo.taken?.toString()))
            }
        })
    }.toString()

    companion object {
        private fun pointJson(p: Point) = JSONObject().put("lat", p.lat).put("lng", p.lng)
        private fun JSONObject.point() = Point(getDouble("lat"), getDouble("lng"))
        private fun JSONObject.stringOrNull(name: String) = if (isNull(name)) null else getString(name)

        fun decode(text: String): Draft {
            val data = JSONObject(text)
            val files = data.getJSONArray("photos")
            return Draft(
                key = UUID.fromString(data.getString("key")).toString(),
                text = data.getString("text"), mood = data.stringOrNull("mood"),
                time = data.stringOrNull("time")?.let { LocalDateTime.parse(it) },
                skipPhotoLocation = data.optBoolean("skipPhotoLocation"),
                place = data.optJSONObject("place")?.let {
                    Place(it.point(), it.stringOrNull("photo"), it.stringOrNull("label"), it.optBoolean("manual"), it.optBoolean("automatic"))
                },
                photos = List(files.length()) { index ->
                    val file = files.getJSONObject(index)
                    Attachment(file.getString("key"), file.getString("mime"), file.optJSONObject("gps")?.point(),
                        file.stringOrNull("taken")?.let { LocalDateTime.parse(it) })
                },
                offset = if (data.isNull("offset")) null else data.getInt("offset"),
                entryId = if (data.isNull("entry")) null else data.getLong("entry"),
                uploaded = data.getInt("uploaded")
            ).also {
                require(it.uploaded in 0..it.photos.size && (it.uploaded == 0 || it.entryId != null))
            }
        }
    }
}
