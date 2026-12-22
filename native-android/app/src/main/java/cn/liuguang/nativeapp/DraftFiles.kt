package cn.liuguang.nativeapp

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

internal class PhotoIssue(val reason: String) : IOException(reason)
internal class DraftIssue : IOException()

internal class DraftFiles(context: Context, user: Long, persistent: Boolean) {
    private val app = context.applicationContext
    private val resolver = context.contentResolver
    val dir = File(if (persistent) context.noBackupFilesDir else context.cacheDir, "$HOST-$user-compose")
    private val state = AtomicFile(File(dir, "draft.json"))
    private val exifTime = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", java.util.Locale.ROOT)

    fun load(): Draft {
        if (!state.baseFile.exists()) return Draft()
        return Draft.decode(state.readFully().decodeToString())
    }

    fun loadBook(): Pair<Draft,List<Draft>> {
        if (!state.baseFile.exists()) return Draft() to emptyList()
        val raw = state.readFully().decodeToString()
        val active = Draft.decode(raw)
        val saved = org.json.JSONObject(raw).optJSONArray("shelf") ?: return active to emptyList()
        return active to List(saved.length()) { Draft.decode(saved.getJSONObject(it).toString()) }
    }

    fun save(draft: Draft, shelf: List<Draft> = emptyList()) {
        if (!dir.isDirectory && !dir.mkdirs()) throw DraftIssue()
        val stream = try { state.startWrite() } catch (_: IOException) { throw DraftIssue() }
        try {
            val data = org.json.JSONObject(draft.encode())
            if (shelf.isNotEmpty()) data.put("shelf",org.json.JSONArray().apply {
                shelf.forEach { put(org.json.JSONObject(it.encode())) }
            })
            stream.write(data.toString().toByteArray())
            state.finishWrite(stream)
        } catch (error: Exception) {
            state.failWrite(stream)
            throw DraftIssue()
        }
    }

    fun clear(draft: Draft, shelf: List<Draft> = emptyList()) {
        if (shelf.isEmpty()) {
            state.delete()
            if (state.baseFile.exists()) throw DraftIssue()
        } else save(Draft(),shelf)
        draft.photos.forEach { it.file(dir).delete() }
    }

    fun pairs(uris: List<Uri>) = resolver.pairs(uris)

    fun importUri(uri: Uri, clip: Uri? = null, readLocation: Boolean = false): Attachment {
        require(uri.scheme == "content")
        val original = if (readLocation && android.os.Build.VERSION.SDK_INT >= 29 &&
            uri.authority == android.provider.MediaStore.AUTHORITY &&
            app.granted(android.Manifest.permission.ACCESS_MEDIA_LOCATION)) {
            runCatching { resolver.openInputStream(android.provider.MediaStore.setRequireOriginal(uri)) }.getOrNull()
        } else null
        val photo = importStream(original ?: resolver.openInputStream(uri) ?: throw PhotoIssue("无法打开所选照片"))
        if (clip != null) {
            try {
                require(clip.scheme == "content")
                appendClip(photo.file(dir), resolver.openInputStream(clip) ?: throw PhotoIssue("无法读取实况视频"))
            } catch (e: Exception) {
                photo.file(dir).delete()
                throw e as? PhotoIssue ?: PhotoIssue("无法合成实况，请检查 JPG 和 MP4")
            }
        }
        return photo
    }

    fun importStream(input: InputStream): Attachment {
        val key = UUID.randomUUID().toString()
        val dest = File(dir, key)
        try {
            input.use { source ->
                dir.mkdirs()
                dest.outputStream().buffered().use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val n = source.read(buffer)
                        if (n < 0) break
                        size += n
                        if (size > 30L * 1024 * 1024) throw PhotoIssue("单张照片不能超过 30 MB")
                        sink.write(buffer, 0, n)
                    }
                }
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(dest.path, bounds)
            val mime = bounds.outMimeType
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || mime == null || !mime.startsWith("image/")) {
                throw PhotoIssue("无法识别这张照片，请换一张")
            }
            val exif = runCatching { ExifInterface(dest) }.getOrNull()
            val gps = runCatching { exif?.latLong?.let { Point(it[0], it[1]) } }.getOrNull()
            val taken = runCatching {
                exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let { LocalDateTime.parse(it, exifTime) }
            }.getOrNull()
            return Attachment(key, mime, gps, taken)
        } catch (error: Exception) {
            dest.delete()
            throw error
        }
    }
}
