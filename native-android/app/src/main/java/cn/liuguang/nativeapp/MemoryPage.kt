package cn.liuguang.nativeapp

import android.app.DatePickerDialog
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.MonthDay
import java.time.YearMonth

internal fun List<Entry>.anniversaries(day: LocalDate) = filter {
    val date = it.localTime.toLocalDate()
    date.year < day.year && MonthDay.from(date) == MonthDay.from(day)
}

internal class YearReview(entries: List<Entry>, val year: Int) {
    val rows = entries.filter { it.localTime.year == year }
    val months = rows.groupingBy { it.localTime.monthValue }.eachCount()
    val photos = rows.sumOf { it.photos.size }
    val daily = rows.groupingBy { it.localTime.toLocalDate() }.eachCount()
    val dates = daily.keys.toSortedSet()
    val longest: Int
    val moods = rows.mapNotNull { it.story.mood }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }
    init {
        var previous: LocalDate? = null
        var run = 0
        var best = 0
        for (day in dates) {
            run = if (previous?.plusDays(1) == day) run + 1 else 1
            previous = day
            best = maxOf(best, run)
        }
        longest = best
    }
}

internal enum class MemoryTheme(val title: String) {
    ANY("随心抽"), JOY("好心情"), PLACE("去过的地方"), PHOTO("有照片"), NOTE("纯文字");

    fun accepts(entry: Entry) = when (this) {
        ANY -> true
        JOY -> entry.story.mood in joyful
        PLACE -> !entry.story.place.isNullOrBlank() || (entry.story.lat != null && entry.story.lng != null)
        PHOTO -> entry.photos.isNotEmpty()
        NOTE -> entry.photos.isEmpty()
    }
    companion object {
        private val joyful = setOf("happy","content","excited","surprised")
    }
}

@Composable
private fun Envelope(opened: Int) {
    val motion = LocalDisplay.current.motion
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(opened,motion) {
        progress.snapTo(0f)
        if (motion && opened > 0) {
            progress.animateTo(1f,androidx.compose.animation.core.tween(280))
            kotlinx.coroutines.delay(300)
            progress.animateTo(0f,androidx.compose.animation.core.tween(220))
        }
    }
    val color = LocalContentColor.current
    Canvas(Modifier.size(26.dp)) {
        val w = size.width
        val t = progress.value
        val stroke = 1.5.dp.toPx()
        drawRect(color,androidx.compose.ui.geometry.Offset(0f,w*.36f),
            androidx.compose.ui.geometry.Size(w,w*.58f),style=androidx.compose.ui.graphics.drawscope.Stroke(stroke))
        val tip = androidx.compose.ui.geometry.Offset(w*.5f,w*(.69f-.64f*t))
        for (x in listOf(0f,w)) drawLine(color,androidx.compose.ui.geometry.Offset(x,w*.36f),tip,stroke)
        drawCircle(color,w*.08f,androidx.compose.ui.geometry.Offset(w*.5f,w*(.69f-.3f*t)))
    }
}

internal class MemoryState {
    var book by mutableStateOf<Book?>(null)
    var section by mutableIntStateOf(-1)
    var date by mutableStateOf(LocalDate.now())
    var year by mutableIntStateOf(date.year)
    var surprise by mutableStateOf<Long?>(null)
    var theme by mutableStateOf(MemoryTheme.ANY)
    private val decks = MemoryTheme.entries.associateWith { MemoryDeck() }
    fun draw(pool: List<Entry>) {
        if (pool.isEmpty()) return
        anniversaryDate = null
        surprise = decks.getValue(theme).next(pool.map { it.story.id }, surprise)
    }
    var anniversaryDate by mutableStateOf<LocalDate?>(null)
    var footprintPeriod by mutableStateOf(FootprintPeriod())
    var mapVisible by mutableStateOf(false)
    val trips = LazyListState()
    val milestones = MilestoneState()
    val travel = TravelState()
    fun visit(day: LocalDate) {
        date = day
        show(0)
    }
    fun onThisDay(day: LocalDate?) {
        anniversaryDate = day
        surprise = null
        show(1)
    }
    val scroll = LazyListState()
    fun show(index: Int) {
        section = index
        scroll.requestScrollToItem(0)
    }
}

@Composable
internal fun MemoryLinks(state: MemoryState) {
    Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly) {
        listOf(0 to "日历",1 to "那年今日",4 to "大事记",5 to "旅行",7 to "放映机",8 to "人物与宠物",9 to "语音",6 to "未来信",2 to "年度统计",3 to "足迹回顾").forEach { (index,label) ->
            TextButton({ if (index == 1) state.onThisDay(null) else state.show(index) },
                contentPadding=PaddingValues(horizontal=5.dp), colors = ButtonDefaults.textButtonColors(
                containerColor = if (state.section == index) MaterialTheme.colorScheme.primary.copy(.1f)
                    else androidx.compose.ui.graphics.Color.Transparent)) { Text(label) }
        }
    }
}

@Composable
internal fun MemoryPage(state: MemoryState, entries: List<Entry>, reader: JournalReader, revision: Int,
                        offline: Boolean, open: (Entry) -> Unit) {
    state.book?.let { book ->
        key(book) { MemoryBook(state,book,entries,reader,revision,offline,open) }
        return
    }
    val today = LocalDate.now()
    val byDay by remember(entries) { lazy { entries.groupBy { it.localTime.toLocalDate() } } }
    val date = state.date
    val month = YearMonth.from(date)
    val years by remember(entries, today) { lazy { (entries.map { it.localTime.year } + today.year).distinct().sortedDescending() } }
    val selectedYear = state.year
    var annual by remember(selectedYear,state.section) { mutableStateOf(false) }
    val review by remember(entries, selectedYear) { lazy { YearReview(entries, selectedYear) } }
    val anchor = state.anniversaryDate
    val memories by remember(entries, today,anchor) { lazy {
        if (anchor == null) entries.anniversaries(today) else entries.sameDayHistory(anchor,today)
    } }
    val dated by remember(entries) { lazy { java.util.TreeSet(byDay.keys) } }
    val monthRows by remember(entries,month) { lazy {
        (1..month.lengthOfMonth()).flatMap { byDay[month.atDay(it)].orEmpty() }
    } }
    val earlier by remember(entries, today) { lazy { entries.filter { it.localTime.toLocalDate() < today } } }
    val pool by remember(entries,today,state.theme) { lazy { earlier.filter(state.theme::accepts) } }
    val surprise = remember(entries, today, state.surprise) { state.surprise?.let { id -> earlier.firstOrNull { it.story.id == id } } }
    if (annual && review.rows.isNotEmpty()) {
        key(review) { AnnualReport(review,reader,revision) { annual=false } }
    }
    val matches = when (state.section) {
        0 -> byDay[date].orEmpty()
        1 -> if (surprise != null) listOf(surprise) else memories
        else -> emptyList()
    }
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    BackHandler { state.show(-1) }
    Column(Modifier.safeDrawingPadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ state.show(-1) }) { Text("‹  返回时光") }
            Spacer(Modifier.weight(1f))
            if (offline) Text("仅本机缓存", Modifier.padding(end = 14.dp), fontSize = 12.sp)
        }
        MemoryLinks(state)
        if (state.section == 7) {
            Cinema(entries,reader,revision,offline)
            return@Column
        }
        if (state.section == 9) {
            VoicePage(reader.userId)
            return@Column
        }
        if (state.section == 8) {
            Subjects(entries,reader,revision)
            return@Column
        }
        if (state.section == 6) {
            Letters(reader,entries,revision,offline)
            return@Column
        }
        if (state.section == 5) {
            TravelPage(state,entries,reader,revision,offline,open)
            return@Column
        }
        if (state.section == 4) {
            MilestonePage(state.milestones,entries,reader,revision,open)
            return@Column
        }
        if (state.section == 3) {
            FootprintReview(state,entries,reader,revision,offline,open)
            return@Column
        }
        LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth().pageMotion(state.section), state = state.scroll,
            contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (state.section) {
                0 -> item {
                    ToolCard {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ state.date = date.minusMonths(1) }) { Text("上月") }
                            TextButton({
                                DatePickerDialog(context, { _, y, m, d -> state.date = LocalDate.of(y,m+1,d) },
                                    date.year, date.monthValue-1, date.dayOfMonth).show()
                            }, Modifier.weight(1f)) { Text("${month.year} 年 ${month.monthValue} 月") }
                            TextButton({ state.date = date.plusMonths(1) }) { Text("下月") }
                        }
                        Row { for (day in "一二三四五六日") Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Text(day.toString(), color = colors.onSurfaceVariant, fontSize = 13.sp)
                        } }
                        val first = month.atDay(1).dayOfWeek.value - 1
                        repeat((first + month.lengthOfMonth() + 6) / 7) { week ->
                            Row {
                                repeat(7) { weekday ->
                                    val d = week * 7 + weekday - first + 1
                                    val day = if (d in 1..month.lengthOfMonth()) month.atDay(d) else null
                                    val selected = day == date
                                    val records = day?.let { byDay[it] }.orEmpty()
                                    val recorded = records.isNotEmpty()
                                    val cover = records.firstNotNullOfOrNull { it.photos.firstOrNull() }
                                    val shape = RoundedCornerShape(12.dp)
                                    Box(Modifier.weight(1f).height(44.dp).padding(horizontal = 1.dp)
                                        .then(if (selected) Modifier.border(2.dp,colors.primary,shape) else Modifier)
                                        .clip(shape).background(when {
                                        selected -> colors.primary
                                        recorded -> colors.primary.copy(.10f)
                                        else -> androidx.compose.ui.graphics.Color.Transparent
                                    }).clickable(enabled = day != null) { if (day != null) state.date = day },
                                        contentAlignment = Alignment.Center) {
                                        if (day != null) {
                                            if (cover != null) key(cover.id) {
                                                Box(Modifier.fillMaxSize().padding(if (selected) 3.dp else 0.dp).clip(RoundedCornerShape(10.dp))) {
                                                    Cover(cover,reader,revision,"$day 日历封面",placeholder = false)
                                                    Box(Modifier.fillMaxSize().background(Color.Black.copy(.45f)))
                                                }
                                            }
                                            Text(d.toString(), color = if (cover != null) Color.White else if (selected) colors.onPrimary else colors.onSurface,
                                                fontWeight = if (recorded) FontWeight.Bold else FontWeight.Normal)
                                            if (recorded && cover == null) Spacer(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp)
                                                .size(4.dp).background(if (selected) colors.onPrimary else colors.primary, CircleShape))
                                        }
                                    }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("$date · ${matches.size} 条", Modifier.weight(1f))
                            if (monthRows.isNotEmpty()) TextButton({ state.book = Book(month.year,month.monthValue) }) { Text("月度回顾") }
                            TextButton({ state.date = today }) { Text("今天") }
                        }
                        Text("本月记录 ${monthRows.size} 条 · ${monthRows.sumOf { it.photos.size }} 张照片",
                            style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            val previous = dated.lower(date)
                            val next = dated.higher(date)
                            TextButton({ previous?.let(state::visit) },enabled=previous!=null,
                                contentPadding=PaddingValues(2.dp)) { Text("上一记录日") }
                            TextButton({ state.onThisDay(date) },contentPadding=PaddingValues(2.dp)) { Text("历年这天") }
                            TextButton({ next?.let(state::visit) },enabled=next!=null,
                                contentPadding=PaddingValues(2.dp)) { Text("下一记录日") }
                        }
                    }
                }
                1 -> item {
                    ToolCard {
                        Text(if (surprise != null) "往日拾光" else if (anchor != null)
                            "${anchor.monthValue} 月 ${anchor.dayOfMonth} 日 · 历年这天"
                            else "${today.monthValue} 月 ${today.dayOfMonth} 日 · 那年今日",
                            style = MaterialTheme.typography.titleLarge)
                        if (matches.isEmpty()) Text(if (anchor == null) "往年的今天还没有记录。" else "历年的这一天还没有记录。")
                        else if (surprise == null) Text("${matches.map { it.localTime.year }.distinct().size} 个年份 · ${matches.size} 条记录 · ${matches.sumOf { it.photos.size }} 张照片")
                        else Text("距今 ${java.time.temporal.ChronoUnit.DAYS.between(surprise.localTime.toLocalDate(),today)} 天")
                        if (earlier.isNotEmpty()) {
                            HorizontalDivider()
                            Text("回忆盲盒",style=MaterialTheme.typography.titleMedium)
                            Row(Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                MemoryTheme.entries.forEach { theme ->
                                    FilterChip(selected = state.theme == theme, onClick = {
                                        if (state.theme != theme) {
                                            state.theme = theme
                                            state.surprise = null
                                        }
                                    }, label = { Text(theme.title) })
                                }
                            }
                            Text(when (pool.size) {
                                0 -> "这个主题还没有往日记录，换一个试试。"
                                1 -> "这个主题只有一条往日记录。"
                                else -> "${pool.size} 条往日记录 · 一轮内不重复"
                            }, style=MaterialTheme.typography.bodySmall)
                            var opened by remember(state.theme) { mutableIntStateOf(0) }
                            FilledTonalButton({ state.draw(pool); opened++ },
                                enabled = pool.size > 1 || (pool.size == 1 && pool.first() != surprise)) {
                                Envelope(opened)
                                Spacer(Modifier.width(8.dp))
                                Text(if (surprise == null) "拆开盲盒" else if (pool.size == 1) "已看完" else "再抽一条")
                            }
                        }
                        if (surprise != null || anchor != null)
                            TextButton({ state.onThisDay(null) }) { Text("回到那年今日") }
                    }
                }
                2 -> item {
                    ToolCard {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            years.forEach { year ->
                                FilterChip(state.year == year, { state.year = year }, { Text("$year 年") })
                            }
                        }
                        Text("${review.dates.size} 天留下了记录", fontWeight = FontWeight.Bold, fontSize = 23.sp)
                        if (review.rows.isNotEmpty()) {
                            Button({ annual=true }) { Text("年度回忆报告") }
                            FilledTonalButton({ state.book = Book(selectedYear) }) { Text("年度回忆") }
                        }
                        Text("${review.rows.size} 条记录 · ${review.photos} 张照片 · 最长连续 ${review.longest} 天")
                        if (review.moods.isNotEmpty()) Text(review.moods.take(3).joinToString("   ") { "${it.key.moodLabel()} ${it.value} 次" })
                        HorizontalDivider()
                        YearHeatmap(review)
                        Text("每月记录 · 点击月份打开日历", style = MaterialTheme.typography.labelLarge)
                        val max = review.months.values.maxOrNull() ?: 1
                        for (m in 12 downTo 1) {
                            val total = review.months[m] ?: 0
                            Row(Modifier.fillMaxWidth().clickable(enabled = total > 0) {
                                state.date = review.dates.last { it.monthValue == m }
                                state.show(0)
                            }.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("$m 月", Modifier.width(52.dp), fontSize = 14.sp)
                                Box(Modifier.weight(1f).height(10.dp).background(colors.primary.copy(.06f), CircleShape)) {
                                    Box(Modifier.fillMaxWidth(total.toFloat()/max).fillMaxHeight().background(colors.primary, RoundedCornerShape(10.dp)))
                                }
                                Text(total.toString(), Modifier.padding(start = 14.dp))
                            }
                        }
                    }
                }
            }
            items(matches, key = { it.story.id }) { entry ->
                if (state.section == 1) {
                    val day = entry.localTime.toLocalDate()
                    Row(verticalAlignment=Alignment.CenterVertically) {
                        Text(day.toString(), color = colors.primary,modifier=Modifier.weight(1f))
                        TextButton({ state.visit(day) }) { Text("看当天") }
                    }
                }
                StoryCard(entry, reader, revision, Modifier.fillMaxWidth().then(
                    if (state.section == 1 && surprise != null && LocalDisplay.current.motion)
                        Modifier.animateItem(fadeInSpec = androidx.compose.animation.core.tween(320))
                    else Modifier)) { open(entry) }
            }
        }
    }
}
