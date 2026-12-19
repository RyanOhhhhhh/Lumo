package cn.liuguang.nativeapp

import android.content.ContentResolver
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.RandomAccessFile

internal data class Picked(val index: Int, val name: String, val video: Boolean)
internal data class PhotoPair(val image: Int, val clip: Int? = null)

internal fun pairPhotos(items: List<Picked>): List<PhotoPair> {
    val photos = items.filterNot { it.video }
    val videos = items.filter { it.video }
    fun stem(p: Picked) = p.name.substringBeforeLast('.').lowercase()
    val matches = mutableMapOf<Int,Int>()
    for (v in videos) {
        val key = stem(v)
        val image = photos.singleOrNull { stem(it) == key }
        if (key.isBlank() || image == null || matches.put(image.index, v.index) != null)
            throw PhotoIssue("请同时选择同名照片和 MP4，避免重名或单独选择视频")
    }
    return photos.map { PhotoPair(it.index, matches[it.index]) }
}

internal fun ContentResolver.pairs(uris: List<Uri>): List<PhotoPair> =
    pairPhotos(uris.mapIndexed { index, uri ->
        val name = runCatching {
            query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty()
        val mime = runCatching { getType(uri) }.getOrNull()
        Picked(index, name, mime?.startsWith("video/") == true || name.endsWith(".mp4", true))
    })

// Keep JPEG (including gain map) byte-for-byte. The movie starts at its ISO BMFF ftyp box.
internal fun motionOffset(file: File): Long? = RandomAccessFile(file, "r").use { input ->
    if (input.length() < 20 || input.readUnsignedShort() != 0xffd8) return null
    val block = ByteArray(65536 + 11)
    var base = 0L
    while (base < input.length()) {
        input.seek(base)
        val n = input.read(block)
        if (n < 12) break
        for (i in 0..n-12) {
            if (block[i+4] != 102.toByte() || block[i+5] != 116.toByte() ||
                block[i+6] != 121.toByte() || block[i+7] != 112.toByte()) continue
            val offset = base + i
            if (offset < 2) continue
            // Some exporters align the video to a block boundary with zero padding.
            var prior = offset - 1
            input.seek(prior)
            var last = input.read()
            while (last == 0 && prior > 1 && offset - prior <= 4096) {
                input.seek(--prior)
                last = input.read()
            }
            if (last != 0xd9 || prior < 1) continue
            input.seek(prior - 1)
            if (input.read() != 0xff) continue
            input.seek(offset)
            val size = input.readInt()
            if (size in 16..4096 && offset + size < input.length()) return offset
        }
        base += 65536
    }
    null
}

internal fun appendClip(dest: File, clip: java.io.InputStream) {
    val start = dest.length()
    clip.use { source ->
        RandomAccessFile(dest, "rw").use { out ->
            out.seek(start)
            val buffer = ByteArray(65536)
            while (true) {
                val n = source.read(buffer)
                if (n < 0) break
                if (out.length() + n > 30L * 1024 * 1024) throw PhotoIssue("实况照片与视频合计不能超过 30 MB")
                out.write(buffer, 0, n)
            }
        }
    }
    if (motionOffset(dest) != start) throw PhotoIssue("请搭配原始 JPG 和同名 MP4，已有实况无需重复配对")
    val metadata = MediaMetadataRetriever()
    try {
        dest.inputStream().use { metadata.setDataSource(it.fd, start, dest.length()-start) }
        val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        if (duration !in 1L..10000L || metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes")
            throw PhotoIssue("实况需要时长不超过 10 秒的 MP4 视频")
    } finally {
        metadata.release()
    }
}
