package cn.liuguang.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal class WallAlbums(context: Context, owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-wall-albums",0)
    var groups by mutableStateOf(prefs.all.keys.associateWith { prefs.getStringSet(it,null).orEmpty().toSet() })
        private set

    fun update(name: String, keys: Set<String>, add: Boolean) {
        val old = groups[name].orEmpty()
        val next = if (add) old + keys else old - keys
        groups = if (next.isEmpty()) groups - name else groups + (name to next)
        prefs.edit { if (next.isEmpty()) remove(name) else putStringSet(name,next) }
    }
}

internal data class WallAlbum(val name: String,val tag: Boolean = false)

internal fun wallAlbums(photos: List<Entry>, groups: Map<String,Set<String>>, marks: Map<Long,Marks>):
    Map<WallAlbum,Set<String>> {
    val visible = mutableSetOf<String>()
    val tags = mutableMapOf<WallAlbum,MutableSet<String>>()
    for (entry in photos) {
        val ids = entry.photos.map { it.albumKey }
        visible.addAll(ids)
        for (tag in marks[entry.story.id]?.tags.orEmpty()) {
            tags.getOrPut(WallAlbum(tag,true)) { mutableSetOf() }.addAll(ids)
        }
    }
    return buildMap {
        for ((name,keys) in groups.toSortedMap()) {
            val members = keys.intersect(visible)
            if (members.isNotEmpty()) put(WallAlbum(name),members)
        }
        putAll(tags)
    }
}

@Composable
internal fun WallAlbumPicker(albums: Map<WallAlbum,Set<String>>, adding: Boolean,
    dismiss: () -> Unit, choose: (WallAlbum?) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss,title = { Text(if (adding) "加入本机相册" else "选择相册") },
        text = {
            Column {
                Text("本机相册仅保存在本设备，移出不会删除原图。",style = MaterialTheme.typography.bodySmall)
                if (adding) OutlinedTextField(name,{ if (it.length <= 24) name = it },singleLine = true,
                    label = { Text("相册名称") },modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (!adding) item { TextButton({ choose(null) }) { Text("全部照片") } }
                    items(albums.keys.filter { !adding || !it.tag }) { album ->
                        TextButton({ choose(album) },Modifier.fillMaxWidth()) {
                            Text(if (album.tag) "#${album.name}" else album.name,Modifier.weight(1f))
                            Text("${albums.getValue(album).size} 张")
                        }
                    }
                    if (!adding && albums.isEmpty()) item { Text("多选照片后可新建相册，也可为记录添加标签。") }
                }
            }
        },confirmButton = {
            if (adding) TextButton({ choose(WallAlbum(name.trim())) },enabled = name.isNotBlank()) { Text("加入") }
        },dismissButton = { TextButton(dismiss) { Text("返回") } })
}
