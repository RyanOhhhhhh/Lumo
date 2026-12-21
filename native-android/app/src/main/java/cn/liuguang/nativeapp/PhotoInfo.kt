package cn.liuguang.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

internal fun captureInfo(file: File): List<String> {
    val exif = ExifInterface(file)
    fun field(tag: String) = exif.getAttribute(tag)?.trim()?.takeIf { it.isNotEmpty() }
    return buildList {
        field(ExifInterface.TAG_DATETIME_ORIGINAL)?.let {
            add("拍摄时间  " + it + field(ExifInterface.TAG_OFFSET_TIME_ORIGINAL).orEmpty())
        }
        val model = field(ExifInterface.TAG_MODEL)
        val make = field(ExifInterface.TAG_MAKE)?.takeUnless { model?.startsWith(it,true) == true }
        val camera = listOfNotNull(make,model).joinToString(" ")
        if (camera.isNotBlank()) add("设备  $camera")
        field(ExifInterface.TAG_LENS_MODEL)?.let { add("镜头  $it") }
        exif.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH,0.0).takeIf { it > 0 }?.let { add("焦距  $it mm") }
        exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER,0.0).takeIf { it > 0 }?.let { add("光圈  ƒ/$it") }
        field(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { add("ISO  $it") }
        if (exif.latLong != null) add("含拍摄位置")
    }
}

@Composable
internal fun PhotoInfo(photo: Photo, entry: Entry, urls: Links?, reader: JournalReader) {
    var show by remember { mutableStateOf(false) }
    TextButton({ show = true }) { Text("照片信息",color = Color.White) }
    if (!show) return
    var reading by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<List<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    if (reading && urls != null) LaunchedEffect(photo,urls) {
        try {
            details = withContext(Dispatchers.IO) {
                val original = reader.originalFile(photo,urls)
                try { captureInfo(original.file) } finally { original.file.delete() }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        finally { reading = false }
    }
    AlertDialog(onDismissRequest = { show = false }, title = { Text("照片信息") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("记录时间  " + entry.localTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
                if (photo.width > 0 && photo.height > 0) Text("尺寸  ${photo.width} × ${photo.height} 像素")
                Text("本条记录第 ${entry.photos.indexOf(photo)+1} 张，共 ${entry.photos.size} 张")
                HorizontalDivider()
                when {
                    urls == null -> Text("同步后可读取原图的拍摄信息")
                    reading -> Text("正在读取原图…")
                    details != null -> details.orEmpty().ifEmpty { listOf("原图没有可显示的拍摄信息") }.forEach { Text(it) }
                    else -> {
                        Text(if (failed) "无法读取原图，请检查网络或图片格式" else "需要临时下载原图，可能消耗流量。")
                        TextButton({ failed = false; reading = true }) { Text("读取拍摄信息") }
                    }
                }
            }
        }, confirmButton = { TextButton({ show = false }) { Text("完成") } })
}
