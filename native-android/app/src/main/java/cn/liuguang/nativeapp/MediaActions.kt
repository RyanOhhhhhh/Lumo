package cn.liuguang.nativeapp

import android.Manifest
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

internal data class MediaResult(
    val owner: Long, val selected: List<Uri> = emptyList(),
    val camera: File? = null, val location: Boolean? = null
)

internal data class MediaActions(val take: () -> Unit, val pick: () -> Unit, val locate: () -> Unit,
    val documents: () -> Unit = pick)

// Register at the activity root. Returning from a picker may temporarily show the authentication screen.
@Composable
internal fun rememberMediaActions(active: Editor?, deliver: (MediaResult) -> Unit): MediaActions {
    val context = LocalContext.current
    var owner by rememberSaveable { mutableLongStateOf(-1L) }
    var cameraName by rememberSaveable { mutableStateOf<String?>(null) }
    val dir = File(context.cacheDir, "camera")
    val camera = rememberLauncherForActivityResult(TakePicture()) { ok ->
        val file = cameraName?.let { File(dir, it) }
        cameraName = null
        if (ok && file != null) deliver(MediaResult(owner, camera = file))
        else file?.delete()
    }
    val picker = rememberLauncherForActivityResult(PickMultipleVisualMedia(20)) { uris ->
        if (uris.isNotEmpty()) deliver(MediaResult(owner, selected = uris))
    }
    val documents = rememberLauncherForActivityResult(OpenMultipleDocuments()) { selected ->
        val batch = selected.distinct()
        if (batch.size > 20) android.widget.Toast.makeText(context, "一次最多选择 20 个文件", android.widget.Toast.LENGTH_LONG).show()
        else if (batch.isNotEmpty()) deliver(MediaResult(owner, selected = batch))
    }
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { result ->
        deliver(MediaResult(owner, location = result.values.any { it }))
    }

    fun launch(block: (Editor) -> Unit) {
        val editor = active ?: return
        if (!editor.editable) return
        owner = editor.user
        try {
            block(editor)
        } catch (_: Exception) {
            cameraName?.let { File(dir, it).delete() }
            cameraName = null
            editor.notice = "无法打开系统应用，请检查设备设置"
        }
    }

    return MediaActions(
        take = {
            launch {
                dir.mkdirs()
                val output = File(dir, "${UUID.randomUUID()}.jpg")
                cameraName = output.name
                camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.camera", output))
            }
        },
        pick = { launch { picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageAndVideo)) } },
        documents = { launch { documents.launch(arrayOf("image/*", "video/mp4")) } },
        locate = {
            launch { editor ->
                if (context.granted(Manifest.permission.ACCESS_COARSE_LOCATION)) editor.locate()
                else permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
    )
}
