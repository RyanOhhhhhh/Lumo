package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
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
    val parent: Book? = null) {
    var page = 0
}

internal data class MemoryLeaf(val entry: Entry, val photo: Photo?, val count: Int)

internal fun memoryLeaves(entries: List<Entry>, book: Book, marks: Map<Long, Marks>, stars: Set<String>): List<MemoryLeaf> {
    val rows = entries.filter { it.localTime.year == book.year &&
        (book.month == null || it.localTime.monthValue == book.month) }
        .sortedWith(compareBy<Entry> { it.localTime }.thenBy { it.story.id })
    if (book.photosOnly) return rows.flatMap { e -> e.photos.map { MemoryLeaf(e,it,1) } }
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
    val pages = remember(book,entries,marks,stars) { memoryLeaves(entries,book,marks,stars) }
    fun back() { state.book = book.parent }
    BackHandler { back() }
    val period = "${book.year} 年" + (book.month?.let { " $it 月" } ?: "")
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
        if (pages.isEmpty()) {
            Text("$period 暂无可回顾的" + if (book.photosOnly) "照片" else "记录",Modifier.padding(24.dp))
            return@Column
        }
        val pager = rememberPagerState(initialPage = book.page.coerceIn(pages.indices),pageCount = { pages.size })
        LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.collect { book.page = it } }
        val index = pager.currentPage.coerceIn(pages.indices)
        val current = pages[index]
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(period,Modifier.weight(1f))
            Text("${index+1} / ${pages.size}",color = MaterialTheme.colorScheme.primary)
        }
        LinearProgressIndicator(progress = { (index+1f)/pages.size },modifier = Modifier.fillMaxWidth())
        HorizontalPager(pager,Modifier.weight(1f).fillMaxWidth(),pageSpacing = 12.dp,
            key = { i -> pages[i].let { "${it.entry.story.id}-${it.photo?.id}" } }) { i ->
            val leaf = pages[i]
            val e = leaf.entry
            val p = leaf.photo
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(e.localTime.format(DateTimeFormatter.ofPattern("M 月 d 日  ·  HH:mm")) +
                    if (!book.photosOnly && book.month == null) "   本月 ${leaf.count} 条" else "",
                    style = MaterialTheme.typography.titleMedium,color = MaterialTheme.colorScheme.primary)
                if (p != null) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp))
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
        Text("左右滑动翻页",Modifier.padding(8.dp),style = MaterialTheme.typography.labelSmall)
    }
}
