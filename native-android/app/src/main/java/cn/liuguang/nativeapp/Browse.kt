package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import java.time.format.DateTimeFormatter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import coil.compose.AsyncImage
import kotlin.math.*

@Composable
internal fun Cover(photo: Photo, reader: JournalReader, revision: Int, label: String, placeholder: Boolean = true,
    enableMotion: Boolean = true,wall:Boolean=false,hideBadge:Boolean=false) {
    val bytes by produceState<ByteArray?>(null, reader, photo.id, revision) { value = reader.thumbnail(photo.id) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.secondaryContainer), Alignment.Center) {
        if (bytes != null) AsyncImage(bytes, label, reader.images, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (placeholder) Text("照片", fontSize = 12.sp)
        if(!hideBadge) MotionBadge(reader,photo,enabled=enableMotion,wall=wall)
    }
}

@Composable
internal fun PhotoWall(photos: List<Entry>, reader: JournalReader, revision: Int,
                       state: LazyGridState, offline: Boolean, open: (Entry) -> Unit) {
    var starred by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var live by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var jump by remember { mutableStateOf(false) }
    var selecting by remember(reader) { mutableStateOf(false) }
    var chosen by remember(reader) { mutableStateOf(listOf<Photo>()) }
    val context = androidx.compose.ui.platform.LocalContext.current
    fun finishSelection() { chosen = emptyList(); selecting = false }
    androidx.activity.compose.BackHandler(selecting) { finishSelection() }
    val albums = remember(photos,reader.albums.groups,reader.organizer.rows) {
        wallAlbums(photos,reader.albums.groups,reader.organizer.rows)
    }
    var current by remember(reader) { mutableStateOf<WallAlbum?>(null) }
    val album = current?.takeIf { it in albums }
    var picking by remember { mutableStateOf(false) }
    val ids = chosen.mapTo(mutableSetOf()) { it.albumKey }
    var managing by remember(album) { mutableStateOf(false) }
    if (managing && album != null && !album.tag) {
        val members = remember(photos,album,albums) {
            photos.flatMap { it.photos }.filter { it.albumKey in albums.getValue(album) }
        }
        ManageAlbum(album.name,members,reader,revision,{ managing = false }) {
            current = it
            managing = false
        }
    }
    if (picking) WallAlbumPicker(albums,selecting,
        remember(photos) { photos.flatMap { it.photos }.associateBy { it.albumKey } },reader,revision,{ picking = false }) { target ->
        picking = false
        if (selecting && target != null) {
            reader.albums.update(target.name,ids,true)
            android.widget.Toast.makeText(context,"已加入「${target.name}」",android.widget.Toast.LENGTH_SHORT).show()
            finishSelection()
        } else {
            current = target
            state.requestScrollToItem(0)
        }
    }
    val favorites = reader.favorites.keys
    val detected = if (live) reader.motion.detected() else emptySet()
    val members = album?.let { albums[it] }
    val months = remember(photos,starred,live,if (starred) favorites else null,detected,members) {
        wallMonths(photos,if (starred) favorites else null,if (live) detected else null,members)
    }
    LaunchedEffect(months,album) {
        if (current != album) { current = null; finishSelection() }
        if (chosen.isNotEmpty()) {
            val visible = months.values.flatten().flatMap { it.photos }.associateBy { it.albumKey }
            chosen = chosen.mapNotNull { visible[it.albumKey] }
        }
    }
    val preferences=remember(reader) { context.getSharedPreferences("wall-layout-${reader.userId}",0) }
    var compact by remember(reader) { mutableStateOf(preferences.getBoolean("compact",false)) }
    val total=remember(months) { months.values.sumOf { group -> group.sumOf { it.photos.size } } }
    var collapsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(listOf<String>()) }
    var viewing by remember(reader) { mutableStateOf<Long?>(null) }
    viewing?.let { id ->
        // Keep the current sequence stable while unpinning or detecting a motion photo.
        val records = remember(id,photos,collapsed) {
            months.filterKeys { it.toString() !in collapsed }.values.flatten()
        }
        val ordered = remember(records) { records.flatMap { it.photos } }
        val start = remember(ordered,id) { ordered.indexOfFirst { it.id == id } }
        val owners = remember(photos) { photos.associateBy { it.story.id } }
        if (start < 0) LaunchedEffect(id) { viewing = null }
        else key(ordered) {
            androidx.compose.ui.window.Dialog({ viewing = null },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
                PhotoViewer(ordered,reader,start,
                    links = { if (offline) null else reader.photoLinks(it) },
                    owner = { owners.getValue(it.storyId) },
                    open = { viewing = null; open(it) }) { viewing = null }
            }
        }
    }
    if (jump) MonthPicker(months.keys.toList(),{ jump = false }) { target ->
        jump = false
        collapsed = collapsed - target.toString()
        state.requestScrollToItem(monthIndex(months,collapsed,target))
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),
            verticalAlignment=Alignment.CenterVertically) {
            if (!selecting) {
                FilterChip(starred,{ starred = !starred; state.requestScrollToItem(0) },{ Text("收藏夹") })
                FilterChip(live,{ live = !live; state.requestScrollToItem(0) },{ Text("实况") })
                FilterChip(album != null,{ picking = true },{ Text("相册") })
            } else {
                Text(if (offline) "已选 ${ids.size} / 20" else "按点选顺序导出",fontSize=13.sp)
                val anchor=chosen.lastOrNull()
                val siblings=remember(months,anchor) {
                    months.values.asSequence().flatten().firstOrNull { it.story.id==anchor?.storyId }?.photos.orEmpty()
                }
                val next=remember(chosen,siblings) { completeWallSelection(chosen,siblings) }
                TextButton({
                    if(next!=null) chosen=next
                    else android.widget.Toast.makeText(context,"选同条会超过 20 张，已保留原选择",android.widget.Toast.LENGTH_SHORT).show()
                },enabled=anchor!=null && next!=chosen,contentPadding=PaddingValues(horizontal=5.dp)) { Text("选同条") }
            }
            Spacer(Modifier.weight(1f))
            TextButton({ if (selecting) finishSelection() else selecting = true },Modifier.width(48.dp),contentPadding=PaddingValues(0.dp)) {
                Text(if (selecting) "取消" else "多选")
            }
            TextButton({ jump = true },enabled=months.isNotEmpty(),contentPadding=PaddingValues(0.dp)) { Text("跳转年月") }
        }
        if (album != null && !selecting) Row(Modifier.fillMaxWidth()) {
            TextButton({ current = null; state.requestScrollToItem(0) },Modifier.weight(1f)) {
                Text((if (album.tag) "#" else "") + album.name + "  ·  ${total} 张  ×")
            }
            if (!album.tag) TextButton({ managing = true }) { Text("管理相册") }
        }
        if (selecting) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
                val saved = ids.isNotEmpty() && favorites.containsAll(ids)
                TextButton({ reader.favorites.setSaved(ids,!saved); finishSelection() },enabled=ids.isNotEmpty()) {
                    Text(if (saved) "取消收藏" else "批量收藏")
                }
                TextButton({ picking = true },enabled=ids.isNotEmpty()) { Text("加入相册") }
                if (album != null && !album.tag) TextButton({
                    reader.albums.update(album.name,ids,false)
                    finishSelection()
                },enabled=ids.isNotEmpty()) { Text("移出相册") }
            }
            if (!offline) BatchBar(chosen,reader,::finishSelection)
        }
        if (!selecting && (starred || live || album!=null)) Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Text("筛选结果 · $total 张",Modifier.weight(1f),style=MaterialTheme.typography.labelLarge)
            TextButton({ starred=false;live=false;current=null;state.requestScrollToItem(0) }) { Text("清除筛选") }
        }
        if (starred && reader.favorites.waiting) Text("收藏更改待同步，联网后下拉刷新",Modifier.padding(8.dp),fontSize=12.sp)
        if (months.isEmpty()) Text(when {
            photos.isEmpty() -> "还没有照片"
            album != null -> "相册中没有符合当前筛选条件的照片"
            starred && live -> "收藏中还没有已识别的实况照片"
            starred -> "打开大图点「收藏」，就能在这里找到它"
            else -> "没有已识别的实况照片，可在大图中点「查实况」"
        }, Modifier.padding(24.dp))
        CompositionLocalProvider(LocalPhotoOffline provides offline) {
        WallGrid(months,compact,{
            compact = !compact
            preferences.edit().putBoolean("compact",compact).apply()
        },collapsed,{ collapsed = it },reader,revision,state,
            if (selecting) chosen else null) { photo ->
            when {
                !selecting -> viewing = photo.id
                photo in chosen -> chosen = chosen - photo
                chosen.size >= 20 -> android.widget.Toast.makeText(context,"一次最多选择 20 张",android.widget.Toast.LENGTH_SHORT).show()
                else -> chosen = chosen + photo
            }
        }
        }
    }
}

@Composable
private fun WallGrid(months: Map<java.time.YearMonth,List<Entry>>,compact: Boolean,toggle: () -> Unit,
                     collapsed: List<String>,fold: (List<String>) -> Unit,reader: JournalReader,revision: Int,
                     state: LazyGridState,chosen: List<Photo>?,view: (Photo) -> Unit) {
    val palette = listOf(Color(0xffc26743), Color(0xff308777), Color(0xff7666ad), Color(0xffb78328))
    LazyVerticalGrid(GridCells.Adaptive(if (compact) 74.dp else 98.dp), modifier = Modifier.fillMaxSize(),
        state = state, contentPadding = PaddingValues(start=10.dp,end=10.dp,bottom=94.dp),
        horizontalArrangement = Arrangement.spacedBy(if(compact) 3.dp else 5.dp),
        verticalArrangement = Arrangement.spacedBy(if(compact) 3.dp else 5.dp)) {
        if (months.isNotEmpty()) item("wall-controls",span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                val anyFolded = months.keys.any { it.toString() in collapsed }
                TextButton({ fold(if (anyFolded) emptyList() else months.keys.map { it.toString() }) }) {
                    Text(if (anyFolded) "全部展开" else "全部收起")
                }
                TextButton(toggle) { Text(if (compact) "放大缩略图" else "紧凑排列") }
            }
        }
        months.forEach { (month, records) ->
            val name = month.toString()
            val folded = name in collapsed
            stickyHeader("month-$month") {
                WallHeading(month,records,folded,reader,revision) {
                    fold(if(folded) collapsed-name else collapsed+name)
                }
            }
            if (folded) return@forEach
            records.forEachIndexed { index, entry ->
                val tint = palette[index % palette.size]
                val count = entry.photos.size
                val date=entry.localTime.toLocalDate()
                val firstDay=index==0 || records[index-1].localTime.toLocalDate()!=date
                items(count, key = { entry.photos[it].id }) { i ->
                    val tile = if (LocalDisplay.current.motion) Modifier.animateItem() else Modifier
                    Box(tile.aspectRatio(1f).clip(RoundedCornerShape(if(compact) 7.dp else 12.dp)).clickable { view(entry.photos[i]) }) {
                        Cover(entry.photos[i], reader, revision, "${entry.localTime.toLocalDate()} 的照片",
                            enableMotion = chosen == null,wall=true,hideBadge=chosen!=null)
                        if (chosen != null) {
                            val n = chosen.indexOf(entry.photos[i]) + 1
                            if (n > 0) Box(Modifier.fillMaxSize().background(Color.Black.copy(.32f)))
                            Text(if (n > 0) n.toString() else "○",Modifier.align(Alignment.TopEnd).padding(5.dp)
                                .background(if (n>0) MaterialTheme.colorScheme.primary else Color.Black.copy(.6f),
                                    RoundedCornerShape(12.dp)).padding(horizontal=7.dp),color=Color.White)
                        } else if (reader.favorites.contains(entry.photos[i])) Text("★",Modifier.align(Alignment.TopEnd)
                            .padding(5.dp).background(Color.Black.copy(.55f),RoundedCornerShape(10.dp))
                            .padding(horizontal=5.dp),color=Color(0xffffda87))
                        WallCaption(if(firstDay && i==0) date.dayOfMonth else null,i,count,tint,compact)
                    }
                }
            }
        }
    }
}

internal class MapCamera {
    var filter by mutableStateOf(TripFilter())
    var x by mutableDoubleStateOf(.5)
    var y by mutableDoubleStateOf(.5)
    var zoom by mutableDoubleStateOf(0.0)
    val world get() = 256 * 2.0.pow(zoom)
    fun fit(pins: List<Pin>, width: Double, height: Double) {
        val left = pins.minOf { it.x }
        val top = pins.minOf { it.y }
        val dx = pins.maxOf { it.x } - left
        val dy = pins.maxOf { it.y } - top
        x = left + dx/2
        y = top + dy/2
        zoom = log2(min(width / max(dx, 1e-8), height / max(dy, 1e-8)) / 256).coerceIn(1.0, 15.0)
    }
}

@Composable
internal fun Footprints(pins: List<Pin>, camera: MapCamera, reader: JournalReader, revision: Int,
                        offline: Boolean, open: (Entry) -> Unit, route: Boolean = false, fog: Boolean = false) {
    if (pins.isEmpty()) {
        Text("还没有带地点坐标的照片记录", Modifier.padding(28.dp))
        return
    }
    var replay by remember(pins) { mutableStateOf(false) }
    if (replay && pins.size > 1) {
        FootprintReplay(pins,reader,revision,offline,open) { replay=false }
        return
    }
    FootprintMap(pins,camera,reader,revision,offline,open,route,fog,launchReplay={ replay=true })
}

@Composable
internal fun FootprintMap(pins: List<Pin>, camera: MapCamera, reader: JournalReader, revision: Int,
                          offline: Boolean, open: (Entry) -> Unit, route: Boolean = false, fog: Boolean = false,
                          playback: ReplayCursor? = null, launchReplay: (() -> Unit)? = null) {
    var group by remember(pins) { mutableStateOf(emptyList<Pin>()) }
    val index=remember(pins) {
        mutableStateOf(if(pins.size<512) PinIndex(pins) else null)
    }
    LaunchedEffect(index) {
        if(index.value==null) index.value=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            PinIndex(pins)
        }
    }
    if (group.isNotEmpty()) AlertDialog(onDismissRequest = { group = emptyList() },
        title = { Text("附近的 ${group.size} 条记录 · ${group.sumOf { it.entry.photos.size }} 张") },
        text = {
            LazyColumn(Modifier.heightIn(max = 400.dp)) {
                items(group, key = { it.entry.story.id }) { pin ->
                    val entry = pin.entry
                    Row(Modifier.fillMaxWidth().clickable { open(entry) }.padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(54.dp).clip(RoundedCornerShape(9.dp))) {
                            Cover(entry.photos.first(), reader, revision, "首图")
                        }
                        Column(Modifier.weight(1f).padding(start = 10.dp)) {
                            Text(entry.localTime.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")) +
                                " · ${entry.photos.size} 张", color = MaterialTheme.colorScheme.primary)
                            Text(entry.story.place ?: entry.story.content, maxLines = 2)
                        }
                    }
                }
            }
        }, dismissButton = {
            if (camera.zoom<18 && group.any { it.x != group.first().x || it.y != group.first().y }) TextButton({
                playback?.manual()
                val closer=(camera.zoom+1).coerceAtMost(18.0)
                camera.fit(group,180.0,210.0)
                camera.zoom=max(closer,camera.zoom)
                group = emptyList()
            }) { Text("放大这片区域") }
        }, confirmButton = { TextButton({ group = emptyList() }) { Text("关闭") } })
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(MaterialTheme.colorScheme.surfaceVariant)) {
        val w = maxWidth.value.toDouble()
        val h = maxHeight.value.toDouble()
        fun fit() = camera.fit(pins, max(w-90, 1.0), max(h-130, 1.0))
        LaunchedEffect(camera) { if (camera.zoom == 0.0) fit() }
        val density = LocalDensity.current.density
        val frame by mapViewport(camera)
        var failed by remember(offline) { mutableStateOf(false) }
        var retry by remember { mutableIntStateOf(0) }
        Box(Modifier.fillMaxSize().pointerInput(camera, w, h) {
            detectTransformGestures { center, pan, scale, _ ->
                playback?.manual()
                val old = camera.world
                camera.zoom = (camera.zoom + log2(scale.toDouble())).coerceIn(1.0, 18.0)
                val factor = 1/old - 1/camera.world
                camera.x = (camera.x + (center.x/density-w/2)*factor - pan.x/density/camera.world).coerceIn(0.0, 1.0)
                camera.y = (camera.y + (center.y/density-h/2)*factor - pan.y/density/camera.world).coerceIn(0.0, 1.0)
            }
        }) {
            if (!offline && frame.zoom > 0) {
                MapTiles(camera, frame, w, h, density, reader,retry) { failed = it }
            }
            val window=frame.markerWindow()
            val source=index.value
            val clusters=remember(source,window,w,h) {
                if(frame.zoom<=0 || source==null) emptyList() else source.clusters(window,w,h)
            }
            if (fog && frame.zoom > 0) FogLayer(clusters,window,camera,density)
            if (route) TripLine(pins,camera)
            if (playback != null) TripLine(playback.trail(),camera)
            val liveWorld=remember(camera) { derivedStateOf { camera.world } }
            clusters.forEach { nearby ->
                val pin = nearby.first()
                key(pin.entry.story.id) {
                val total=remember(nearby) { nearby.sumOf { it.entry.photos.size } }

                Surface(onClick = { if (nearby.size == 1) open(pin.entry) else group = nearby },
                    modifier = Modifier.size(48.dp).graphicsLayer {
                        val world=liveWorld.value
                        translationX = (((pin.x-camera.x)*world+w/2-24)*density).toFloat()
                        translationY = (((pin.y-camera.y)*world+h/2-24)*density).toFloat()
                    },
                    shape = RoundedCornerShape(13.dp), border = BorderStroke(2.dp, Color.White), shadowElevation = 4.dp) {
                    Box {
                        Cover(pin.entry.photos.first(), reader, revision, pin.entry.story.place ?: "足迹照片",enableMotion=false,hideBadge=true)
                        if (route && (pins.first() in nearby || pins.last() in nearby)) {
                            val label = if (pins.first() in nearby && pins.last() in nearby) "起终" else if (pins.first() in nearby) "起" else "终"
                            Text(label,Modifier.align(Alignment.TopStart).background(Color.Black.copy(.7f)).padding(horizontal=4.dp),
                                color=Color.White,fontSize=11.sp)
                        }
                        if (nearby.size > 1) Text("${total}张", Modifier.align(Alignment.BottomEnd)
                            .background(MaterialTheme.colorScheme.primary).padding(horizontal = 5.dp),
                            color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.sp)
                    }
                }
                }
            }
        }
        Surface(Modifier.align(Alignment.BottomCenter).padding(8.dp), shape = RoundedCornerShape(22.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment = Alignment.CenterVertically) {
                TextButton({ playback?.manual(); camera.zoom = max(1.0,camera.zoom-1) },
                    Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)) { Text("−") }
                if (playback != null) TextButton({ playback.seek(playback.index) }) { Text("回到本站") }
                else TextButton({ fit() }) { Text("查看全部") }
                TextButton({ playback?.manual(); camera.zoom = min(18.0,camera.zoom+1) },
                    Modifier.width(44.dp),contentPadding=PaddingValues(0.dp)) { Text("＋") }
                if (launchReplay != null && pins.size>1) TextButton(launchReplay,contentPadding=PaddingValues(4.dp)) {
                    Text("回放")
                }
                if(offline) Text("离线", Modifier.padding(end = 12.dp), fontSize = 11.sp)
            }
        }
        if(!offline) Surface(Modifier.align(Alignment.BottomStart).padding(start=4.dp,bottom=66.dp),
            color=MaterialTheme.colorScheme.surface.copy(alpha=.86f),shape=RoundedCornerShape(6.dp)) {
            Text("© 高德地图",Modifier.padding(horizontal=5.dp),fontSize=11.sp)
        }
        if (failed || offline) Surface(Modifier.align(Alignment.TopCenter), shape = RoundedCornerShape(10.dp)) {
            if(offline) Text("离线 · 只显示照片位置", Modifier.padding(8.dp))
            else TextButton({ failed=false;retry++ }) { Text("部分底图加载失败 · 重试") }
        }
    }
}
