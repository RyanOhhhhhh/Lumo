package cn.liuguang.nativeapp

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.roundToInt

internal enum class ShareMode(val title: String, val edge: Int, val quality: Int) {
    SMALL("省流静态图", 1600, 82),
    CLEAR("高清静态图", 3200, 94),
    ORIGINAL("原图 · 保留实况", 0, 0)
}

@Composable
internal fun ShareChoices(mode: ShareMode, select: (ShareMode) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        ShareMode.values().forEach { option ->
            Row(Modifier.fillMaxWidth().clickable { select(option) }.padding(vertical=10.dp),
                verticalAlignment=Alignment.CenterVertically) {
                RadioButton(mode == option,{ select(option) })
                Text(option.title)
            }
        }
        if (mode == ShareMode.ORIGINAL) {
            Text("原图可能包含精确位置、拍摄时间、设备信息和实况声音。请确认接收方。",
                color=MaterialTheme.colorScheme.error)
        } else {
            Text("将下载原图并在本机生成 JPEG，长边最多 ${mode.edge} 像素。移除定位、拍摄时间、设备信息和实况片段。画面中的文字和水印仍会保留。")
        }
    }
}

// Encode only rendered pixels. Never fall back to the original on conversion failure.
internal fun OriginalFile.forSharing(mode: ShareMode): OriginalFile {
    if (mode == ShareMode.ORIGINAL) return this
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path,options)
    val edge = maxOf(options.outWidth,options.outHeight)
    require(options.outWidth > 0 && options.outHeight > 0)
    val exif = runCatching { ExifInterface(file) }.getOrNull()
    val rotate = exif?.rotationDegrees ?: 0
    val flipped = exif?.isFlipped == true
    val limit = minOf(mode.edge, if (Runtime.getRuntime().maxMemory() < 256L*1024*1024) 2048 else 3200)
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (edge / options.inSampleSize > limit * 1.5) options.inSampleSize *= 2
    val source = requireNotNull(BitmapFactory.decodeFile(file.path,options))
    try {
        val factor = minOf(1f,limit.toFloat()/maxOf(source.width,source.height))
        val width = (source.width*factor).roundToInt().coerceAtLeast(1)
        val height = (source.height*factor).roundToInt().coerceAtLeast(1)
        val pixels = if (rotate % 180 == 0) createBitmap(width,height) else createBitmap(height,width)
        try {
            Canvas(pixels).apply {
                drawColor(android.graphics.Color.WHITE)
                translate(pixels.width/2f,pixels.height/2f)
                rotate(rotate.toFloat())
                scale(if (flipped) -factor else factor,factor)
                drawBitmap(source,-source.width/2f,-source.height/2f,Paint(Paint.FILTER_BITMAP_FLAG))
            }
            val copy = File.createTempFile("Photo-", ".jpg",requireNotNull(file.parentFile))
            try {
                copy.outputStream().use { check(pixels.compress(Bitmap.CompressFormat.JPEG,mode.quality,it)) }
                return OriginalFile(copy,"image/jpeg")
            } catch (failure: Throwable) {
                copy.delete()
                throw failure
            }
        } finally { pixels.recycle() }
    } finally { source.recycle() }
}

internal suspend fun JournalReader.prepareShare(photo: Photo,urls: Links,mode: ShareMode): OriginalFile {
    val source = originalFile(photo,urls)
    if (mode == ShareMode.ORIGINAL) return source
    try {
        return source.forSharing(mode)
    } catch (error: OutOfMemoryError) {
        throw java.io.IOException("Insufficient memory for image conversion",error)
    } finally { source.file.delete() }
}
