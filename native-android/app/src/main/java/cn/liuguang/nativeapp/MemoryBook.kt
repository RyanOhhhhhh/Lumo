package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import java.time.YearMonth
import java.time.format.DateTimeFormatter

internal class Book(val year: Int, val month: Int? = null, val photosOnly: Boolean = false,
    val parent: Book? = null, val travel: Set<String>? = null) {
    var page = 0
    var favoritesOnly by mutableStateOf(false)
    var anchor: String? = null
}

internal data class MemoryLeaf(val entry: Entry, val photo: Photo?, val count: Int)

internal fun memoryLeaves(entries: List<Entry>, book: Book, marks: Map<Long, Marks>, stars: Set<String>): List<MemoryLeaf> {
    if (book.travel != null) return travelEntries(entries,book.travel).flatMap { e ->
        e.photos.filter { !book.favoritesOnly || it.albumKey in stars }.map { MemoryLeaf(e,it,1) }
    }
    val rows = entries.filter { it.localTime.year == book.year &&
        (book.month == null || it.localTime.monthValue == book.month) }
        .sortedWith(compareBy<Entry> { it.localTime }.thenBy { it.story.id })
    if (book.photosOnly) return rows.flatMap { e ->
        e.photos.filter { !book.favoritesOnly || it.albumKey in stars }.map { MemoryLeaf(e,it,1) }
    }
    fun cover(e: Entry) = e.photos.firstOrNull { it.albumKey in stars } ?: e.photos.firstOrNull()
    if (book.month != null) return rows.map { MemoryLeaf(it,cover(it),1) }
    return rows.groupBy { YearMonth.from(it.localTime) }.values.map { month ->
        val entry = month.maxWith(compareBy<Entry> { marks[it.story.id]?.starred == true }
            .thenBy { it.photos.any { p -> p.albumKey in stars } }
            .thenBy { it.photos.isNotEmpty() }.thenBy { it.localTime })
        MemoryLeaf(entry,cover(entry),month.size)
    }
}

@Composable
internal fun MemoryBook(state: MemoryState, book: Book, entries: List<Entry>, reader: JournalReader,
    revision: Int, offline: Boolean, open: (Entry) -> Unit) {
    val marks = reader.organizer.rows
    val stars = reader.favorites.keys
    val pages = remember(book,entries,marks,stars,book.favoritesOnly) { memoryLeaves(entries,book,marks,stars) }
    var directory by remember { mutableStateOf(false) }
    var playing by remember(pages) { mutableStateOf(false) }
    var poster by remember(pages) { mutableStateOf<Int?>(null) }
    LifecycleResumeEffect(book) { onPauseOrDispose { playing = false } }
    poster?.let { MemoryPoster(pages,it,reader,offline) { poster = null } }
    var viewer by remember(entries) { mutableStateOf<Pair<List<Photo>,Int>?>(null) }
    viewer?.let { (photos,start) ->
        val owners = remember(entries) { entries.associateBy { it.story.id } }
        Dialog({ viewer = null },properties = DialogProperties(usePlatformDefaultWidth = false)) {
            PhotoViewer(photos,reader,start,{ if (offline) null else reader.photoLinks(it) },
                { owners.getValue(it.storyId) },open = { viewer = null; open(it) },
                viewed = { photo -> if (book.photosOnly) book.anchor = photo.albumKey }) { viewer = null }
        }
    }
    fun back() { state.book = book.parent }
    BackHandler { back() }
    val period = if (book.travel != null) "旅行相册" else "${book.year} 年" + (book.month?.let { " $it 月" } ?: "")
    val title = if (book.photosOnly) "照片故事" else if (book.month == null) "年度回忆" else "月度回顾"
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            TextButton({ back() }) { Text("‹ 返回") }
            Text(title,Modifier.weight(1f),style = MaterialTheme.typography.titleLarge)
            if (!book.photosOnly && entries.any { it.localTime.year == book.year && (book.month == null || it.localTime.monthValue == book.month) && it.photos.isNotEmpty() }) {
                TextButton({ state.book = Book(book.year,book.month,true,book) }) { Text("照片故事") }
            }
        }
        if (book.photosOnly) Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            FilterChip(book.favoritesOnly,{
                playing = false
                book.favoritesOnly = !book.favoritesOnly
                book.page = 0
            },{ Text("只看收藏") })
            Spacer(Modifier.weight(1f))
            TextButton({ playing = false; directory = true },enabled = pages.isNotEmpty()) { Text("照片目录") }
        }
        if (pages.isEmpty()) {
            Text(if (book.favoritesOnly) "$period 还没有收藏照片" else "$period 暂无可回顾的记录",Modifier.padding(24.dp))
            return@Column
        }
        fun target() = book.anchor?.let { key -> pages.indexOfFirst { it.photo?.albumKey == key } }
            ?.takeIf { it >= 0 } ?: book.page.coerceIn(pages.indices)
        val initial = remember(book) { target() }
        val pager = rememberPagerState(initialPage = initial,pageCount = { pages.size })
        val scope = rememberCoroutineScope()
        LaunchedEffect(pager,viewer == null,book.favoritesOnly,pages) {
            if (viewer != null) return@LaunchedEffect
            pager.scrollToPage(target())
            snapshotFlow { pager.settledPage }.collect {
                book.page = it
                if (book.photosOnly) book.anchor = pages.getOrNull(it)?.photo?.albumKey
            }
        }
        val index = pager.currentPage.coerceIn(pages.indices)
        if (directory) PhotoDirectory(pages,index,reader,revision,{ directory = false }) { destination ->
            directory = false
            scope.launch { pager.scrollToPage(destination) }
        }
        val current = pages[index]
        val animate = LocalDisplay.current.motion
        LaunchedEffect(playing,pager) {
            if (!playing) return@LaunchedEffect
            if (pager.currentPage == pages.lastIndex) pager.scrollToPage(0)
            while (pager.currentPage < pages.lastIndex) {
                delay(4000)
                val next = pager.currentPage + 1
                if (next !in pages.indices) break
                if (animate) pager.animateScrollToPage(next) else pager.scrollToPage(next)
            }
            playing = false
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(period,Modifier.weight(1f))
            Text("${index+1} / ${pages.size}",color = MaterialTheme.colorScheme.primary)
        }
        LinearProgressIndicator(progress = { (index+1f)/pages.size },modifier = Modifier.fillMaxWidth())
        HorizontalPager(pager,Modifier.weight(1f).fillMaxWidth().pointerInput(book) {
            awaitPointerEventScope {
                while (true) if (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) playing = false
            }
        },pageSpacing = 12.dp,
            key = { i -> pages[i].let { "${it.entry.story.id}-${it.photo?.id}" } }) { i ->
            val leaf = pages[i]
            val e = leaf.entry
            val p = leaf.photo
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(e.localTime.format(DateTimeFormatter.ofPattern(
                    if (book.travel != null) "yyyy 年 M 月 d 日  ·  HH:mm" else "M 月 d 日  ·  HH:mm")) +
                    if (!book.photosOnly && book.month == null) "   本月 ${leaf.count} 条" else "",
                    style = MaterialTheme.typography.titleMedium,color = MaterialTheme.colorScheme.primary)
                if (p != null) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp))
                        .clickable(onClickLabel = "查看大图") {
                            playing = false
                            reader.motion.inline?.stop()
                            val sequence = if (book.photosOnly) pages.mapNotNull { it.photo } else e.photos
                            viewer = sequence to sequence.indexOf(p).coerceAtLeast(0)
                        }.semantics { contentDescription = "放大回忆照片" }
                        .background(MaterialTheme.colorScheme.surfaceVariant),contentAlignment = Alignment.Center) {
                        val bytes by produceState<ByteArray?>(null,p.id,revision) { value = reader.thumbnail(p.id) }
                        if (bytes != null) coil.compose.AsyncImage(bytes,"回忆照片",reader.images,Modifier.fillMaxSize(),
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit)
                        else if (offline) Text("此照片尚未缓存")
                        val links = if (offline) null else reader.photoLinks(p.id)
                        if (links != null && pager.settledPage == i) {
                            LargePhoto(reader,p,links,false,"故事照片")
                        }
                        MotionBadge(reader,p,crop=false,offline=offline,signed=links)
                    }
                }
                if (p != null && book.photosOnly) {
                    PhotoStoryButton(reader,p,inline=true) { playing=false; reader.motion.inline?.stop() }
                }
                if (e.story.content.isNotBlank()) Text(e.story.content,style = MaterialTheme.typography.titleMedium)
                e.story.place?.takeIf { it.isNotBlank() }?.let { Text(it,color = MaterialTheme.colorScheme.primary) }
                MarkLabel(marks[e.story.id])
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (book.month == null && !book.photosOnly)
                OutlinedButton({ state.book = Book(book.year,current.entry.localTime.monthValue,parent=book) }) {
                    Text("月度回顾")
                }
            Button({ book.page = index; open(current.entry) }) { Text("查看原记录") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (book.photosOnly && pages.size > 1) TextButton({ playing = !playing }) {
                Text(if (playing) "暂停轮播" else "自动轮播")
            }
            TextButton({
                playing = false
                poster = index
            }) { Text("分享回忆") }
        }
    }
}

@Composable
private fun PhotoDirectory(pages: List<MemoryLeaf>, current: Int, reader: JournalReader, revision: Int,
    close: () -> Unit, select: (Int) -> Unit) {
    val sections = remember(pages) { pages.indices.groupBy { YearMonth.from(pages[it].entry.localTime) } }
    val start = current + sections.keys.indexOf(YearMonth.from(pages[current].entry.localTime)) + 1
    val grid = rememberLazyGridState(initialFirstVisibleItemIndex = (start-3).coerceAtLeast(0))
    AlertDialog(onDismissRequest = close,title = { Text("照片目录 · ${pages.size} 张") },text = {
        LazyVerticalGrid(GridCells.Fixed(3),state = grid,modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            sections.forEach { (month,indices) ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text("${month.year} 年 ${month.monthValue} 月 · ${indices.size} 张",Modifier.padding(vertical = 6.dp))
                }
                items(indices) { i ->
                    val leaf = pages[i]
                    val shape = RoundedCornerShape(10.dp)
                    Box(Modifier.aspectRatio(1f).clip(shape)
                        .then(if (i == current) Modifier.border(3.dp,MaterialTheme.colorScheme.primary,shape) else Modifier)
                        .clickable { select(i) }.semantics { contentDescription = "跳到第 ${i+1} 张" }) {
                        Cover(requireNotNull(leaf.photo),reader,revision,"目录照片",enableMotion=false)
                        Text("${leaf.entry.localTime.dayOfMonth} 日",Modifier.align(Alignment.TopStart)
                            .background(androidx.compose.ui.graphics.Color.Black.copy(.58f)).padding(4.dp),
                            color=androidx.compose.ui.graphics.Color.White,style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    },confirmButton = { TextButton(close) { Text("关闭") } })
}
