package cn.liuguang.nativeapp

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import java.time.format.DateTimeFormatter
import java.util.Locale
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.platform.LocalContext
import coil.request.ImageRequest

@Composable
internal fun DetailPage(
    initial: Entry, reader: JournalReader, expired: () -> Unit, back: () -> Unit,
    offline: Boolean = false, canHide: Boolean = true, onRemoved: (Boolean) -> Unit = {},
    visibleEntries: List<Entry> = emptyList(),
    outbox: Outbox? = null, photosChanged: () -> Unit = {}, changed: (Entry?) -> Unit
) {
    var current by remember { mutableStateOf<RemoteEntry?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewer by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(initial.story.id, attempt) {
        if (offline) return@LaunchedEffect
        error = null
        try {
            val updated = reader.detail(initial.story.id)
            current = updated
            changed(updated.entry)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            when {
                e.needsLogin() -> expired()
                e is ApiFailure && e.status == 404 -> changed(null)
                else -> error = "暂时无法更新，正在显示本机记录"
            }
        }
    }
    val data = current
    val entry = data?.entry ?: initial
    val s = entry.story
    var organizing by remember(s.id) { mutableStateOf(false) }
    if (organizing) OrganizeDialog(reader.organizer,setOf(s.id),visibleEntries) { organizing = false }
    val colors = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    val index = viewer
    var editing by remember { mutableStateOf(false) }
    var managing by remember { mutableStateOf(false) }
    if (managing && data != null && outbox != null) {
        PhotoManager(entry, reader, outbox, expired, { managing = false }, back) { updated ->
            if (entry.photos.size != updated.photos.size) photosChanged()
            current = data.copy(entry = updated, links = data.links.filterKeys { key -> updated.photos.any { it.id == key } })
            changed(updated)
        }
        return
    }
    if (editing) {
        EditPage(entry, reader, expired, { editing = false; if (!offline && entry.story.id in reader.edits.ids) attempt++ }, offline) {
            editing = false
            current = it
            changed(it?.entry)
        }
        return
    }
    BackHandler { if (viewer != null) viewer = null else back() }
    if (index != null && data == null && entry.photos.isNotEmpty()) {
        PhotoPager(entry.photos.size, index.coerceIn(entry.photos.indices), { viewer = null },
            canHold = { page ->
                val photo = entry.photos[page]
                produceState(false,photo) {
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { reader.motion.cached(photo) }
                }.value
            }, preview = { page ->
                MotionButton(entry.photos[page],library=reader.motion,offline=true,held=true) { error("offline") }
            }, action = { page ->
            MotionButton(entry.photos[page], library = reader.motion, offline = true) { error("offline") }
        }, footer = { page,visible ->
            if (visible) Row {
                PhotoStoryButton(reader,entry.photos[page])
                FavoriteButton(reader.favorites,entry.photos[page])
                key(page) { PhotoInfo(entry.photos[page],entry,null,reader) }
            }
        }) { page ->
            val photo = entry.photos[page]
            val bytes by produceState<ByteArray?>(null, photo.id) { value = reader.cachedThumbnail(photo.id) }
            if (bytes == null) Text("此照片尚未缓存", color = Color.White)
            else AsyncImage(bytes, "离线照片 ${page + 1}", reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
        return
    }
    if (index != null && data != null) {
        PhotoViewer(data.entry.photos, reader, index, { data.links[it] }, { data.entry }) { viewer = null }
        return
    }
    Column(Modifier.photoEntrance().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton(back) { Text("‹  返回时光") }
            Spacer(Modifier.weight(1f))
            if (s.edits > 0) Text("已编辑 ${s.edits} 次", Modifier.weight(1f),maxLines = 1,fontSize = 12.sp, color = colors.onSurfaceVariant)
            TextButton({ organizing = true }) { Text("整理") }
            if (data != null || offline) TextButton({ editing = true }) {
                Text(if (s.id in reader.edits.ids) "继续修改" else if (offline) "离线编辑" else "编辑")
            }
            if (data != null && !offline && canHide) {
                HideAction(entry, reader, expired, { changed(null) }) { onRemoved(false) }
            }
        }
        LazyColumn(Modifier.widthIn(max = 660.dp).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(20.dp, 10.dp, 20.dp, 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Text(entry.localTime.format(DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日", Locale.CHINA)),
                    fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(listOfNotNull(entry.localTime.format(DateTimeFormatter.ofPattern("EEEE", Locale.CHINA)) +
                    "  " + entry.localTime.format(LocalDisplay.current.clock),
                    s.mood?.moodLabel()).joinToString("    "), color = colors.primary,
                    modifier = Modifier.padding(top = 8.dp), fontSize = 14.sp)
            }
            s.place?.let { item { Text(it, color = colors.onSurfaceVariant, fontSize = 14.sp) } }
            if (data != null && !offline && outbox != null) item {
                OutlinedButton({ managing = true }, Modifier.fillMaxWidth(), enabled = canHide) {
                    Text(if (canHide) "管理照片 · ${entry.photos.size} 张" else "照片同步中")
                }
            }
            if (s.id in reader.edits.ids) item {
                Text("有本机修改尚未提交，下方仍显示上次同步的内容。", color = colors.primary)
            }
            if (s.content.isNotBlank()) item {
                SelectionContainer { Text(s.content, fontSize = 18.sp, fontFamily = LocalDisplay.current.family, fontWeight = LocalDisplay.current.weight,
                        lineHeight = LocalDisplay.current.leading(31)) }
            }
            if (offline && entry.photos.isNotEmpty()) item {
                Text("点开可浏览本机缩略图和已缓存的实况", fontSize = 13.sp, color = colors.onSurfaceVariant)
            }
            if (error != null) item {
                TextButton({ attempt++ }) { Text("$error · 重试") }
            }
            itemsIndexed(entry.photos, key = { _, photo -> photo.id }) { i, photo ->
                val signed = data?.links?.get(photo.id)
                LaunchedEffect(reader, photo.id, signed, offline) {
                    if (!offline && signed != null) {
                        try { reader.inspectMotion(photo,signed) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { /* Keep manual playback available. */ }
                    }
                }
                val ratio = (photo.width.toFloat() / photo.height.coerceAtLeast(1)).coerceIn(.55f, 2.2f)
                Box(Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(18.dp))
                    .background(colors.outlineVariant.copy(.35f)).clickable(enabled = signed != null || offline || error != null) { viewer = i },
                    contentAlignment = Alignment.Center) {
                    val bytes by produceState<ByteArray?>(null, reader, photo.id) { value = reader.thumbnail(photo.id) }
                    if (bytes != null) AsyncImage(bytes, null, reader.images,
                        Modifier.matchParentSize(), contentScale = ContentScale.Fit)
                    else if (offline) Text("此照片尚未缓存", color = colors.onSurfaceVariant)
                    if (signed != null) LargePhoto(reader, photo, signed, false, "查看照片 ${i+1}", showPreview = false)
                    MotionBadge(reader,photo,crop=false,offline=offline,signed=signed)
                }
            }
            if (data != null && !offline && canHide) item {
                DeleteAction(entry, reader, expired, { changed(null) }) { onRemoved(true) }
            }
        }
    }
}

@Composable
internal fun LargePhoto(reader: JournalReader, photo: Photo, urls: Links, original: Boolean, label: String, showPreview: Boolean = true) {
    val context = LocalContext.current
    var retry by remember(photo.id) { mutableIntStateOf(0) }
    var failed by remember(photo.id, urls, original, retry) { mutableStateOf(false) }
    var loading by remember(photo.id, urls, original, retry) { mutableStateOf(true) }
    val request = remember(photo.id, urls, original, retry) {
        val url = runCatching { reader.imageUrl(photo, urls, original) }.getOrNull()
        ImageRequest.Builder(context).data(url).apply {
            if (original) {
                val edge = previewEdge(Runtime.getRuntime().maxMemory())
                size(edge, edge)
            }
        }.build()
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (showPreview && loading) key(photo.id) {
            val preview by produceState<ByteArray?>(null, reader, photo.id) {
                value = reader.cachedThumbnail(photo.id)
            }
            preview?.let {
                AsyncImage(it, null, reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
        if (!failed) key(photo.id, retry) {
            AsyncImage(request, label, reader.images, Modifier.fillMaxSize(),
                onSuccess = { loading = false }, onError = { failed = true }, contentScale = ContentScale.Fit)
        }
        if (failed) FilledTonalButton({ retry++ }) { Text("加载失败，点此重试") }
        else if (loading) CircularProgressIndicator(Modifier.align(Alignment.BottomCenter).padding(12.dp).size(24.dp))
    }
}

@Composable
internal fun Modifier.photoEntrance(): Modifier {
    if (!LocalMotionEnabled.current) return this
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(190)) }
    return graphicsLayer {
        alpha = progress.value
        scaleX = .965f + .035f * progress.value
        scaleY = scaleX
    }
}

@Composable
internal fun PhotoViewer(photos: List<Photo>, reader: JournalReader, start: Int,
    links: (Long) -> Links?, owner: (Photo) -> Entry, open: ((Entry) -> Unit)? = null,
    viewed: (Photo) -> Unit = {}, close: () -> Unit) {
    var original by remember { mutableStateOf<Int?>(null) }
    PhotoPager(photos.size, start, close, canHold = { page ->
        val photo = photos[page]
        if (links(photo.id) != null) reader.motion.known(photo)
        else key(photo) { produceState(false) {
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { reader.motion.cached(photo) }
        }.value }
    }, preview = { page ->
        val photo = photos[page]
        val urls = links(photo.id)
        MotionButton(photo,temporary=true,library=reader.motion,offline=urls==null,held=true) {
            reader.originalFile(photo,requireNotNull(urls)).file
        }
    }, action = { page ->
        val photo = photos[page]
        val urls = links(photo.id)
        MotionButton(photo, temporary = true, library = reader.motion,offline=urls==null) {
            reader.originalFile(photo, requireNotNull(urls)).file
        }
        if (urls != null) TextButton({ original = if (original == page) null else page }) {
            Text(if (original == page) "看展示图" else "查看原图", color = Color.White)
        }
    }, onPageChange = { original = null; viewed(photos[it]) }, footer = { page, visible ->
        val photo = photos[page]
        val urls = links(photo.id)
        val entry = owner(photo)
        if (visible) Row(verticalAlignment = Alignment.CenterVertically) {
            if (open != null) TextButton({ open(entry) }) {
                Text("${entry.localTime.toLocalDate()} · 查看记录", color = Color.White)
            }
            FavoriteButton(reader.favorites,photo)
            key(photo) { PhotoInfo(photo,entry,urls,reader) }
        }
        if (urls != null) PhotoExport(photo, urls, reader, visible)
        else if (visible) PhotoStoryButton(reader,photo)
    }) { page ->
        val photo = photos[page]
        val urls = links(photo.id)
        if (urls != null) LargePhoto(reader, photo, urls, original == page, "照片 ${page + 1}")
        else {
            val bytes by produceState<ByteArray?>(null,photo.id) { value = reader.cachedThumbnail(photo.id) }
            if (bytes == null) Text("此照片尚未缓存", color = Color.White)
            else AsyncImage(bytes, "离线照片 ${page + 1}", reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

@Composable
internal fun PhotoPager(
    count: Int, start: Int, close: () -> Unit, action: @Composable (Int) -> Unit,
    canHold: @Composable (Int) -> Boolean = { false }, preview: @Composable (Int) -> Unit = {},
    onPageChange: (Int) -> Unit = {}, footer: @Composable (Int, Boolean) -> Unit = { _, _ -> }, content: @Composable (Int) -> Unit
) {
    val pager = rememberPagerState(initialPage = start, pageCount = { count })
    LaunchedEffect(pager.currentPage) { onPageChange(pager.currentPage) }
    var scale by remember(pager.currentPage) { mutableFloatStateOf(1f) }
    var offset by remember(pager.currentPage) { mutableStateOf(Offset.Zero) }
    var controls by remember { mutableStateOf(true) }
    var held by remember(pager.currentPage) { mutableStateOf(false) }
    val play = remember(pager.currentPage) { InlinePlayback() }
    StopOnBackground(play)
    val playable = canHold(pager.currentPage)
    var pull by remember { mutableFloatStateOf(0f) }
    val dismiss by rememberUpdatedState(close)
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: activity?.window
    if (!controls && window != null) DisposableEffect(window, view) {
        val bars = WindowCompat.getInsetsController(window, view)
        val old = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = old
        }
    }
    Column(Modifier.fillMaxSize().background(if (controls) Color(0xFF191615) else Color.Black)
        .then(if (controls) Modifier.safeDrawingPadding() else Modifier), horizontalAlignment = Alignment.CenterHorizontally) {
        if (controls) Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(close) { Text("关闭", color = Color.White) }
            Spacer(Modifier.weight(1f))
            Text("${pager.currentPage + 1} / $count", color = Color.White)
            Spacer(Modifier.weight(1f))
            if (play.playing) PlaybackActions(play)
            else CompositionLocalProvider(LocalPlayback provides play) { action(pager.currentPage) }
        }
        HorizontalPager(pager, Modifier.weight(1f).photoEntrance().graphicsLayer { translationY = pull },
            userScrollEnabled = scale <= 1f) { page ->
            val current = page == pager.currentPage
            var bounds by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
            fun clamp(point: Offset): Offset {
                val x = bounds.width * (scale - 1) / 2
                val y = bounds.height * (scale - 1) / 2
                return Offset(point.x.coerceIn(-x, x), point.y.coerceIn(-y, y))
            }
            val zoom = rememberTransformableState { factor, pan, _ ->
                val previous = scale
                scale = (scale * factor).coerceIn(1f, 5f)
                offset = clamp(offset * (scale / previous) + pan)
            }
            Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { bounds = it }
                .pointerInput(page, current, scale <= 1f) {
                    if (!current || scale > 1f) return@pointerInput
                    val threshold = 96.dp.toPx()
                    try {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var dragging = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val finger = event.changes.singleOrNull() ?: break
                                if (finger.id != down.id || finger.isConsumed) break
                                if (!finger.pressed) {
                                    if (dragging && pull >= threshold) dismiss()
                                    break
                                }
                                val delta = finger.position - down.position
                                if (!dragging && delta.getDistance() > viewConfiguration.touchSlop) {
                                    if (delta.y <= kotlin.math.abs(delta.x)) break
                                    dragging = true
                                }
                                if (dragging) {
                                    pull = delta.y.coerceAtLeast(0f)
                                    finger.consume()
                                }
                            }
                            pull = 0f
                        }
                    } finally { pull = 0f }
                }
                .pointerInput(page, current, playable, scale <= 1f) {
                    if (!current) return@pointerInput
                    detectTapGestures(
                        onPress = { try { tryAwaitRelease() } finally { held = false } },
                        onLongPress = if (playable && scale <= 1f) ({ _: Offset -> held = true }) else null,
                        onTap = { controls = !controls }, onDoubleTap = { tap ->
                        scale = if (scale > 1f) 1f else 2.5f
                        offset = clamp((Offset(size.width / 2f, size.height / 2f) - tap) * (scale - 1f))
                    })
                }
                .transformable(state = zoom, canPan = { scale > 1f })
                .graphicsLayer {
                    if (current) {
                        scaleX = scale
                        scaleY = scale
                        val dx = size.width * (scale - 1f) / 2
                        val dy = size.height * (scale - 1f) / 2
                        translationX = offset.x.coerceIn(-dx, dx)
                        translationY = offset.y.coerceIn(-dy, dy)
                    }
                }) {
                content(page)
                if (current && (play.playing || held && playable)) Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                    CompositionLocalProvider(LocalPlayback provides play) { preview(page) }
                }
            }
        }
        footer(pager.currentPage, controls)
        if (controls) {
            if (scale > 1f) TextButton({ scale = 1f; offset = Offset.Zero }) {
                Text("恢复大小", color = Color.White)
            } else Text((if (playable) "长按播放 · 松开停止" else "单击隐藏 · 双击放大") + " · 下滑关闭" + if (count > 1) " · 左右切换" else "",
                Modifier.padding(vertical = 14.dp), color = Color.White.copy(.75f), fontSize = 12.sp)
        }
    }
}
