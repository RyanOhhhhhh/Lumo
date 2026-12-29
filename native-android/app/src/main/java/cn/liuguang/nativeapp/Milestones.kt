package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter

internal const val MILESTONE = "人生大事记"
internal val Marks.isMilestone get() = MILESTONE in tags

internal fun milestoneYears(visible: List<Entry>, marks: Map<Long,Marks>, tag: String? = null) =
    visible.filter { entry ->
        val row = marks[entry.story.id]
        row != null && row.isMilestone && (tag == null || tag in row.tags)
    }.chronological().groupBy { it.localTime.year }

internal fun milestoneCandidates(visible: List<Entry>, marks: Map<Long,Marks>, query: String): List<Entry> {
    val term = query.trim()
    return visible.filter { entry ->
        val row = marks[entry.story.id]
        row?.isMilestone != true && (term.isEmpty() ||
            entry.story.content.contains(term,true) || entry.story.place.orEmpty().contains(term,true) ||
            entry.localTime.toLocalDate().toString().contains(term) ||
            row?.tags?.any { it.contains(term,true) } == true)
    }
}

internal class MilestoneState {
    val scroll = LazyListState()
    val expanded = mutableStateMapOf<Int,Boolean>()
    var tag by mutableStateOf<String?>(null)
    fun filter(value: String?) {
        tag = value
        expanded.clear()
        scroll.requestScrollToItem(0)
    }
}

@Composable
private fun MilestonePicker(entries: List<Entry>, store: Organizer, dismiss: () -> Unit, added: (Int) -> Unit) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    val available = remember(entries,store.rows) { milestoneCandidates(entries,store.rows,"") }
    val choices = remember(available,query,store.rows) { milestoneCandidates(available,store.rows,query) }
    val active = remember(available,selected) { available.filter { it.story.id in selected } }
    val full = active.any { store.rows[it.story.id]?.tags.orEmpty().size >= 20 }
    AlertDialog(onDismissRequest=dismiss,title={ Text("选择重要时刻") },text={
        Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("为选中记录添加「人生大事记」标签，联网后随标签同步。",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(query,{ query=it },singleLine=true,label={ Text("日期、正文、地点或标签") })
            if (full) Text("选中的记录有标签已满，请取消选择或先整理标签。",color=MaterialTheme.colorScheme.error)
            if (choices.isEmpty()) Text(if (available.isEmpty()) "没有可添加的记录" else "没有匹配的记录")
            key(query) {
                LazyColumn(Modifier.heightIn(max=360.dp)) {
                    items(choices,key={ it.story.id }) { entry ->
                        val id = entry.story.id
                        val marked = id in selected
                        Row(Modifier.fillMaxWidth().clickable {
                            selected = if (marked) selected-id else selected+id
                        }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(marked,null)
                            Column(Modifier.padding(start=10.dp)) {
                                Text(entry.localTime.toLocalDate().toString(),style=MaterialTheme.typography.labelMedium)
                                Text(entry.story.content.ifBlank { entry.story.place ?: "照片 · ${entry.photos.size} 张" },
                                    maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    },dismissButton={ TextButton(dismiss) { Text("取消") } },confirmButton={
        Button({
            if (store.change(active.mapTo(mutableSetOf()) { it.story.id },"tags",true,MILESTONE))
                added(active.maxOf { it.localTime.year })
        },enabled=active.isNotEmpty() && !full) { Text("加入 ${active.size} 条") }
    })
}

@Composable
internal fun MilestonePage(state: MilestoneState, entries: List<Entry>, reader: JournalReader,
                           revision: Int, open: (Entry) -> Unit) {
    val store = reader.organizer
    val marks = store.rows
    val tags = remember(entries,marks) {
        entries.flatMap { entry -> marks[entry.story.id]?.takeIf { it.isMilestone }?.tags.orEmpty() }
            .distinct() - MILESTONE
    }
    val tag = state.tag?.takeIf { it in tags }
    val years = remember(entries,marks,tag) { milestoneYears(entries,marks,tag) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Long?>(null) }
    val colors = MaterialTheme.colorScheme
    if (adding) MilestonePicker(entries,store,{ adding=false }) { year ->
        state.filter(null)
        state.expanded[year] = true
        adding=false
    }
    removing?.let { id ->
        AlertDialog(onDismissRequest={ removing=null },title={ Text("移出人生大事记？") },
            text={ Text("仅移除「人生大事记」标签，原记录、照片和其他标签都会保留。") },
            confirmButton={ TextButton({
                if (entries.any { it.story.id == id } && marks[id]?.isMilestone == true)
                    store.change(setOf(id),"tags",false,MILESTONE)
                removing=null
            }) { Text("确认移出") } },dismissButton={ TextButton({ removing=null }) { Text("取消") } })
    }
    val date = remember { DateTimeFormatter.ofPattern("M 月 d 日") }
    LazyColumn(Modifier.widthIn(max=660.dp).fillMaxWidth(),state=state.scroll,
        contentPadding=PaddingValues(16.dp)) {
        item("heading") {
            Surface(shape=RoundedCornerShape(22.dp),color=colors.secondaryContainer) {
                Box {
                    EveningHills(Modifier.matchParentSize(),compact=true)
                    Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(MILESTONE,style=MaterialTheme.typography.titleLarge)
                            Text("${years.size} 个年份 · ${years.values.sumOf { it.size }} 个时刻",
                                style=MaterialTheme.typography.bodyMedium)
                        }
                        FilledTonalButton({ adding=true }) { Text("添加时刻") }
                    }
                }
            }
        }
        if (years.isEmpty()) item {
            Text("从已有记录中选出想记住的日子，比如毕业、搬家或第一次旅行。也可以在记录详情的「整理」中加入。",
                Modifier.padding(16.dp),color=colors.onSurfaceVariant)
        }
        if (tags.isNotEmpty()) item("topics") {
            LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                item { FilterChip(tag==null,{ state.filter(null) },{ Text("全部") }) }
                items(tags) { name -> FilterChip(tag==name,{ state.filter(name) },{ Text("#$name") }) }
            }
        }
        for ((year,rows) in years) {
            val expanded = state.expanded[year] ?: (year == years.keys.first())
            item("year-$year") {
                Row(Modifier.fillMaxWidth().clickable { state.expanded[year] = !expanded }.padding(vertical=14.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    Text("$year 年",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    Text("${rows.size} 个时刻 · ${if (expanded) "收起" else "展开"}",color=colors.primary)
                }
            }
            if (expanded) items(rows,key={ it.story.id }) { entry ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(Modifier.width(24.dp).fillMaxHeight()) {
                        Box(Modifier.align(Alignment.TopCenter).width(2.dp).fillMaxHeight().background(colors.outlineVariant))
                        Box(Modifier.align(Alignment.TopCenter).padding(top=21.dp).size(11.dp)
                            .background(colors.primary,CircleShape))
                    }
                    Surface(onClick={ open(entry) },modifier=Modifier.weight(1f).padding(start=6.dp,bottom=12.dp),
                        shape=RoundedCornerShape(18.dp),color=colors.surfaceVariant.copy(alpha=.48f)) {
                        Column(Modifier.padding(horizontal=14.dp).padding(bottom=14.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text(entry.localTime.format(date),Modifier.weight(1f),color=colors.primary)
                                TextButton({ removing=entry.story.id }) { Text("移出") }
                            }
                            entry.photos.firstOrNull()?.let { photo ->
                                Box(Modifier.fillMaxWidth().height(156.dp).clip(RoundedCornerShape(14.dp))) {
                                    Cover(photo,reader,revision,"时刻封面",enableMotion=false)
                                    if (entry.photos.size>1) Surface(Modifier.align(Alignment.BottomEnd).padding(8.dp),
                                        shape=CircleShape) { Text("${entry.photos.size} 张",Modifier.padding(8.dp,3.dp)) }
                                }
                            }
                            if (entry.story.content.isNotBlank()) Text(entry.story.content,Modifier.padding(top=6.dp),
                                maxLines=4,overflow=TextOverflow.Ellipsis)
                            entry.story.place?.let { Text(it,Modifier.padding(top=6.dp),style=MaterialTheme.typography.bodySmall,
                                color=colors.onSurfaceVariant) }
                        }
                    }
                }
            }
        }
    }
}
