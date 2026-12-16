package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val clockFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
internal fun Exception.needsLogin() = this is ApiFailure && (status == 401 || status == 403)

@Composable
internal fun JournalPage(
    home: Screen.Home, reader: JournalReader, expired: () -> Unit,
    write: (() -> Unit)? = null, outbox: Outbox? = null,
    reconnect: () -> Unit = {}, synced: () -> Unit = {}, account: @Composable () -> Unit
) {
    var entries by remember(reader) { mutableStateOf<List<Entry>>(emptyList()) }
    var selection by remember(reader) { mutableStateOf<Entry?>(null) }
    var profile by remember(reader) { mutableStateOf(false) }
    var revision by remember(reader) { mutableIntStateOf(0) }
    var syncing by remember(reader) { mutableStateOf(true) }
    var showQueue by remember(reader) { mutableStateOf(false) }
    val rows = outbox?.rows?.collectAsStateWithLifecycle(initialValue = emptyList())?.value.orEmpty()
    var previousKeys by remember(reader) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(rows) {
        val keys = rows.mapTo(mutableSetOf()) { it.id }
        if ((previousKeys - keys).isNotEmpty()) {
            revision++
            if (!home.offline) synced()
        }
        previousKeys = keys
    }
    var revisionLoaded by remember(reader) { mutableIntStateOf(0) }
    var message by remember(reader) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    var tab by remember(reader) { mutableIntStateOf(0) }
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val camera = remember(reader) { MapCamera() }
    val photos = remember(entries) { entries.filter { it.photos.isNotEmpty() } }
    val photoCount = remember(photos) { photos.sumOf { it.photos.size } }
    var history by remember(reader) { mutableStateOf(false) }
    val pins = remember(entries) { entries.mapNotNull { it.pin() } }
    val scope = rememberCoroutineScope()
    var choosing by remember(reader) { mutableStateOf(false) }
    val grouped = remember(entries) {
        entries.groupBy { it.localTime.year }.mapValues { (_, list) ->
            list.groupBy { YearMonth.from(it.localTime) }
        }
    }
    val closedYears = remember(reader) { mutableStateListOf<Int>() }
    val closedMonths = remember(reader) { mutableStateListOf<YearMonth>() }

    LaunchedEffect(reader, revision) {
        syncing = true
        message = null
        try {
            if (revision == 0 || home.offline) entries = reader.local()
            if (home.offline) return@LaunchedEffect
            entries = reader.refresh()
            revisionLoaded++
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.needsLogin()) expired()
            else message = if (entries.isEmpty()) explain(e) else "暂时无法更新，正在显示本机记录"
        } finally {
            syncing = false
        }
    }
    LaunchedEffect(reader, revisionLoaded) {
        if (revisionLoaded > 0) {
            try {
                if (!reader.fillThumbnails()) message = "部分照片未加载，请刷新重试"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "缩略图暂未存完，请稍后刷新"
            }
        }
    }

    val selected = selection
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        when {
            showQueue && outbox != null -> QueuePage(outbox, rows, { showQueue = false }, reconnect)
            profile -> {
                BackHandler { profile = false }
                Column(Modifier.safeDrawingPadding()) {
                    TextButton({ profile = false }) { Text("‹  返回时光") }
                    Box(Modifier.weight(1f)) { account() }
                }
            }
            selected != null -> DetailPage(selected, reader, expired, { selection = null }, home.offline) { item ->
                val others = entries.filterNot { it.story.id == selected.story.id }
                entries = if (item == null) others else (others + item).chronological()
                if (item == null) {
                    selection = null
                    message = "这条记录已不可见"
                }
            }
            else -> Box(Modifier.safeDrawingPadding()) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (choosing) {
                    MonthPicker(grouped, { choosing = false }) { month ->
                        choosing = false
                        history = true
                        closedYears.remove(month.year)
                        closedMonths.remove(month)
                        val target = monthIndex(grouped, closedYears, closedMonths, month)
                        scope.launch { list.scrollToItem(target) }
                    }
                }
                Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(20.dp, 8.dp, 12.dp, 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(listOf("时光", "照片墙", "地图")[tab], fontWeight = FontWeight.Bold, fontSize = 25.sp)
                    Text(if (entries.isEmpty() && syncing) "" else when (tab) {
                        1 -> "  $photoCount 张"
                        2 -> "  ${pins.size} 条"
                        else -> "  ${entries.size} 条"
                    }, Modifier.weight(1f),
                        color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                    if (tab == 0 && entries.isNotEmpty()) TextButton({ choosing = true }) { Text("年月") }
                    if (home.offline) TextButton(reconnect) { Text("重连") }
                    else TextButton({ revision++ }, enabled = !syncing) { Text(if (syncing) "更新中" else "刷新") }
                    FilledTonalButton({ profile = true }, colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primary.copy(alpha = .1f), contentColor = colors.primary),
                        contentPadding = PaddingValues(horizontal = 16.dp)) { Text("我的") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf("时间轴", "照片", "足迹").forEachIndexed { index, title ->
                        FilterChip(tab == index, { tab = index }, { Text(title) })
                    }
                }
                QueueBanner(rows) { showQueue = true }
                if (home.offline) Text("离线浏览 · 仅显示本机缓存", Modifier.padding(6.dp), color = colors.onSurfaceVariant)
                if (syncing) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                message?.let { Text(it, Modifier.padding(12.dp), color = colors.error) }
                if (tab == 1) PhotoWall(photos, reader, revisionLoaded, grid) { selection = it }
                else if (tab == 2) Footprints(pins, camera, reader, revisionLoaded, home.offline) { selection = it }
                else if (entries.isEmpty()) {
                    Spacer(Modifier.height(52.dp))
                    Lake(Modifier.widthIn(max = 520.dp).fillMaxWidth().aspectRatio(400f / 184))
                    if (!syncing && message == null) Text(if (home.offline) "还没有已缓存的记录" else "还没有记录", color = colors.onSurfaceVariant)
                    if (!syncing && message != null) TextButton({ revision++ }) { Text("重试") }
                } else if (!history) {
                    val newest = entries.first()
                    LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(),
                        contentPadding = PaddingValues(16.dp, 10.dp, 16.dp, 108.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text(newest.localTime.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日  EEE", Locale.CHINA)),
                            fontWeight = FontWeight.Bold, color = colors.primary) }
                        item { StoryCard(newest, reader, revisionLoaded, Modifier.fillMaxWidth()) { selection = newest } }
                        if (entries.size > 1) item {
                            OutlinedButton({ history = true; closedMonths.clear(); closedYears.clear()
                                scope.launch { list.scrollToItem(0) } }, Modifier.fillMaxWidth()) {
                                Text("展开往期 · ${entries.size - 1} 条")
                            }
                        }
                    }
                } else {
                    TextButton({ history = false }) { Text("收起往期") }
                    Timeline(grouped, reader, revisionLoaded, list, closedYears, closedMonths) { selection = it }
                }
                }
                if (write != null && tab == 0) ExtendedFloatingActionButton(
                    onClick = write, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                    containerColor = colors.primary, contentColor = colors.onPrimary,
                    icon = { Text("＋", fontSize = 22.sp) }, text = { Text("记一笔", fontSize = 16.sp) }
                )
            }
        }
    }
}

private fun <T> MutableList<T>.toggle(value: T) {
    if (!remove(value)) add(value)
}

internal typealias CalendarEntries = Map<Int, Map<YearMonth, List<Entry>>>

internal fun monthIndex(grouped: CalendarEntries, years: List<Int>, months: List<YearMonth>, target: YearMonth): Int {
    var index = 0
    for ((year, byMonth) in grouped) {
        index++
        if (year in years) continue
        for ((month, items) in byMonth) {
            if (target == month) return index
            index += if (month in months) 1 else 1 + items.size
        }
    }
    return 0
}

@Composable
private fun MonthPicker(grouped: CalendarEntries, dismiss: () -> Unit, select: (YearMonth) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text("跳到年月") }, text = {
        LazyColumn(Modifier.heightIn(max = 360.dp)) {
            grouped.forEach { (year, months) ->
                item { Text("${year} 年", fontWeight = FontWeight.Bold) }
                items(months.keys.chunked(4)) { row ->
                    Row(Modifier.fillMaxWidth()) {
                        row.forEach { month ->
                            TextButton({ select(month) }, Modifier.weight(1f),
                                contentPadding = PaddingValues(0.dp)) { Text("${month.monthValue} 月") }
                        }
                        if (row.size < 4) Spacer(Modifier.weight((4 - row.size).toFloat()))
                    }
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
}

@Composable
private fun Timeline(
    grouped: CalendarEntries, reader: JournalReader, revision: Int, state: LazyListState,
    years: MutableList<Int>, months: MutableList<YearMonth>, open: (Entry) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(), state = state,
        contentPadding = PaddingValues(start = 16.dp, end = 18.dp, bottom = 104.dp)) {
        grouped.forEach { (year, byMonth) ->
            item("year-$year") {
                Row(Modifier.fillMaxWidth().clickable { years.toggle(year) }.padding(6.dp, 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${year} 年", fontWeight = FontWeight.Bold, fontSize = 21.sp)
                    Spacer(Modifier.weight(1f))
                    Text(if (year in years) "展开全年 ＋" else "收起全年 －", color = colors.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            if (year !in years) byMonth.forEach { (month, items) ->
                stickyHeader("month-$month") {
                    Row(Modifier.fillMaxWidth().background(colors.background)
                        .clickable { months.toggle(month) }.padding(6.dp, 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${month.monthValue} 月", color = colors.primary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text("   ${items.size} 条", color = colors.onSurfaceVariant, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        Text(if (month in months) "＋" else "－", color = colors.primary)
                    }
                }
                if (month !in months) items.forEachIndexed { i, entry ->
                    val day = entry.localTime.toLocalDate()
                    val first = i == 0 || items[i - 1].localTime.toLocalDate() != day
                    item("entry-${entry.story.id}") {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            Column(Modifier.width(45.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                                if (first) {
                                    val today = day == LocalDate.now()
                                    Box(Modifier.size(36.dp).background(
                                        if (today) colors.primary else colors.primary.copy(.10f), CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        Text(day.dayOfMonth.toString(), color = if (today) colors.onPrimary else colors.primary,
                                            fontWeight = FontWeight.Bold, fontSize = 17.sp)
                                    }
                                    Text(day.format(DateTimeFormatter.ofPattern("EEE", Locale.CHINA)),
                                        fontSize = 11.sp, color = colors.onSurfaceVariant)
                                }
                                Box(Modifier.width(1.dp).weight(1f).background(colors.outlineVariant))
                            }
                            StoryCard(entry, reader, revision, Modifier.weight(1f).padding(start = 9.dp, bottom = 16.dp)) {
                                open(entry)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryCard(entry: Entry, reader: JournalReader, revision: Int, modifier: Modifier, open: () -> Unit) {
    val s = entry.story
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, modifier = modifier, shape = RoundedCornerShape(20.dp), color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .65f))) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.localTime.format(clockFormat), fontSize = 14.sp, color = colors.primary, fontWeight = FontWeight.Bold)
                s.mood?.let { Text(it.moodLabel(), Modifier.padding(start = 10.dp), fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant) }
            }
            if (s.content.isNotBlank()) Text(s.content, maxLines = 4, overflow = TextOverflow.Ellipsis,
                fontSize = 16.sp, lineHeight = 25.sp)
            val count = entry.photos.size
            if (count > 0) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                entry.photos.take(3).forEachIndexed { index, photo ->
                    val ratio = if (count == 1) (photo.width.toFloat() / photo.height.coerceAtLeast(1)).coerceIn(1f, 1.9f) else 1f
                    Box(Modifier.weight(1f).aspectRatio(ratio).background(colors.outlineVariant.copy(.42f)),
                        contentAlignment = Alignment.Center) {
                        val bytes by produceState<ByteArray?>(null, reader, photo.id, revision) {
                            value = reader.thumbnail(photo.id)
                        }
                        if (bytes != null) {
                            AsyncImage(bytes, "照片 ${index + 1}", reader.images, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        } else Text("照片", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        if (count > 3 && index == 2) Box(Modifier.matchParentSize().background(Color.Black.copy(.4f)),
                            contentAlignment = Alignment.Center) { Text("+${count - 3}", color = Color.White) }
                    }
                }
            }
            s.place?.let { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp, color = colors.onSurfaceVariant) }
        }
    }
}
