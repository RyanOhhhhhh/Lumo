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

// A second JPEG gain map or a vendor trailer may separate the JPEG and MP4.
// Require both metadata and media boxes before accepting a non-adjacent ftyp.
private fun RandomAccessFile.completeMovie(offset: Long): Boolean {
    var position = offset
    val end = length()
    var media = false
    var metadata = false
    repeat(512) {
        if (end - position < 8) return false
        seek(position)
        val length32 = readInt().toLong() and 0xffffffffL
        val type = readInt()
        val size = when (length32) {
            0L -> end - position
            1L -> if (end - position >= 16) readLong() else return false
            else -> length32
        }
        if (size < filePointer - position || size > end - position) return false
        if (size > filePointer - position) {
            if (type == 0x6d646174) media = true // mdat
            if (type == 0x6d6f6f76) metadata = true // moov
        }
        if (media && metadata) return true
        position += size
    }
    return false
}

internal fun playableContainer(file: File): Boolean =
    RandomAccessFile(file, "r").use { it.completeMovie(0) }

// Keep JPEG (including gain map) byte-for-byte. The movie starts at its ISO BMFF ftyp box.
internal fun motionOffset(file: File): Long? = RandomAccessFile(file, "r").use { input ->
    if (input.length() < 20 || input.readUnsignedShort() != 0xffd8) return null
    val block = ByteArray(65536 + 11)
    var base = 0L
    var jpegEnd = false
    while (base < input.length()) {
        input.seek(base)
        val n = input.read(block)
        if (n < 12) break
        for (i in 0..n-12) {
            if (block[i] == (-1).toByte() && block[i+1] == (-39).toByte()) jpegEnd = true
            if (block[i+4] != 102.toByte() || block[i+5] != 116.toByte() ||
                block[i+6] != 121.toByte() || block[i+7] != 112.toByte()) continue
            val offset = base + i
            if (offset < 2) continue
            input.seek(offset)
            val size = input.readInt()
            if (size == 1) {
                // ISO BMFF extended-size ftyp. Require a complete movie, even next to EOI.
                if (jpegEnd && input.completeMovie(offset)) return offset
                continue
            }
            if (size !in 16..4096 || offset + size >= input.length()) continue
            if (jpegEnd && input.completeMovie(offset)) return offset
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
            return offset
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
    if (dest.length() == start) throw PhotoIssue("实况视频为空，请确认原视频已下载到手机")
    val found = motionOffset(dest)
    if (found == null || found < start) throw PhotoIssue("实况合成失败：未找到独立 MP4 片段，请检查视频格式")
    val metadata = MediaMetadataRetriever()
    try {
        dest.inputStream().use { metadata.setDataSource(it.fd, found, dest.length()-found) }
        val duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        if (duration > 10000L) throw PhotoIssue("实况视频超过 10 秒，无法添加")
        if (duration <= 0L || metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == null)
            throw PhotoIssue("实况视频无法解析，请确认手机能播放对应 MP4")
    } catch (e: RuntimeException) {
        throw PhotoIssue("本机无法解码实况视频，请检查 MP4 格式")
    } finally {
        metadata.release()
    }
}
