package cn.liuguang.nativeapp

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract as Docs
import android.provider.DocumentsContract.Document as Doc
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import kotlinx.coroutines.*

internal data class AlbumFile(val id: String, val name: String, val modified: Long)
internal data class AlbumTile(val photo: AlbumFile, val clip: AlbumFile?)

// Only siblings in one directory. Ambiguous matches must never include an unintended movie.
internal fun cameraTiles(files: List<AlbumFile>): List<AlbumTile> {
    fun stem(f: AlbumFile) = f.name.substringBeforeLast('.').lowercase()
    val visible = files.filter { !it.name.startsWith('.') && it.name.contains('.') }
    val types = setOf("jpg","jpeg","heic","heif","png","webp","avif","gif")
    val photos = visible.filter { it.name.substringAfterLast('.').lowercase() in types }
    val counts = photos.groupingBy(::stem).eachCount()
    val movies = visible.filter { it.name.endsWith(".mp4", true) }.groupBy(::stem)
    return photos.sortedByDescending { it.modified }.map { f ->
        val key = stem(f)
        val jpeg = f.name.endsWith(".jpg", true) || f.name.endsWith(".jpeg", true)
        AlbumTile(f, if (jpeg && counts[key] == 1) movies[key]?.singleOrNull() else null)
    }
}

private suspend fun readAlbum(resolver: ContentResolver, tree: Uri): List<AlbumTile> = withContext(Dispatchers.IO) {
    val children = Docs.buildChildDocumentsUriUsingTree(tree, Docs.getTreeDocumentId(tree))
    val columns = arrayOf(Doc.COLUMN_DOCUMENT_ID,Doc.COLUMN_DISPLAY_NAME,Doc.COLUMN_LAST_MODIFIED,Doc.COLUMN_MIME_TYPE)
    val files = mutableListOf<AlbumFile>()
    checkNotNull(resolver.query(children,columns,null,null,null)).use { cursor ->
        while (cursor.moveToNext()) {
            ensureActive()
            if (cursor.getString(3) == Doc.MIME_TYPE_DIR) continue
            val id = cursor.getString(0) ?: continue
            val name = cursor.getString(1) ?: continue
            files.add(AlbumFile(id,name,cursor.getLong(2)))
        }
    }
    cameraTiles(files)
}

internal data class AlbumBatch(val uris: List<Uri>, val pairs: List<PhotoPair>? = null)

@Composable
internal fun rememberAlbumPicker(owner: Long, system: () -> Unit, select: (AlbumBatch) -> Unit): () -> Unit {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val prefs = remember { context.getSharedPreferences("camera-albums", Context.MODE_PRIVATE) }
    val account = "$HOST-$owner"
    var opened by rememberSaveable(account) { mutableStateOf(false) }
    var tree by remember(account) { mutableStateOf(prefs.getString(account,null)?.let(Uri::parse)) }
    var warning by remember(account) { mutableStateOf<String?>(null) }
    fun setFolder(next: Uri?) {
        val old = tree
        prefs.edit().putString(account,next?.toString()).apply()
        tree = next
        if (old != null && old.toString() !in prefs.all.values) runCatching {
            resolver.releasePersistableUriPermission(old,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
    val grant = rememberLauncherForActivityResult(OpenDocumentTree()) { uri ->
        if (uri != null && opened) {
            try {
                resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
                setFolder(uri)
                warning = null
            } catch (_: Exception) { warning = "授权未成功，请选择手机存储中的相机文件夹。" }
        }
    }
    if (opened) {
        val folder = tree
        fun chooseFolder() {
            try {
                grant.launch(folder ?: Docs.buildDocumentUri("com.android.externalstorage.documents","primary:DCIM/Camera"))
            } catch (_: Exception) { warning = "无法打开文件夹，请使用系统相册。" }
        }
        val fallback = { opened = false; system() }
        if (folder == null) AlertDialog(
            onDismissRequest = { opened = false },
            title = { Text("一起选照片和实况") },
            text = { Text(warning ?: "首次请选择 DCIM 下的 Camera 文件夹。留光会记住该文件夹的读取权限，把同名 JPG 和 MP4 显示为一张实况。只上传你选中并发布的内容，实况可能包含声音。可随时断开。") },
            confirmButton = { TextButton({ chooseFolder() }) { Text("选择相机文件夹") } },
            dismissButton = { TextButton(fallback) { Text("系统相册") } }
        ) else Dialog({ opened = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            var rows by remember(folder) { mutableStateOf<List<AlbumTile>?>(null) }
            LaunchedEffect(folder) {
                try { rows = readAlbum(resolver,folder) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { warning = "无法读取目录，请断开后重新授权。"; rows = emptyList() }
            }
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding().padding(horizontal = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ opened = false }) { Text("取消") }
                        Spacer(Modifier.weight(1f))
                        TextButton(fallback) { Text("系统相册") }
                        TextButton({ setFolder(null); warning = null }) { Text("断开目录") }
                    }
                    warning?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    val photos = rows
                    when {
                        photos == null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                        photos.isEmpty() -> Text("未找到照片。请断开后选择直接存放照片的文件夹。")
                        else -> AlbumGrid(photos, { Docs.buildDocumentUriUsingTree(folder,it) }) {
                            opened = false
                            select(it)
                        }
                    }
                }
            }
        }
    }
    return { warning = null; opened = true }
}

@Composable
internal fun AlbumGrid(rows: List<AlbumTile>, uri: (String) -> Uri, done: (AlbumBatch) -> Unit) {
    val chosen = remember(rows) { mutableStateListOf<AlbumTile>() }
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Text("相机 · ${rows.size} 张", style = MaterialTheme.typography.titleLarge)
        Text("实况会连同视频和声音一起添加", style = MaterialTheme.typography.bodySmall)
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f).padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            items(rows,key = { it.photo.id }) { tile ->
                val order = chosen.indexOf(tile)
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable {
                        if (order >= 0) chosen.remove(tile)
                        else if (chosen.size < 20) chosen.add(tile)
                        else android.widget.Toast.makeText(context,"一次最多选择 20 张",android.widget.Toast.LENGTH_SHORT).show()
                    }) {
                    val model = remember(tile) { ImageRequest.Builder(context).data(uri(tile.photo.id))
                        .diskCachePolicy(CachePolicy.DISABLED).size(360).build() }
                    AsyncImage(model, tile.photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    if (tile.clip != null) Text("实况", Modifier.align(Alignment.BottomStart).padding(5.dp)
                        .background(Color.Black.copy(alpha=.65f),CircleShape).padding(horizontal=7.dp,vertical=2.dp),
                        color=Color.White,style=MaterialTheme.typography.labelSmall)
                    if (order >= 0) Box(Modifier.align(Alignment.TopEnd).padding(5.dp).size(26.dp)
                        .background(MaterialTheme.colorScheme.primary,CircleShape),contentAlignment=Alignment.Center) {
                        Text((order+1).toString(),color=MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("已选 ${chosen.size} 张 · 实况 ${chosen.count { it.clip != null }} 张",Modifier.weight(1f))
            Button({
                val uris = mutableListOf<Uri>()
                val pairs = chosen.map { tile ->
                    val index = uris.size
                    uris.add(uri(tile.photo.id))
                    PhotoPair(index, tile.clip?.let { uris.add(uri(it.id)); index + 1 })
                }
                done(AlbumBatch(uris, pairs))
            },
                enabled=chosen.isNotEmpty()) { Text("完成") }
        }
    }
}
