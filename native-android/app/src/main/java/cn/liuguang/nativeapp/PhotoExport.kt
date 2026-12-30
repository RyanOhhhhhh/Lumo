package cn.liuguang.nativeapp

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File

internal data class OriginalFile(val file: File, val mime: String) {
    fun write(context: Context, uri: Uri) {
        requireNotNull(context.contentResolver.openOutputStream(uri)).use { out ->
            file.inputStream().use { it.copyTo(out) }
        }
    }

    @androidx.annotation.RequiresApi(29)
    fun save(context: Context): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/留光")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            write(context, uri)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            return uri
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    fun shareIntent(context: Context): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".camera", file)
        val intent = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(intent, "分享照片")
    }
}

@Composable
internal fun PhotoExport(photo: Photo, urls: Links, reader: JournalReader, visible: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var share by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<OriginalFile?>(null) }
    fun notice(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = pending ?: return@rememberLauncherForActivityResult
        pending = null
        scope.launch {
            try {
                val uri = result.data?.data
                if (result.resultCode == android.app.Activity.RESULT_OK && uri != null) {
                    withContext(Dispatchers.IO) { source.write(context, uri) }
                    notice("已保存原图")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice("保存失败，请检查存储空间") }
            finally { source.file.delete() }
        }
    }
    if (visible) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (busy) Text("正在获取原图…", Modifier.padding(12.dp), color = Color.White)
        else {
            PhotoStoryButton(reader,photo)
            TextButton({ share = false }) { Text("保存原图", color = Color.White) }
            TextButton({ share = true }) { Text("分享照片", color = Color.White) }
        }
    }
    share?.let { send ->
        var mode by remember { mutableStateOf(ShareMode.SMALL) }
        AlertDialog(onDismissRequest = { share = null },
            title = { Text(if (send) "分享照片" else "保存这张原图？") },
            text = {
                if (send) ShareChoices(mode) { mode = it }
                else Text("原图可能包含拍摄时间和位置。" +
                    if (Build.VERSION.SDK_INT >= 29) "将保存到系统相册的「留光」。" else "请选择保存位置。")
            },
            dismissButton = { TextButton({ share = null }) { Text("取消") } },
            confirmButton = { TextButton({
                share = null
                busy = true
                val choice = mode
                scope.launch {
                    try {
                        if (send) {
                            var prepared: OriginalFile? = null
                            try {
                                withContext(Dispatchers.IO) { prepared = reader.prepareShare(photo,urls,choice) }
                                context.startActivity(requireNotNull(prepared).shareIntent(context))
                                prepared = null
                            } finally { prepared?.file?.delete() }
                            return@launch
                        }
                        val source = reader.originalFile(photo, urls)
                        if (Build.VERSION.SDK_INT >= 29) {
                            try { withContext(Dispatchers.IO) { source.save(context) } }
                            finally { source.file.delete() }
                            notice("已保存到相册 · 留光")
                        } else {
                            pending = source
                            picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                                .setType(source.mime).putExtra(Intent.EXTRA_TITLE, source.file.name))
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { notice(if (send) "分享准备失败，未发送照片" else "保存失败，请检查网络和存储空间") }
                    finally { busy = false }
                }
            }) { Text(if (send) "选择接收方" else "确认保存") } })
    }
}
