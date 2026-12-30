package cn.liuguang.nativeapp

import android.content.Context
import androidx.core.content.edit
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal class WallAlbums(context: Context, owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-album-sync",0)
    private val lock = Mutex()
    private val pending = mutableListOf<JSONObject>()
    var groups by mutableStateOf<Map<String,Set<String>>>(emptyMap())
        private set
    var covers by mutableStateOf<Map<String,String>>(emptyMap())
        private set
    var revision by mutableIntStateOf(0)
        private set
    var waiting by mutableStateOf(false)
        private set

    init {
        val saved = prefs.getString("state",null)
        if (saved == null) {
            val old = context.getSharedPreferences("$HOST-$owner-wall-albums",0)
            groups = old.all.keys.associateWith { old.getStringSet(it,null).orEmpty().toSet() }
            groups.forEach { (name,keys) -> keys.forEach { enqueue("add",name,it) } }
            persist()
        } else {
            val state = JSONObject(saved)
            val sets = state.getJSONObject("groups")
            groups = sets.keys().asSequence().associateWith { name ->
                val ids = sets.getJSONArray(name)
                List(ids.length()) { ids.getString(it) }.toSet()
            }
            val chosen = state.getJSONObject("covers")
            covers = chosen.keys().asSequence().associateWith { chosen.getString(it) }
            val queue = state.getJSONArray("pending")
            repeat(queue.length()) { pending.add(queue.getJSONObject(it)) }
            waiting = pending.isNotEmpty()
        }
    }

    private fun enqueue(action: String,name: String,key: String = "",target: String = "") {
        pending.add(JSONObject().put("action",action).put("name",name).put("key",key).put("target",target))
    }

    private fun persist() {
        waiting = pending.isNotEmpty()
        val state = JSONObject().put("groups",JSONObject(groups.mapValues { JSONArray(it.value) }))
            .put("covers",JSONObject(covers)).put("pending",JSONArray(pending))
        prefs.edit { putString("state",state.toString()) }
    }

    fun cover(name: String,key: String) {
        if (key !in groups[name].orEmpty()) return
        covers = covers + (name to key)
        enqueue("cover",name,key)
        revision++
        persist()
    }

    fun manage(name: String,target: String?) {
        val ids = groups[name] ?: return
        if (target != null && (target.isBlank() || target.length > 24 || target in groups)) return
        val oldCover = covers[name]
        groups = groups - name
        covers = covers - name
        // Keep unsent members in their new album even when temporarily hidden.
        if (target == null) {
            pending.removeAll { it.getString("name") == name && it.getString("key").isNotEmpty() }
            enqueue("delete",name)
        } else {
            groups = groups + (target to ids)
            if (oldCover != null) covers = covers + (target to oldCover)
            enqueue("rename",name,target=target)
        }
        revision++
        persist()
    }

    suspend fun sync(visible: Set<String>,send: (JSONArray) -> JSONArray) = lock.withLock {
        if (visible.isEmpty()) return@withLock
        val version = revision
        val outgoing = pending.filter { it.getString("key").let { key -> key.isEmpty() || key in visible } }
        val batches = outgoing.chunked(200).ifEmpty { listOf(emptyList()) }
        val (received,chosen) = withContext(Dispatchers.IO) {
            var result = JSONArray()
            for (batch in batches) result = send(JSONArray(batch))
            val sets = mutableMapOf<String,MutableSet<String>>()
            val selected = mutableMapOf<String,String>()
            repeat(result.length()) {
                val item = result.getJSONObject(it)
                val name = item.getString("name")
                val key = item.getString("key")
                sets.getOrPut(name) { mutableSetOf() }.add(key)
                if (item.getBoolean("cover")) selected[name] = key
            }
            sets to selected
        }
        if (version == revision) {
            pending.removeAll(outgoing.toSet())
            for (rename in outgoing.filter { it.getString("action") == "rename" }) {
                for (op in pending) if (op.getString("name") == rename.getString("name")) {
                    op.put("name",rename.getString("target"))
                }
            }
            for (op in pending) {
                val name = op.getString("name")
                val key = op.getString("key")
                if (key in groups[name].orEmpty()) received.getOrPut(name) { mutableSetOf() }.add(key)
                if (covers[name] == key) chosen[name] = key
            }
            groups = received
            covers = chosen
            persist()
        }
    }

    fun createTrips(parts: List<Pair<String,Set<String>>>): Boolean {
        if (parts.isEmpty() || parts.map { it.first }.distinct().size != parts.size ||
            parts.any { (name,ids) -> name in groups || name.isBlank() || name.length>24 ||
                name.trim()!=name || ids.isEmpty() }) return false
        groups = groups + parts.toMap()
        for ((name,ids) in parts) for (id in ids) enqueue("add",name,id)
        revision++
        persist()
        return true
    }

    fun update(name: String, keys: Set<String>, add: Boolean) {
        val old = groups[name].orEmpty()
        val next = if (add) old + keys else old - keys
        groups = if (next.isEmpty()) groups - name else groups + (name to next)
        if (!add && covers[name] in keys) covers = covers - name
        keys.forEach { enqueue(if (add) "add" else "remove",name,it) }
        revision++
        persist()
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
    photos: Map<String,Photo>,reader: JournalReader,revision: Int,
    dismiss: () -> Unit, choose: (WallAlbum?) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = dismiss,title = { Text(if (adding) "加入相册" else "选择相册") },
        text = {
            Column {
                Text(if (reader.albums.waiting) "相册更改待同步，联网后刷新" else "自建相册随账号同步，移出不会删除原图。",style = MaterialTheme.typography.bodySmall)
                if (adding) OutlinedTextField(name,{ if (it.length <= 24) name = it },singleLine = true,
                    label = { Text("相册名称") },modifier = Modifier.fillMaxWidth())
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (!adding) item { TextButton({ choose(null) }) { Text("全部照片") } }
                    items(albums.keys.filter { !adding || !it.tag }) { album ->
                        TextButton({ choose(album) },Modifier.fillMaxWidth()) {
                            val keys = albums.getValue(album)
                            val custom = if (album.tag) null else reader.albums.covers[album.name]
                            val key = custom?.takeIf { it in keys } ?: keys.first()
                            photos[key]?.let { photo ->
                                Box(Modifier.padding(end = 10.dp).size(44.dp)) { Cover(photo,reader,revision,"相册封面") }
                            }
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

@Composable
internal fun ManageAlbum(name: String, members: List<Photo>, reader: JournalReader, revision: Int,
    dismiss: () -> Unit, changed: (WallAlbum?) -> Unit) {
    val store = reader.albums
    var title by remember(name) { mutableStateOf(name) }
    var deleting by remember(name) { mutableStateOf(false) }
    var cover by remember(name) { mutableStateOf(store.covers[name]) }
    val next = title.trim()
    val conflict = next != name && next in store.groups
    if (deleting) {
        AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除「$name」？") },
            text = { Text("将从所有设备删除整个相册，包括隐藏照片的归类。照片和记录都会保留。") },
            confirmButton = {
                TextButton({ store.manage(name,null); changed(null) }) { Text("确认删除",color = MaterialTheme.colorScheme.error) }
            },dismissButton = { TextButton({ deleting = false }) { Text("返回") } })
        return
    }
    AlertDialog(onDismissRequest = dismiss,title = { Text("管理相册") },text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(title,{ if (it.length <= 24) title = it },label = { Text("相册名称") },
                singleLine = true,isError = conflict)
            if (conflict) Text("相册名称已存在",color = MaterialTheme.colorScheme.error)
            Text("选择封面 · 左右滑动查看更多")
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(members,key = { it.albumKey }) { photo ->
                    Surface({ cover = photo.albumKey },Modifier.size(78.dp),shape = MaterialTheme.shapes.medium) {
                        Box {
                            Cover(photo,reader,revision,"选择封面 ${photo.id}")
                            if (photo.albumKey == cover) Surface(color = MaterialTheme.colorScheme.primary) {
                                Text(" ✓ ",style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            TextButton({ deleting = true }) { Text("删除相册",color = MaterialTheme.colorScheme.error) }
        }
    },confirmButton = {
        Button({
            if (next != name) store.manage(name,next)
            cover?.takeIf { key -> members.any { it.albumKey == key } && key != store.covers[next] }
                ?.let { store.cover(next,it) }
            changed(WallAlbum(next))
        },enabled = next.isNotEmpty() && !conflict) { Text("保存") }
    },dismissButton = { TextButton(dismiss) { Text("取消") } })
}
