package cn.liuguang.nativeapp

import java.io.File
import java.security.MessageDigest
import kotlin.math.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal typealias PhotoGroups = List<List<Attachment>>

private fun nearby(a: Point?, b: Point?): Boolean {
    if (a == null || b == null) return a == b
    val lat = Math.toRadians(b.lat-a.lat)
    val lon = Math.toRadians(b.lng-a.lng)
    val h = sin(lat/2).pow(2) + cos(Math.toRadians(a.lat))*cos(Math.toRadians(b.lat))*sin(lon/2).pow(2)
    return h <= sin(2.0/(2*6371)).pow(2)
}

// Anchor each cluster to its first GPS point, so a walking route cannot chain across a city.
internal fun groupPhotos(photos: List<Attachment>, byPlace: Boolean): PhotoGroups {
    val groups = mutableListOf<MutableList<Attachment>>()
    for (photo in photos) {
        val group = groups.firstOrNull {
            val first = it.first()
            first.taken?.toLocalDate() == photo.taken?.toLocalDate() && (!byPlace || nearby(first.gps,photo.gps))
        }
        if (group == null) groups.add(mutableListOf(photo)) else group.add(photo)
    }
    return groups
}

internal fun PhotoGroups.movePhoto(photo: Attachment, to: Int, original: List<Attachment>): PhotoGroups {
    require(to in 0..size)
    val keys = getOrNull(to).orEmpty().map { it.key }.toSet() + photo.key
    val result = map { it - photo }.toMutableList()
    if (to == size) result.add(listOf(photo)) else result[to] = original.filter { it.key in keys }
    return result.filter { it.isNotEmpty() }
}

internal fun Draft.divided(groups: PhotoGroups, metadata: Boolean): List<Draft> {
    require(!started && groups.size >= 2 && groups.none { it.isEmpty() })
    val all = groups.flatten()
    require(all.size == photos.size && all.toSet() == photos.toSet() && all.distinctBy { it.key }.size == all.size)
    return groups.mapIndexed { index, items ->
        val base = if (index == 0) this else Draft(skipPhotoLocation=skipPhotoLocation)
        val chosen = place?.takeUnless { it.automatic }?.takeIf { p ->
            if (p.photoKey == null) index == 0 else items.any { it.key == p.photoKey }
        }
        val time = base.time ?: if (metadata) items.mapNotNull { it.taken }.minOrNull() else null
        val part = base.copy(photos=items,place=chosen,time=time)
        part.copy(place=part.orderedPlace(metadata))
    }
}

// Compare entire imported files including any live clip. Ignore equal-size files with different content.
internal suspend fun duplicatePhotos(photos: List<Attachment>, directory: File): Set<String> {
    val result = mutableSetOf<String>()
    val buffer = ByteArray(65536)
    for ((length, batch) in photos.groupBy { it.file(directory).length() }) {
        if (length == 0L || batch.size < 2) continue
        val found = mutableMapOf<List<Byte>,String>()
        for (photo in batch) {
            val digest = MessageDigest.getInstance("SHA-256")
            photo.file(directory).inputStream().use { stream ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = stream.read(buffer)
                    if (n < 0) break
                    digest.update(buffer,0,n)
                }
            }
            val other = found.put(digest.digest().toList(),photo.key)
            if (other != null) { result.add(other); result.add(photo.key) }
        }
    }
    return result
}
