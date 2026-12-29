package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun MarkLabel(marks: Marks?) {
    val label = marks?.label().orEmpty()
    if (label.isNotEmpty()) Text(label,color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.labelMedium,maxLines = 2,overflow = TextOverflow.Ellipsis)
}

private fun Entry.summaryLine() = story.content.trim().ifBlank { "照片 · ${photos.size} 张" }

@Composable
internal fun PinnedStories(entries: List<Entry>, open: (Entry) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp),contentPadding = PaddingValues(bottom = 12.dp)) {
        items(entries,key = { it.story.id }) { entry ->
            Surface({ open(entry) },Modifier.width(220.dp),shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(Modifier.padding(14.dp)) {
                    Text("置顶   ·   ${entry.localTime.toLocalDate()}",style = MaterialTheme.typography.labelMedium)
                    Text(entry.summaryLine(),maxLines = 1,overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
internal fun OrganizeDialog(store: Organizer, ids: Set<Long>, visible: List<Entry>, dismiss: () -> Unit) {
    val marks = ids.map { store.rows[it] ?: Marks() }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    fun applyChange(field: String, value: Boolean, tag: String = "") {
        if (store.change(ids,field,value,tag)) dismiss() else error = true
    }
    AlertDialog(onDismissRequest = dismiss,title = { Text("整理 ${ids.size} 条记录") },text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row {
                val pinned = marks.all { it.pinned }
                val starred = marks.all { it.starred }
                TextButton({ applyChange("pinned",!pinned) }) { Text(if (pinned) "取消置顶" else "置顶记录") }
                TextButton({ applyChange("starred",!starred) }) { Text(if (starred) "取消收藏" else "收藏记录") }
            }
            val marked = marks.all { it.isMilestone }
            FilledTonalButton({ applyChange("tags",!marked,MILESTONE) }) {
                Text(if (marked) "移出人生大事记" else "加入人生大事记")
            }
            OutlinedTextField(input,{ input = it; error = false },singleLine = true,isError = error,
                label = { Text("新标签") }, supportingText = {
                    Text(if (error) "请检查字符和标签数量" else "每条最多 20 个标签，每个最多 24 字")
                })
            val tags = marks.flatMap { it.tags }.distinct() - MILESTONE
            val suggestions = remember(visible,store.rows,ids) {
                visible.flatMap { store.rows[it.story.id]?.tags.orEmpty() }.distinct()
                    .filter { tag -> tag != MILESTONE && marks.any { tag !in it.tags } }
            }
            if (suggestions.isNotEmpty()) {
                Text("点选已有标签添加到所选记录",style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(suggestions) { tag -> AssistChip({ applyChange("tags",true,tag) },{ Text("+ $tag") }) }
                }
            }
            if (tags.isNotEmpty()) {
                Text("点击移除已有标签",style = MaterialTheme.typography.labelMedium)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(tags) { tag -> AssistChip({ applyChange("tags",false,tag) },{ Text("$tag ×") }) }
                }
            }
        }
    },confirmButton = {
        Button({ applyChange("tags",true,input) },enabled = input.isNotBlank()) { Text("添加标签") }
    },dismissButton = { TextButton(dismiss) { Text("取消") } })
}

internal class OrganizeState {
    var filter by mutableStateOf("全部")
    var query by mutableStateOf("")
    var list by mutableStateOf(LazyListState())
    val chips = LazyListState()
}

@Composable
internal fun OrganizePage(entries: List<Entry>, store: Organizer, close: () -> Unit,
    state: OrganizeState = remember { OrganizeState() }, open: (Entry) -> Unit) {
    val filter = state.filter
    var multi by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var dialog by remember { mutableStateOf(false) }
    fun reset() { selected = emptySet(); multi = false; dialog = false }
    fun back() { if (multi) reset() else close() }
    BackHandler { back() }
    val rows = store.rows
    val filters = remember(entries,rows) {
        listOf("全部","收藏","置顶") + entries.flatMap { rows[it.story.id]?.tags.orEmpty() }.distinct().map { "#$it" }
    }
    fun refine(next: String, query: String) {
        state.filter = next
        state.query = query
        state.list = LazyListState()
        selected = emptySet()
    }
    if (filter !in filters) LaunchedEffect(filter) { refine("全部",state.query) }
    val shown = remember(entries,rows,filter,state.query) {
        val terms = state.query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        entries.filter {
            val m = rows[it.story.id]
            val matches = when (filter) {
                "全部" -> true
                "收藏" -> m?.starred == true
                "置顶" -> m?.pinned == true
                else -> filter.drop(1) in m?.tags.orEmpty()
            }
            matches && terms.all { term ->
                it.story.content.contains(term,true) || it.story.place.orEmpty().contains(term,true) ||
                    m?.tags?.any { tag -> tag.contains(term,true) } == true
            }
        }
    }
    val ids = remember(shown) { shown.mapTo(mutableSetOf()) { it.story.id } }
    val active = selected.intersect(ids)
    if (dialog && active.isNotEmpty()) OrganizeDialog(store,active,entries) { reset() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton({ back() }) { Text(if (multi) "取消" else "‹ 返回") }
            Text("整理记录",Modifier.weight(1f),style = MaterialTheme.typography.titleMedium)
            if (multi) {
                TextButton({ selected = if (active == ids) emptySet() else ids }) { Text(if (active == ids) "清空" else "全选") }
                Button({ dialog = true },enabled = active.isNotEmpty()) { Text("整理 ${active.size} 条") }
            } else TextButton({ multi = true }) { Text("多选") }
        }
        OutlinedTextField(state.query,{ refine(filter,it) },Modifier.fillMaxWidth(),singleLine = true,
            placeholder = { Text("搜正文、地点或标签") },
            trailingIcon = {
                if (state.query.isNotEmpty()) TextButton({ refine(filter,"") }) { Text("清除") }
            })
        LazyRow(state = state.chips,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(filters) { f ->
                FilterChip(filter == f,{ refine(f,state.query) },{ Text(f) })
            }
        }
        if (shown.isEmpty()) Text("还没有符合条件的记录",Modifier.padding(20.dp))
        if (shown.isNotEmpty()) Text("共 ${shown.size} 条",Modifier.padding(vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium)
        key(state.list) {
            LazyColumn(state = state.list,verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown,key = { it.story.id }) { entry ->
                    val id = entry.story.id
                    Surface(onClick = {
                        if (!multi) open(entry)
                        else selected = if (id in active) active - id else active + id
                    },shape = RoundedCornerShape(16.dp),tonalElevation = 2.dp) {
                        Row(Modifier.fillMaxWidth().padding(14.dp),verticalAlignment = Alignment.CenterVertically) {
                            if (multi) Checkbox(id in active,null,Modifier.padding(end = 12.dp))
                            Column(Modifier.weight(1f),verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.localTime.toLocalDate().toString(),style = MaterialTheme.typography.labelMedium)
                                Text(entry.summaryLine(),maxLines = 2,overflow = TextOverflow.Ellipsis)
                                MarkLabel(rows[id])
                            }
                        }
                    }
                }
            }
        }
    }
}
