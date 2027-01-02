package cn.liuguang.nativeapp

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.graphicsLayer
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

private val clockFormat: DateTimeFormatter
    @Composable get() = LocalDisplay.current.clock
internal fun Exception.needsLogin() = this is ApiFailure && (status == 401 || status == 403)

@Composable
internal fun JournalPage(
    home: Screen.Home, reader: JournalReader, expired: () -> Unit,
    write: (() -> Unit)? = null, outbox: Outbox? = null,
    reconnect: () -> Unit = {}, synced: () -> Unit = {}, editor: Editor? = null,
    renamed: (Member) -> Unit = {}, passwordChanged: () -> Unit = {},
    memoryRequested: String? = null, consumed: () -> Unit = {},
    account: @Composable () -> Unit
) {
    var entries by remember(reader) { mutableStateOf<List<Entry>>(emptyList()) }
    var selection by remember(reader) { mutableStateOf<Entry?>(null) }
    var profile by androidx.compose.runtime.saveable.rememberSaveable(home.member.id) { mutableStateOf(false) }
    var revision by remember(reader) { mutableIntStateOf(0) }
    var syncing by remember(reader) { mutableStateOf(true) }
    var showQueue by remember(reader) { mutableStateOf(false) }
    var showEdits by remember(reader) { mutableStateOf(false) }
    val pendingChanges = remember(entries,reader.edits.ids) { entries.filter { it.story.id in reader.edits.ids } }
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
    var lastSync by remember(reader) { mutableStateOf<String?>(null) }
    var message by remember(reader) { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    var tab by androidx.compose.runtime.saveable.rememberSaveable(home.member.id) { mutableIntStateOf(0) }
    var beforeSearch by remember(reader) { mutableIntStateOf(0) }
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    var period by remember(reader) { mutableStateOf(FootprintPeriod()) }
    val camera = remember(reader, period) { MapCamera() }
    val snapshot = entries
    val photos by remember(snapshot) { lazy { snapshot.filter { it.photos.isNotEmpty() } } }
    val photoCount by remember(snapshot) { lazy { photos.sumOf { it.photos.size } } }
    val allPins by remember(snapshot) { lazy { snapshot.mapNotNull { it.pin() } } }
    val pins by remember(snapshot, period) { lazy { allPins.filter(period::matches) } }
    val scope = rememberCoroutineScope()
    var choosing by remember(reader) { mutableStateOf(false) }
    val grouped = remember(entries) {
        entries.groupBy { it.localTime.year }.mapValues { (_, list) ->
            list.groupBy { YearMonth.from(it.localTime) }
        }
    }
    val today = LocalDate.now()
    val year = today.year
    var organizing by remember(reader) { mutableStateOf(false) }
    val organizeState = remember(reader,organizing) { OrganizeState() }
    val pinned = remember(entries, reader.organizer.rows) {
        entries.filter { reader.organizer.rows[it.story.id]?.pinned == true }
    }
    val highlight = remember(entries, today) { dailyHighlight(entries, today) }
    val yearOverrides = remember(reader, year) { mutableStateMapOf<Int, Boolean>() }
    val closedYears = grouped.keys.filter { yearOverrides[it] ?: (it != year) }
    var preferences by remember(reader) { mutableStateOf(false) }
    var display by remember(reader) { mutableStateOf(false) }
    var storage by androidx.compose.runtime.saveable.rememberSaveable(home.member.id) { mutableStateOf(false) }
    var about by androidx.compose.runtime.saveable.rememberSaveable(home.member.id) { mutableStateOf(false) }
    var personal by remember(reader) { mutableStateOf(false) }
    var accountInfo by remember(reader) { mutableStateOf<AccountProfile?>(null) }
    LaunchedEffect(profile, personal, reader) {
        if (profile && !personal && !home.offline) try {
            val info = reader.profile()
            accountInfo = info
            renamed(Member(home.member.id, info.name))
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (e.needsLogin()) expired() }
    }
    var hidden by remember(reader) { mutableStateOf(false) }
    var trash by remember(reader) { mutableStateOf(false) }
    var backups by remember(reader) { mutableStateOf(false) }
    var query by remember(reader) { mutableStateOf("") }
    var filters by remember(reader) { mutableStateOf(SearchFilters()) }
    val results = remember(entries, query, filters) { filters.apply(entries, query) }
    val searching = query.isNotBlank() || filters.active
    val searchList = rememberLazyListState()
    val searchTerms = remember(query) { query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.distinct() }
    val reports = remember(reader) { ReportState() }
    val memories = remember(reader) { MemoryState() }
    var daily by androidx.compose.runtime.saveable.rememberSaveable(home.member.id) { mutableStateOf(false) }
    val latest = entries.firstOrNull()?.let { YearMonth.from(it.localTime) }
    val expanded = remember(reader, latest) {
        mutableStateListOf<YearMonth>().apply { latest?.let { add(it) } }
    }
    val fullMonth = LocalDisplay.current.fullMonth
    var showAll by remember(reader, latest, fullMonth) { mutableStateOf(fullMonth) }

    LaunchedEffect(reader, revision) {
        syncing = true
        message = null
        try {
            if (revision == 0 || home.offline) entries = reader.local()
            lastSync = reader.motion.lastSync()
            if (home.offline) return@LaunchedEffect
            entries = reader.refresh()
            lastSync = reader.motion.lastSync()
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
    LaunchedEffect(reader,revisionLoaded,reader.letterSync.request,home.offline) {
        if (!home.offline && (revisionLoaded>0 || reader.letterSync.request>0)) reader.letterSync.sync()
    }
    LaunchedEffect(reader, revisionLoaded, reader.organizer.revision, home.offline) {
        if (!home.offline && revisionLoaded > 0) try {
            kotlinx.coroutines.delay(350)
            reader.syncOrganizer(entries)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (e.needsLogin()) expired() }
    }
    LaunchedEffect(reader,revisionLoaded,reader.albums.revision,home.offline) {
        if (!home.offline && revisionLoaded > 0) try {
            kotlinx.coroutines.delay(350)
            reader.syncAlbums(entries)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (e.needsLogin()) expired() }
    }
    LaunchedEffect(reader,revisionLoaded,reader.stories.revision,home.offline,syncing) {
        if (reader.stories.enabled && !home.offline && revisionLoaded>0 && !syncing) {
            try {
                kotlinx.coroutines.delay(350)
                reader.syncStories(entries)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (e.needsLogin()) expired() }
        }
    }
    LaunchedEffect(reader, revisionLoaded, reader.favorites.revision, home.offline) {
        if (!home.offline && revisionLoaded > 0) {
            try {
                kotlinx.coroutines.delay(350)
                reader.syncFavorites(entries)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (e.needsLogin()) expired()
                // Keep the local changes for the next refresh, including on older servers.
            }
        }
    }
    LaunchedEffect(reader, revisionLoaded, syncing) {
        if (revisionLoaded > 0 && !syncing && message == null && !home.offline) {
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
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(memoryRequested, syncing) {
        if (memoryRequested != null && !syncing) {
            daily = false
            profile = false
            selection = null
            tab = 0
            memories.book = null
            memories.anniversaryDate = null
            memories.theme = MemoryTheme.ANY
            memories.surprise = if (context.daily().getLong("widget",0L) == home.member.id)
                widgetEntry(entries, today, context.chosenPhoto(today))?.story?.id else null
            organizing = false
            if (memoryRequested == CALENDAR) memories.visit(today) else memories.show(if (memoryRequested=="letters") 6 else 1)
            consumed()
        }
    }
    LaunchedEffect(entries, syncing, revisionLoaded, storage) {
        if (!syncing && context.daily().getLong("calendar",0L) == home.member.id) CalendarWidget.refresh(context)
        if (!syncing && context.daily().getLong("widget",0L) == home.member.id) MemoryWidget.refresh(context)
    }
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalPhotoOffline provides home.offline) {
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        when {
            showEdits -> ToolPage("本机修改待提交", { showEdits = false }, false) {
                Text("打开记录后点「继续修改」，核对后联网保存。")
                for (item in pendingChanges) {
                    val draft = remember(item) { reader.edits.read(item.story.id) } ?: continue
                    ToolCard {
                        Text(draft.time.toLocalDate().toString())
                        Text(draft.text.ifBlank { draft.place.ifBlank { "照片记录" } }, maxLines = 3)
                        TextButton({ showEdits = false; selection = item }) {
                            Text(if (draft.base == item.localStamp()) "打开记录  ›" else "原记录有变化 · 核对  ›")
                        }
                    }
                }
            }
            showQueue && outbox != null -> QueuePage(outbox, rows, { showQueue = false }, reconnect)
            backups -> AdminTrash(reader, { backups = false }, backups = true) {}
            trash -> AdminTrash(reader, { trash = false }) { owner ->
                if (owner == home.member.id) {
                    reports.loaded = false
                    revision++
                    synced()
                }
            }
            personal -> ProfilePage(reader, accountInfo, expired, passwordChanged, { personal = false }) { info ->
                accountInfo = info
                renamed(Member(home.member.id, info.name))
            }
            daily -> DailySettings(home.member.id) { daily = false }
            storage -> DataPage(reader,home.offline,expired,{ storage=false },entries)
            about -> AboutPage { about = false }
            display -> DisplayPage { display = false }
            preferences -> PreferencePage(reader, editor, expired) { preferences = false }
            hidden -> HiddenPage(reader, expired, { hidden = false }) { restored ->
                entries = (entries.filterNot { it.story.id == restored.story.id } + restored).chronological()
                reports.loaded = false
                revision++
            }
            profile -> {
                BackHandler { profile = false }
                Column(Modifier.safeDrawingPadding().fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).widthIn(max = 560.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                        TextButton({ profile = false }) { Text("‹  返回时光") }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                            .background(colors.primary.copy(.06f)).clickable(enabled = !home.offline) { personal = true }
                            .padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            AccountAvatar(reader, accountInfo?.avatar, home.member.name, 54)
                            Column(Modifier.weight(1f).padding(12.dp)) {
                                Text(home.member.name, fontSize = 20.sp, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (home.offline) "离线浏览" else "个人资料与安全", color = colors.primary, fontSize = 13.sp)
                            }
                            Lake(Modifier.fillMaxWidth(.32f).aspectRatio(1.6f))
                        }
                        Spacer(Modifier.height(12.dp))
                        JournalStats(home)
                        Spacer(Modifier.height(16.dp))
                        Column(Modifier.clip(RoundedCornerShape(22.dp)).background(colors.surface)) {
                            listOf("记录偏好", "外观与阅读", "已隐藏", "回收站 · 管理员登录",
                                "存储与导出", "关于留光与更新", "桌面与提醒", "数据与备份 · 管理员登录").forEachIndexed { index, title ->
                                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 18.dp), color = colors.outlineVariant.copy(.55f))
                                val available = index == 1 || index in 4..6 || !home.offline
                                Row(Modifier.fillMaxWidth().clickable(enabled = available) {
                                    when (index) {
                                        0 -> preferences = true
                                        1 -> display = true
                                        2 -> hidden = true
                                        3 -> trash = true
                                        4 -> storage = true
                                        5 -> about = true
                                        6 -> daily = true
                                        7 -> backups = true
                                    }
                                }.padding(18.dp, 15.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(title, Modifier.weight(1f), color = if (available) colors.onSurface else colors.onSurfaceVariant)
                                    Text("›", fontSize = 20.sp, color = colors.onSurfaceVariant)
                                }
                            }
                        }
                        LocalPrivacy.current?.let { (enabled, toggle) ->
                            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("隐私锁")
                                    Text("本机所有账号共用。离开满 10 分钟或退出后再打开需验证。开启后禁止截屏。",
                                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                }
                                Switch(enabled, { toggle() })
                            }
                        }
                        account()
                    }
                    JournalNav(5) { if (it != 5) { tab = it; profile = false } }
                }
            }
            selected != null -> DetailPage(selected, reader, expired, { selection = null }, home.offline,
                visibleEntries = entries,
                outbox = outbox, photosChanged = { reports.loaded = false; synced() },
                canHide = rows.none { it.draft().entryId == selected.story.id },
                onRemoved = { deleted ->
                    selection = null
                    entries = entries.filterNot { it.story.id == selected.story.id }
                    reports.loaded = false
                    revision++
                    if (deleted) synced()
                    val notice = if (deleted) "已移入回收站，仅管理员可恢复" else "已隐藏，可在「我的」中恢复"
                    android.widget.Toast.makeText(context, notice, android.widget.Toast.LENGTH_SHORT).show()
                }) { item ->
                val others = entries.filterNot { it.story.id == selected.story.id }
                entries = if (item == null) others else (others + item).chronological()
                if (item != null) selection = item
                if (item == null) {
                    selection = null
                    message = "这条记录已不可见"
                }
            }
            organizing -> OrganizePage(entries,reader.organizer,{ organizing = false },organizeState) { selection = it }
            memories.section >= 0 -> MemoryPage(memories, entries, reader, revisionLoaded, home.offline) { selection = it }
            else -> Column(Modifier.safeDrawingPadding().fillMaxSize()) {
                BackHandler(tab == 4) { tab = beforeSearch }
                Box(Modifier.weight(1f).fillMaxWidth().pageMotion(tab)) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (choosing) {
                    MonthPicker(grouped, { choosing = false }) { month ->
                        choosing = false
                        yearOverrides[month.year] = false
                        if (month !in expanded) expanded.add(month)
                        val target = monthIndex(grouped, closedYears - month.year, expanded, month, latest, showAll) +
                            (if (highlight == null) 0 else 1) + (if (pinned.isEmpty()) 0 else 1)
                        scope.launch { list.scrollToItem(target) }
                    }
                }
                Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(20.dp, 8.dp, 12.dp, 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(listOf("时光", "照片墙", "地图", "生活总结", "搜索记录")[tab], fontWeight = FontWeight.Bold, fontSize = 25.sp)
                    Text(if (entries.isEmpty() && syncing) "" else when (tab) {
                        1 -> "  $photoCount 张"
                        2 -> "  ${pins.size} 条"
                        3 -> ""
                        4 -> if (!searching) "" else "  ${results.size} 条"
                        else -> "  ${entries.size} 条"
                    }, Modifier.weight(1f),
                        color = colors.onSurfaceVariant, fontSize = 13.sp, maxLines = 1)
                    if (tab == 0 && entries.isNotEmpty()) {
                        TextButton({ organizing = true },Modifier.width(48.dp),contentPadding = PaddingValues(0.dp)) { Text("整理") }
                        TextButton({ choosing = true },Modifier.width(48.dp),contentPadding = PaddingValues(0.dp)) { Text("年月") }
                    }
                    if (home.offline) TextButton(reconnect) { Text("重连") }
                    else if (tab != 3) TextButton({ revision++ }, enabled = !syncing) { Text(if (syncing) "更新中" else "刷新") }
                    if (tab == 4) TextButton({ tab = beforeSearch }) { Text("返回") }
                    else TextButton({ beforeSearch = tab; tab = 4 }) { Text("搜索") }
                }
                QueueBanner(rows) { showQueue = true }
                if (pendingChanges.isNotEmpty()) TextButton({ showEdits = true }) {
                    Text("本机修改待提交 · ${pendingChanges.size} 条  ›")
                }
                if (tab == 0) MemoryLinks(memories)
                if (home.offline) Text("离线浏览 · 仅显示本机缓存", Modifier.padding(6.dp), color = colors.onSurfaceVariant)
                val refreshable = !home.offline && tab in 0..1
                if (syncing && !refreshable) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                if ((home.offline || message != null) && lastSync != null) {
                    Text("上次完整同步  $lastSync", Modifier.padding(horizontal = 12.dp),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                message?.let {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(it, Modifier.weight(1f).padding(12.dp), color = colors.error)
                        if (!syncing && !home.offline && entries.isNotEmpty())
                            TextButton({ revision++ }) { Text("重试") }
                    }
                }
                if (tab == 1) JournalRefresh(refreshable, syncing, { revision++ }) {
                    PhotoWall(photos, reader, revisionLoaded, grid, home.offline) { selection = it }
                }
                else if (tab == 2) {
                    TripMap(allPins,pins,period,camera,reader,revisionLoaded,home.offline,{ period = it }) { selection = it }
                }
                else if (tab == 3) {
                    if (home.offline) Text("联网后可查看生活总结", Modifier.padding(24.dp))
                    else ReportsPage(reader, reports, expired, synced)
                } else if (tab == 4) {
                    val history = remember(reader) { SearchHistory(context,home.member.id) }
                    val focus = androidx.compose.ui.platform.LocalFocusManager.current
                    val placeTerms = remember(searchTerms,filters.place) {
                        if (filters.place.isBlank()) searchTerms else searchTerms + filters.place
                    }
                    OutlinedTextField(query, { query = it; searchList.requestScrollToItem(0) },
                        Modifier.fillMaxWidth().padding(12.dp), singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                            imeAction=androidx.compose.ui.text.input.ImeAction.Search),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch={
                            history.record(query)
                            focus.clearFocus()
                        }),
                        placeholder = { Text("正文、地点、心情或日期") },
                        trailingIcon = { if (query.isNotEmpty()) TextButton({ query = ""; searchList.requestScrollToItem(0) }) { Text("清空") } })
                    FilterBar(filters,entries) { filters = it; searchList.requestScrollToItem(0) }
                    if (!searching) HistoryPanel(history) {
                        query = it
                        focus.clearFocus()
                        searchList.requestScrollToItem(0)
                    }
                    if (searching && results.isEmpty()) Text("没有匹配的记录")
                    if (searching) LazyColumn(Modifier.fillMaxWidth().imePadding(), state = searchList,
                        contentPadding = PaddingValues(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(results, key = { it.story.id }) { entry ->
                            Text(markedText(entry.localTime.toLocalDate().toString(),searchTerms), color = colors.primary)
                            StoryCard(entry, reader, revisionLoaded, Modifier.fillMaxWidth(),searchTerms,placeTerms) {
                                history.record(query)
                                focus.clearFocus()
                                selection = entry
                            }
                        }
                    }
                } else JournalRefresh(refreshable, syncing, { revision++ }) {
                    if (entries.isEmpty()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Spacer(Modifier.height(52.dp))
                            Lake(Modifier.widthIn(max = 520.dp).fillMaxWidth().aspectRatio(400f / 184))
                            if (!syncing && message == null) Text(if (home.offline) "还没有已缓存的记录" else "还没有记录", color = colors.onSurfaceVariant)
                            if (!syncing && message != null) TextButton({ revision++ }) { Text("重试") }
                        }
                    } else Timeline(grouped, reader, revisionLoaded, list, pinned, highlight, closedYears,
                        { yearOverrides[it] = it !in closedYears }, expanded,
                        latest, showAll, { showAll = !showAll }) { selection = it }
                }
                }
                if (write != null && tab == 0) ExtendedFloatingActionButton(
                    onClick = write, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp),
                    containerColor = colors.primary, contentColor = colors.onPrimary,
                    icon = { Text("＋", fontSize = 22.sp) }, text = { Text("记一笔", fontSize = 16.sp) }
                )
                }
                JournalNav(tab) { if (it == 5) profile = true else tab = it }
            }
        }
    }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun JournalRefresh(online: Boolean, syncing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit) {
    if (!online) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { content() }
        return
    }
    PullToRefreshBox(isRefreshing = syncing, onRefresh = { if (!syncing) refresh() },
        modifier = Modifier.fillMaxSize().testTag("journal-refresh"), contentAlignment = Alignment.TopCenter) {
        content()
    }
}

private fun <T> MutableList<T>.toggle(value: T) {
    if (!remove(value)) add(value)
}

internal typealias CalendarEntries = Map<Int, Map<YearMonth, List<Entry>>>

private const val PREVIEW_COUNT = 3

private fun monthIndex(grouped: CalendarEntries, years: List<Int>, expanded: List<YearMonth>,
                       target: YearMonth, latest: YearMonth?, showAll: Boolean): Int {
    var index = 0
    for ((year, byMonth) in grouped) {
        index++
        if (year in years) continue
        for ((month, items) in byMonth) {
            if (target == month) return index
            index++
            if (month in expanded) {
                val preview = month == latest && items.size > PREVIEW_COUNT
                index += if (preview && !showAll) PREVIEW_COUNT else items.size
                if (preview) index++
            }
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
    grouped: CalendarEntries, reader: JournalReader, revision: Int, state: LazyListState, pinned: List<Entry>, highlight: Entry?,
    years: List<Int>, toggleYear: (Int) -> Unit, expanded: MutableList<YearMonth>, latest: YearMonth?,
    showAll: Boolean, togglePreview: () -> Unit, open: (Entry) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxSize(), state = state,
        contentPadding = PaddingValues(start = 16.dp, end = 18.dp, bottom = 104.dp)) {
        if (pinned.isNotEmpty()) item("pinned") { PinnedStories(pinned,open) }
        if (highlight != null) item("daily-memory") {
            HomeMemory(highlight, reader, revision) { open(highlight) }
        }
        grouped.forEach { (year, byMonth) ->
            item("year-$year") {
                val total=remember(byMonth) { byMonth.values.sumOf { it.size } }
                val heading = if (LocalMotionEnabled.current) Modifier.animateItem() else Modifier
                Row(heading.fillMaxWidth().clickable { toggleYear(year) }.padding(6.dp, 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${year} 年", fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    Text("  $total 条",fontSize=12.sp,color=colors.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text(if (year in years) "展开全年 ＋" else "收起全年 －", color = colors.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            if (year !in years) byMonth.forEach { (month, items) ->
                stickyHeader("month-$month") {
                    val isOpen=month in expanded
                    val count=remember(items) { items.sumOf { it.photos.size } }
                    val cover=remember(items) { items.firstNotNullOfOrNull { it.photos.firstOrNull() } }
                    Row(Modifier.fillMaxWidth().background(colors.background).padding(vertical=3.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if(isOpen) colors.primaryContainer.copy(.55f) else colors.surfaceContainerLow)
                        .clickable { expanded.toggle(month) }.heightIn(min=48.dp).padding(12.dp, 7.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("${month.monthValue} 月", color = colors.primary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                        Text("   ${items.size} 条" + if(count>0) " · $count 张" else "",
                            color = colors.onSurfaceVariant, fontSize = 12.sp)
                        Spacer(Modifier.weight(1f))
                        if(!isOpen && cover!=null) Box(Modifier.padding(end=12.dp).size(34.dp).clip(RoundedCornerShape(9.dp))) {
                            Cover(cover,reader,revision,"月份封面",enableMotion=false)
                        }
                        val angle by animateFloatAsState(if (isOpen) 180f else 0f,
                            tween(if (LocalMotionEnabled.current) 190 else 0), label = "月份折叠")
                        FoldArrow(isOpen,angle)
                    }
                }
                val preview = month == latest && items.size > PREVIEW_COUNT
                val visible = if (preview && !showAll) items.take(PREVIEW_COUNT) else items
                if (month in expanded) {
                    itemsIndexed(visible, key = { _, entry -> "entry-${entry.story.id}" },
                        contentType = { _, _ -> "story" }) { i, entry ->
                        val day = entry.localTime.toLocalDate()
                        val first = i == 0 || items[i - 1].localTime.toLocalDate() != day
                        val card = if (LocalMotionEnabled.current) Modifier.animateItem(tween(170), tween(220), tween(130)) else Modifier
                        Row(card.fillMaxWidth().height(IntrinsicSize.Min)) {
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
                                if (!first) Box(Modifier.padding(top=17.dp,bottom=6.dp).size(7.dp)
                                    .background(colors.primary.copy(.45f),CircleShape))
                                Box(Modifier.width(1.dp).weight(1f).background(colors.outlineVariant))
                            }
                            StoryCard(entry, reader, revision, Modifier.weight(1f).padding(start = 9.dp, bottom = 16.dp)) {
                                open(entry)
                            }
                        }
                    }
                }
                if (month in expanded && preview) item("more-$month") {
                    val toggle = if (LocalMotionEnabled.current) Modifier.animateItem() else Modifier
                    TextButton(togglePreview, toggle.fillMaxWidth()) {
                        Text(if (showAll) "收起至最近三条" else "展开本月其余 ${items.size - PREVIEW_COUNT} 条")
                    }
                }
            }
        }
    }
}

@Composable
internal fun StoryCard(entry: Entry, reader: JournalReader, revision: Int, modifier: Modifier,
    terms: List<String> = emptyList(),placeTerms: List<String> = emptyList(),open: () -> Unit) {
    val s = entry.story
    val colors = MaterialTheme.colorScheme
    Surface(onClick = open, modifier = modifier, shape = RoundedCornerShape(22.dp), color = colors.surface,
        shadowElevation = if (LocalNight.current) 0.dp else 1.dp,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .50f))) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(11.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.localTime.format(clockFormat), fontSize = 14.sp, color = colors.primary, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                s.mood?.let { Text(markedText(it.moodLabel(),terms), Modifier.background(colors.secondaryContainer, CircleShape)
                    .padding(horizontal = 9.dp, vertical = 2.dp), fontSize = 13.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, color = colors.onSecondaryContainer) }
            }
            MarkLabel(reader.organizer.rows[s.id])
            if (s.content.isNotBlank()) Text(markedText(searchExcerpt(s.content,terms),terms), maxLines = 4, overflow = TextOverflow.Ellipsis,
                fontSize = 16.sp, fontFamily = LocalDisplay.current.family, fontWeight = LocalDisplay.current.weight,
                        lineHeight = LocalDisplay.current.leading(25))
            val count = entry.photos.size
            if (count >= 3) Row(Modifier.fillMaxWidth().aspectRatio(1.62f).clip(RoundedCornerShape(15.dp)),
                horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                Box(Modifier.weight(1.65f).fillMaxHeight()) { Cover(entry.photos[0],reader,revision,"照片 1") }
                Column(Modifier.weight(1f).fillMaxHeight(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    for (index in 1..2) Box(Modifier.weight(1f).fillMaxWidth()) {
                        Cover(entry.photos[index],reader,revision,"照片 ${index+1}")
                        if (index == 2 && count > 3) Box(Modifier.matchParentSize().background(Color.Black.copy(.4f)),
                            contentAlignment=Alignment.Center) { Text("+${count-3}",color=Color.White) }
                    }
                }
            } else if (count > 0) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp)),
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                entry.photos.take(3).forEachIndexed { index, photo ->
                    val ratio = if (count == 1) (photo.width.toFloat() / photo.height.coerceAtLeast(1)).coerceIn(.82f, 1.9f) else 1f
                    Box(Modifier.weight(1f).aspectRatio(ratio).background(colors.outlineVariant.copy(.42f)),
                        contentAlignment = Alignment.Center) {
                        val bytes by produceState<ByteArray?>(null, reader, photo.id, revision) {
                            value = reader.thumbnail(photo.id)
                        }
                        if (bytes != null) {
                            AsyncImage(bytes, "照片 ${index + 1}", reader.images, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                        } else Text("照片", fontSize = 12.sp, color = colors.onSurfaceVariant)
                        MotionBadge(reader, photo)
                    }
                }
            }
            s.place?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    JournalGlyph(2, colors.tertiary, Modifier.size(15.dp))
                    Text(markedText(searchExcerpt(it,placeTerms),placeTerms), Modifier.padding(start = 5.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        fontSize = 13.sp, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
