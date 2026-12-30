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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.temporal.ChronoUnit

private val tripOrder = compareBy<Entry> { it.localTime.minusMinutes(it.story.offset.toLong()) }.thenBy { it.story.id }

internal fun travelEntries(entries: List<Entry>, keys: Set<String>) = entries.mapNotNull { entry ->
    val photos = entry.photos.filter { it.albumKey in keys }
    if (photos.isEmpty()) null else entry.copy(photos=photos)
}.sortedWith(tripOrder)

internal fun List<Entry>.travelKeys() = flatMap { it.photos }.mapTo(linkedSetOf()) { it.albumKey }

internal fun suggestedTrips(entries: List<Entry>): List<List<Entry>> {
    val result = mutableListOf<List<Entry>>()
    val group = mutableListOf<Pin>()
    fun finish() {
        if (group.size >= 2 && group.any { distanceKm(group.first(),it) >= 1.0 })
            result.add(group.map { it.entry })
        group.clear()
    }
    for (entry in entries.sortedWith(tripOrder)) {
        val next = entry.pin() ?: continue
        val last = group.lastOrNull()
        if (last != null) {
            val date = entry.localTime.toLocalDate()
            val gap = ChronoUnit.DAYS.between(last.entry.localTime.toLocalDate(),date)
            val span = ChronoUnit.DAYS.between(group.first().entry.localTime.toLocalDate(),date)
            if (gap > 1 || span >= 14 || distanceKm(last,next)>200.0) finish()
        }
        group.add(next)
    }
    finish()
    return result.asReversed()
}

internal fun tripSections(rows: List<Entry>, breaks: Set<Long>): List<List<Entry>> {
    val parts = mutableListOf<MutableList<Entry>>()
    for (entry in rows) {
        if (parts.isEmpty() || entry.story.id in breaks) parts.add(mutableListOf())
        parts.last().add(entry)
    }
    return parts
}

internal class TravelState {
    var keys by mutableStateOf<Set<String>?>(null)
    var breaks by mutableStateOf(emptySet<Long>())
    var map by mutableStateOf(false)
    val list = LazyListState()
    val preview = LazyListState()
    fun start(ids: Set<String>?) {
        keys=ids
        map=false
        breaks=emptySet()
        preview.requestScrollToItem(0)
    }
}

private fun tripName(rows: List<Entry>): String {
    val city = rows.firstNotNullOfOrNull { region(it.story.place).second }
    val place = city ?: rows.firstNotNullOfOrNull { it.story.place?.trim()?.takeIf(String::isNotEmpty) }
    return "${rows.first().localTime.toLocalDate()} · ${place?.take(10) ?: "旅行"}"
}

private fun tripSummary(rows: List<Entry>): String {
    val dates = rows.map { it.localTime.toLocalDate() }.distinct().sorted()
    val end = if (dates.size>1) " 至 ${dates.last()}" else ""
    return "${dates.first()}$end · ${rows.sumOf { it.photos.size }} 张"
}

@Composable
internal fun TravelPage(state: MemoryState, entries: List<Entry>, reader: JournalReader,
    revision: Int, offline: Boolean, open: (Entry) -> Unit) {
    val travel = state.travel
    val store = reader.albums
    val all = remember(entries) { entries.filter { it.photos.isNotEmpty() }.sortedWith(tripOrder) }
    val proposals = remember(all) { suggestedTrips(all) }
    val keys = travel.keys
    var picking by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf("") }
    val colors = MaterialTheme.colorScheme
    if (keys == null) {
        val albums = remember(all,store.groups) {
            val byKey = all.flatMap { e -> e.photos.map { it.albumKey to e } }.toMap()
            store.groups.mapNotNull { (name,ids) ->
                val members=ids.mapNotNull { byKey[it] }.distinctBy { it.story.id }
                val rows=travelEntries(members,ids)
                if (rows.isEmpty()) null else name to rows
            }.sortedByDescending { it.second.last().localTime }
        }
        LazyColumn(Modifier.fillMaxWidth(),state=travel.list,contentPadding=PaddingValues(14.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item {
                Surface(shape=RoundedCornerShape(22.dp),color=colors.secondaryContainer) {
                    Box {
                        EveningHills(Modifier.matchParentSize(),compact=true)
                        Column(Modifier.fillMaxWidth().padding(18.dp)) {
                            Text("旅行成册",style=MaterialTheme.typography.headlineSmall)
                            Text("按连续日期和相邻地点推荐，确认后才会保存。")
                            FilledTonalButton({ travel.start(emptySet()); picking=true },enabled=all.isNotEmpty()) {
                                Text("手动选照片")
                            }
                        }
                    }
                }
                if (saved.isNotBlank()) Text(saved,color=colors.primary)
                if (store.waiting) Text("相册已存本机，联网刷新后同步。")
                Text("推荐行程 · ${proposals.size}",style=MaterialTheme.typography.titleMedium)
                if (proposals.isEmpty()) Text("还没有合适的行程。至少需要两条带照片和定位的记录，地点相距约一公里以上。手动成册不需要定位。")
            }
            items(proposals) { group ->
                val ids=group.travelKeys()
                val already=albums.any { it.second.travelKeys()==ids }
                TripCard(group,tripName(group),reader,revision,if (already) "已成册 · 查看" else "预览行程") {
                    travel.start(ids)
                }
            }
            if (albums.isNotEmpty()) item {
                Text("我的相册",style=MaterialTheme.typography.titleMedium)
                Text("自建相册也可按旅行路线回看。在照片墙管理名称、封面和成员。")
            }
            items(albums,key={ it.first }) { (name,rows) ->
                TripCard(rows,name,reader,revision,"回看相册") { travel.start(rows.travelKeys()) }
            }
        }
        return
    }
    val rows = remember(all,keys) { travelEntries(all,keys) }
    val selected = remember(rows) { rows.travelKeys() }
    val pins = remember(rows) { rows.mapNotNull { it.pin() } }
    val parts = remember(rows,travel.breaks) { tripSections(rows,travel.breaks) }
    fun back() { if (travel.map) travel.map=false else travel.start(null) }
    BackHandler { back() }
    if (picking) TripPicker(all,proposals,selected,reader,revision,{ picking=false
        if (rows.isEmpty()) travel.start(null)
    }) { ids ->
        travel.keys=ids
        travel.breaks=travel.breaks.intersect(travelEntries(all,ids).map { it.story.id }.toSet())
        picking=false
    }
    if (naming && parts.isNotEmpty()) key(parts) {
        NameTrips(parts,store,{ naming=false }) {
            saved="已保存 ${parts.size} 本相册，可在照片墙查看。"
            naming=false
            travel.start(null)
            travel.list.requestScrollToItem(0)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
            TextButton({ back() }) { Text(if (travel.map) "返回预览" else "‹ 行程") }
            if (!travel.map) {
                TextButton({ picking=true }) { Text("增减与合并") }
                TextButton({ travel.map=true },enabled=pins.isNotEmpty()) { Text("路线") }
                Button({ naming=true },enabled=rows.isNotEmpty()) { Text("保存成册") }
            }
        }
        if (travel.map && pins.isNotEmpty()) {
            Text("仅连接 ${pins.size} 条有坐标的记录，直线不代表实际路线。",Modifier.padding(horizontal=12.dp))
            Footprints(pins,remember(pins) { MapCamera() },reader,revision,offline,open,route=pins.size>1)
        } else LazyColumn(Modifier.fillMaxSize(),state=travel.preview,contentPadding=PaddingValues(14.dp)) {
            item {
                if (rows.isEmpty()) Text("没有可用的照片，请重新选择。") else {
                    Text(tripSummary(rows),style=MaterialTheme.typography.titleMedium)
                    Text("${rows.size} 条记录 · ${pins.size} 条有位置 · 将生成 ${parts.size} 本相册")
                    OutlinedButton({ state.book=Book(rows.first().localTime.year,photosOnly=true,travel=selected) }) {
                        Text("播放照片故事")
                    }
                }
            }
            itemsIndexed(rows,key={ _,e -> e.story.id }) { index,entry ->
                val id=entry.story.id
                if (index>0) TextButton({
                    travel.breaks=if (id in travel.breaks) travel.breaks-id else travel.breaks+id
                }) { Text(if (id in travel.breaks) "已拆分 · 点此合并" else "从这里拆分") }
                TripCard(listOf(entry),entry.story.place ?: entry.story.content.ifBlank { "照片记录" },
                    reader,revision,"查看记录") { open(entry) }
            }
        }
    }
}

@Composable
private fun TripCard(rows: List<Entry>,title: String,reader: JournalReader,revision: Int,label: String,click: () -> Unit) {
    Surface(onClick=click,shape=RoundedCornerShape(18.dp),color=MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.5f)) {
        Column(Modifier.fillMaxWidth().padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                rows.asSequence().flatMap { it.photos.asSequence() }.take(3).toList().forEach { photo ->
                    Box(Modifier.weight(1f).height(106.dp).clip(RoundedCornerShape(12.dp))) {
                        Cover(photo,reader,revision,"旅行照片",enableMotion=false)
                    }
                }
            }
            Text(title,maxLines=1,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.titleMedium)
            Text(tripSummary(rows),style=MaterialTheme.typography.bodySmall)
            Text("$label ›",color=MaterialTheme.colorScheme.primary)
        }
    }
}


@Composable
private fun TripPicker(all: List<Entry>,suggestions: List<List<Entry>>,initial: Set<String>,reader: JournalReader,
                       revision: Int,close: () -> Unit,apply: (Set<String>) -> Unit) {
    var chosen by remember(initial) { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    var merging by remember { mutableStateOf(false) }
    val candidates = remember(all,query) {
        val term=query.trim()
        all.asReversed().filter { e -> term.isEmpty() || e.localTime.toLocalDate().toString().contains(term) ||
            e.story.place.orEmpty().contains(term,true) || e.story.content.contains(term,true) }
    }
    AlertDialog(onDismissRequest=close,title={ Text("已选 ${chosen.size} 张") },text={
        Column {
            if (suggestions.isNotEmpty()) Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                FilterChip(!merging,{ merging=false },{ Text("选照片") })
                FilterChip(merging,{ merging=true },{ Text("合并行程") })
            }
            if (merging) {
                LazyColumn(Modifier.heightIn(max=360.dp)) {
                    items(suggestions) { trip ->
                        val ids=trip.travelKeys()
                        val on=chosen.containsAll(ids)
                        Row(Modifier.fillMaxWidth().clickable {
                            chosen=if (on) chosen-ids else chosen+ids
                        }.padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
                            Checkbox(on,null)
                            Column(Modifier.padding(start=8.dp)) {
                                Text(tripName(trip))
                                Text(tripSummary(trip),style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            } else {
                OutlinedTextField(query,{query=it},label={ Text("日期、地点或正文") },singleLine=true)
                key(query) {
                    LazyColumn(Modifier.heightIn(max=360.dp)) {
                        if (candidates.isEmpty()) item { Text("没有匹配的记录") }
                        items(candidates,key={ it.story.id }) { e ->
                            val ids=e.photos.map { it.albumKey }
                            val on=chosen.containsAll(ids)
                            TextButton({ chosen=if (on) chosen-ids.toSet() else chosen+ids }) {
                                Text("${e.localTime.toLocalDate()} · ${if (on) "取消全选" else "选整条"}")
                            }
                            Text(e.story.place ?: e.story.content.ifBlank { "照片记录" },maxLines=1)
                            LazyRow(horizontalArrangement=Arrangement.spacedBy(5.dp)) {
                                items(e.photos,key={ it.id }) { photo ->
                                    val id=photo.albumKey
                                    val marked=id in chosen
                                    Box(Modifier.size(76.dp).clip(RoundedCornerShape(12.dp)).clickable {
                                        chosen=if (marked) chosen-id else chosen+id
                                    }) {
                                        Cover(photo,reader,revision,"选择旅行照片",enableMotion=false)
                                        if (marked) Surface(Modifier.align(Alignment.BottomEnd),color=MaterialTheme.colorScheme.primary) {
                                            Text("已选",Modifier.padding(4.dp),style=MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    },confirmButton={ Button({ apply(chosen) },enabled=chosen.isNotEmpty()) { Text("确认选择") } },
        dismissButton={ TextButton(close) { Text("取消") } })
}

@Composable
private fun NameTrips(parts: List<List<Entry>>,store: WallAlbums,close: () -> Unit,done: () -> Unit) {
    val names = remember {
        val used=store.groups.keys.toMutableSet()
        parts.map { rows ->
            val base=tripName(rows).take(24)
            var name=base
            var n=2
            while (!used.add(name)) {
                val suffix=" (${n++})"
                name=base.take(24-suffix.length)+suffix
            }
            name
        }.toMutableStateList()
    }
    val clean=names.map { it.trim() }
    val valid=clean.none { it.isBlank() || it in store.groups } && clean.distinct().size==parts.size
    AlertDialog(onDismissRequest=close,title={ Text("保存 ${parts.size} 本相册") },text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            item { Text("只保存照片归属，原记录不变。相册将随账号同步。") }
            itemsIndexed(parts) { i,rows ->
                Text(tripSummary(rows))
                OutlinedTextField(names[i],{ if (it.length<=24) names[i]=it },label={ Text("相册名称") },
                    singleLine=true,isError=clean[i].isBlank() || clean[i] in store.groups || clean.count { it==clean[i] }>1)
            }
            if (!valid) item { Text("请使用未重复的非空名称。",color=MaterialTheme.colorScheme.error) }
        }
    },confirmButton={ Button({
        if (store.createTrips(parts.mapIndexed { i,rows -> clean[i] to rows.travelKeys() })) done()
    },enabled=valid) { Text("确认成册") } },dismissButton={ TextButton(close) { Text("取消") } })
}
