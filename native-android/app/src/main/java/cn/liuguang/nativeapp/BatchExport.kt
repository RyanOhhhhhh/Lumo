package cn.liuguang.nativeapp

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.*

internal fun sharePhotos(context: Context, originals: List<OriginalFile>): Intent {
    require(originals.size in 1..20)
    if (originals.size == 1) return originals.single().shareIntent(context)
    val uris = originals.mapTo(ArrayList()) {
        FileProvider.getUriForFile(context,context.packageName + ".camera",it.file)
    }
    val clips = ClipData.newUri(context.contentResolver,"留光",uris.first())
    for (uri in uris.drop(1)) clips.addItem(ClipData.Item(uri))
    val send = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
        .putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = clips
    return Intent.createChooser(send,"分享照片")
}

private fun OriginalFile.writeToTree(context: Context,tree: Uri) {
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree))
    val target = requireNotNull(DocumentsContract.createDocument(context.contentResolver,parent,mime,file.name))
    try { write(context,target) }
    catch (e: Exception) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver,target) }
        throw e
    }
}

@Composable
internal fun BatchBar(chosen: List<Photo>,reader: JournalReader,finish: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf<Boolean?>(null) }
    var progress by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun notice(message: String) = Toast.makeText(context,message,Toast.LENGTH_LONG).show()
    fun runBatch(send: Boolean,tree: Uri? = null,mode: ShareMode = ShareMode.SMALL) {
        if (chosen.size !in 1..20 || job?.isActive == true) return
        val photos = chosen.toList()
        job = scope.launch {
            val files = mutableListOf<OriginalFile>()
            var handedOff = false
            var saved = 0
            try {
                for ((index,photo) in photos.withIndex()) {
                    progress = "正在准备照片  ${index+1} / ${photos.size}"
                    val urls = requireNotNull(reader.photoLinks(photo.id))
                    withContext(Dispatchers.IO) {
                        if (send) {
                            files.add(reader.prepareShare(photo,urls,mode))
                            return@withContext
                        }
                        val source = reader.originalFile(photo,urls)
                        try {
                            if (Build.VERSION.SDK_INT >= 29) source.save(context)
                            else source.writeToTree(context,requireNotNull(tree))
                            saved++
                        } finally { source.file.delete() }
                    }
                }
                if (send) {
                    context.startActivity(sharePhotos(context,files))
                    handedOff = true
                } else notice("已保存 $saved 张原图")
                finish()
            } catch (e: CancellationException) {
                if (!send) notice("已停止，已保存 $saved 张")
                throw e
            } catch (_: Exception) {
                notice(if (send) "分享准备失败，请刷新后重试" else "已保存 $saved 张，剩余未保存，请检查网络和空间")
            } finally {
                progress = null
                if (!handedOff) files.forEach { it.file.delete() }
            }
        }
    }
    val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runBatch(false,uri)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically) {
        Text("已选 ${chosen.size} / 20",Modifier.weight(1f))
        TextButton({ confirm=false },enabled=chosen.isNotEmpty()) { Text("批量保存") }
        TextButton({ confirm=true },enabled=chosen.isNotEmpty()) { Text("批量分享") }
    }
    confirm?.let { send ->
        var mode by remember { mutableStateOf(ShareMode.SMALL) }
        AlertDialog(onDismissRequest={ confirm=null },
            title={ Text(if (send) "分享 ${chosen.size} 张照片" else "保存 ${chosen.size} 张原图？") },
            text={
                if (send) ShareChoices(mode) { mode = it }
                else Text("将下载所选原图，可能包含拍摄时间、精确位置和实况声音。" +
                    if (Build.VERSION.SDK_INT >= 29) "保存到系统相册的「留光」。" else "请选择目标文件夹。")
            },
            dismissButton={ TextButton({ confirm=null }) { Text("返回") } },
            confirmButton={ TextButton({
                confirm=null
                if (!send && Build.VERSION.SDK_INT < 29) folder.launch(null) else runBatch(send,mode=mode)
            }) { Text(if (send) "选择接收方" else "确认保存") } })
    }
    progress?.let { label ->
        AlertDialog(onDismissRequest={},title={ Text(label) },
            confirmButton={ TextButton({ job?.cancel() }) { Text("停止") } })
    }
}
