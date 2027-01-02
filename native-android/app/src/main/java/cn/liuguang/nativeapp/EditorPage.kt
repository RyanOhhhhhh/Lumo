package cn.liuguang.nativeapp

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateFormat = DateTimeFormatter.ofPattern("yyyy 年 M 月 d 日  HH:mm", Locale.CHINA)

internal fun chooseDate(context: Context, current: LocalDateTime?, done: (LocalDateTime) -> Unit) {
    val time = current ?: LocalDateTime.now()
    DatePickerDialog(context, { _, year, month, day ->
        TimePickerDialog(context, { _, hour, minute ->
            done(LocalDateTime.of(year, month + 1, day, hour, minute))
        }, time.hour, time.minute, true).show()
    }, time.year, time.monthValue - 1, time.dayOfMonth).show()
}

@Composable
internal fun EditorPage(editor: Editor, actions: MediaActions, reader: JournalReader? = null) {
    val colors = MaterialTheme.colorScheme
    val draft = editor.draft
    val enabled = editor.editable
    val openAlbum = rememberAlbumPicker(editor.user, actions.pick) { editor.importPhotos(it.uris, matched = it.pairs) }
    val waiting = editor.importing || editor.sending || editor.switching
    var drafts by remember(editor) { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var mood by remember { mutableStateOf(false) }
    var picking by remember(editor) { mutableStateOf(false) }
    var preview by remember(editor) { mutableStateOf<Int?>(null) }
    var removal by remember(editor) { mutableStateOf<Attachment?>(null) }
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var grouping by remember(editor,draft.key,draft.photos) { mutableStateOf(false) }
    if (grouping && enabled) GroupPreview(editor) { grouping = false }
    if (drafts) DraftShelf(editor) { drafts = false }
    removal?.let { photo ->
        AlertDialog(onDismissRequest = { removal = null },
            title = { Text("从草稿移除照片？") },
            text = { Text(if (draft.place?.photoKey == photo.key)
                "移除后将按剩余照片顺序重新确定地点。手机相册不受影响。" else "只移除草稿中的照片，手机相册不受影响。") },
            confirmButton = { TextButton({ removal = null; editor.remove(photo) }) { Text("确认移除", color = colors.error) } },
            dismissButton = { TextButton({ removal = null }) { Text("取消") } })
    }
    preview?.let { start ->
        androidx.compose.ui.window.Dialog({ preview = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            PhotoPager(draft.photos.size, start, { preview = null },
                canHold = { hasMotion(draft.photos[it].file(editor.directory)) },
                preview = { page ->
                    val local = draft.photos[page].file(editor.directory)
                    MotionButton(local,held=true) { local }
                }, action = { page ->
                val local = draft.photos[page].file(editor.directory)
                if (hasMotion(local)) MotionButton(local) { local }
                if (page == 0) Text("首图", Modifier.padding(12.dp), color = Color.White)
                else if (enabled) TextButton({
                    val selected = draft.photos[page]
                    editor.edit(draft.copy(photos = listOf(selected) + (draft.photos - selected)))
                    preview = null
                }) { Text("设为首图", color = Color.White) }
            }) { page ->
                AsyncImage(draft.photos[page].file(editor.directory), "草稿大图 ${page + 1}",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }
    }
    fun leave() {
        if (waiting) return
        if (!editor.prefs.drafts && draft.hasChanges) discard = true else editor.leave()
    }
    BackHandler { leave() }
    if (picking && reader != null) LocationPicker(reader, draft.place?.point, { picking = false }) {
        editor.select(Place(it, manual = true))
        picking = false
    }
    if (discard) AlertDialog(
        onDismissRequest = { discard = false },
        title = { Text(if (draft.started) "停止重试？" else "放弃这份草稿？") },
        text = { Text(if (draft.started) "将清除本机待发副本。服务器已收到的记录和照片会保留。"
            else "文字和所选照片的本机副本会清除，手机相册不受影响。") },
        confirmButton = { TextButton({ discard = false; editor.discard() }) { Text("确认放弃", color = colors.error) } },
        dismissButton = { TextButton({ discard = false }) { Text("取消") } }
    )
    if (mood) MoodPicker(draft.mood, { mood = false }) {
        editor.edit(editor.draft.copy(mood = it))
        mood = false
    }
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(Modifier.safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(8.dp, 6.dp, 16.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton({ leave() }, enabled = !waiting) { Text("返回") }
                Text("记一笔", Modifier.weight(1f).padding(start = 6.dp), fontWeight = FontWeight.Bold, fontSize = 21.sp)
                if (editor.loaded && editor.prefs.drafts && !draft.started) TextButton({
                    focus.clearFocus()
                    drafts = true
                }, enabled=enabled) { Text("草稿箱" + if (editor.shelf.isEmpty()) "" else " · ${editor.shelf.size}") }
                Button(editor::send, enabled = editor.loaded && !waiting && draft.publishable) {
                    Text(when {
                        editor.sending -> "处理中…"
                        draft.started -> "继续发布"
                        editor.offline -> "离线保存"
                        else -> "发布"
                    })
                }
            }
            if (waiting || editor.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            editor.notice?.let { Text(it, Modifier.padding(16.dp, 6.dp), color = colors.primary, fontSize = 14.sp) }
            if (!editor.loaded) {
                if (!editor.loading) TextButton(editor::open) { Text("重试") }
                return@Column
            }
            if (draft.started) {
                val progress = when {
                    draft.entryId == null -> "正在确认这条记录"
                    draft.photos.isEmpty() -> "记录已保存"
                    else -> "照片已上传 ${draft.uploaded} / ${draft.photos.size}"
                }
                Text(progress, Modifier.padding(12.dp), color = colors.onSurfaceVariant)
            }
            Column(
                Modifier.widthIn(max = 660.dp).fillMaxWidth().weight(1f).verticalScroll(key(draft.key) { rememberScrollState() })
                    .padding(16.dp, 10.dp, 16.dp, 30.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Surface(color = colors.surface, shape = RoundedCornerShape(22.dp),
                    border = BorderStroke(1.dp, colors.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        BasicTextField(
                            value = draft.text, onValueChange = { editor.edit(editor.draft.copy(text = it)) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 110.dp)
                                .semantics { contentDescription = "记录正文" },
                            readOnly = !enabled, textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = colors.onSurface, fontSize = 18.sp, fontFamily = LocalDisplay.current.family, fontWeight = LocalDisplay.current.weight,
                        lineHeight = LocalDisplay.current.leading(29)
                            ), maxLines = 12, cursorBrush = SolidColor(colors.primary),
                            decorationBox = { field ->
                                Box {
                                    if (draft.text.isEmpty()) Text("今天想留下什么？",
                                        fontSize = 18.sp, color = colors.onSurfaceVariant)
                                    field()
                                }
                            }
                        )
                        key(draft.key) {
                            WritingTools(draft.text, enabled) { editor.edit(editor.draft.copy(text = it)) }
                        }
                        if (draft.photos.isNotEmpty()) {
                            if (enabled && draft.photos.size > 1) {
                                if (editor.prefs.drafts) TextButton({ focus.clearFocus(); grouping = true }) {
                                    Text("智能整理 · 分成多份草稿")
                                } else Text("开启草稿保存后可按拍摄日期整理照片。",style=MaterialTheme.typography.bodySmall)
                            }
                            key(draft.key) { PhotoStrip(editor, { focus.clearFocus(); preview = it }, { removal = it }) }
                            if (enabled) {
                                Text("共 ${draft.photos.size} 张 · 点开预览" + if (draft.photos.size > 1) " · 长按拖动排序" else "", fontSize = 12.sp,
                                    color = colors.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp))
                            }
                        }
                        HorizontalDivider(color = colors.outlineVariant)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(actions.take, enabled = enabled) { Text("拍照") }
                            TextButton(openAlbum, enabled = enabled) { Text("选照片") }
                            TextButton(actions.documents, enabled = enabled) { Text("选文件") }
                            Spacer(Modifier.weight(1f))
                            TextButton({ mood = true }, enabled = enabled) { Text(draft.mood?.moodLabel() ?: "选心情") }
                        }
                        if (enabled && !mood) LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                            itemsIndexed(listOf("happy","calm","relaxed","tired","missing","excited")) { _,id ->
                                FilterChip(draft.mood == id,{
                                    editor.edit(editor.draft.copy(mood=if (draft.mood == id) null else id))
                                },{ Text(id.moodLabel()) })
                            }
                        }
                        if (draft.photos.isEmpty()) Text(MOTION_HINT, style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,modifier=Modifier.padding(bottom=8.dp))
                    }
                }
                Surface(color = colors.surface, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        TimeSection(editor)
                        HorizontalDivider(color = colors.outlineVariant)
                        LocationSection(editor, actions.locate)
                        if (reader != null && !editor.offline) TextButton({ picking = true }, enabled = enabled) {
                            Text("地图选点")
                        }
                    }
                }
                Text(when {
                    editor.importing -> "正在准备照片…"
                    !editor.prefs.drafts -> "未开启草稿保存。发布后会保留待同步副本，直到上传完成。"
                    draft.started -> "中断后可以回来继续，已经传好的照片会跳过。"
                    else -> "草稿自动保存在本机。发布后会在有网络时自动上传。"
                }, color = colors.onSurfaceVariant, fontSize = 12.sp)
                if (draft.hasChanges && !waiting) TextButton({ discard = true }, Modifier.align(Alignment.CenterHorizontally)) {
                    Text(if (draft.started) "停止重试" else "放弃草稿", color = colors.error)
                }
            }
        }
    }
}

@Composable
private fun PhotoStrip(editor: Editor, preview: (Int) -> Unit, remove: (Attachment) -> Unit) {
    val state = rememberLazyListState()
    val photos = editor.draft.photos
    var source by remember(photos) { mutableIntStateOf(-1) }
    var finger by remember { mutableFloatStateOf(0f) }
    val target by remember(state,photos) { derivedStateOf {
        state.layoutInfo.visibleItemsInfo.minByOrNull { kotlin.math.abs(it.offset + it.size/2 - finger) }?.index ?: -1
    } }
    fun move(from: Int,to: Int): Boolean {
        if (!editor.editable || from !in photos.indices || to !in photos.indices || from == to) return false
        val ordered = photos.toMutableList().apply { add(to,removeAt(from)) }
        editor.edit(editor.draft.copy(photos=ordered))
        return true
    }
    LaunchedEffect(source) {
        while (source >= 0) {
            val edge = state.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.times(.24f) ?: 0f
            val step = when {
                finger < edge -> -edge
                finger > state.layoutInfo.viewportEndOffset - edge -> edge
                else -> 0f
            }
            if (step != 0f) state.scrollBy(step*.24f)
            kotlinx.coroutines.delay(16)
        }
    }
    Box {
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("draft-order")
        .pointerInput(photos,editor.editable) {
            if (!editor.editable || photos.size < 2) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed=false)
                val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                finger = press.position.x
                source = state.layoutInfo.visibleItemsInfo.firstOrNull {
                    finger >= it.offset && finger < it.offset + it.size
                }?.index ?: return@awaitEachGesture
                try {
                    while (true) {
                        val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                        if (change.id != press.id || change.isConsumed) break
                        finger = change.position.x
                        change.consume()
                        if (!change.pressed) {
                            move(source,target)
                            break
                        }
                    }
                } finally { source = -1 }
            }
        },state=state,horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(editor.draft.photos, key = { _, photo -> photo.key }) { i, photo ->
            val shape = RoundedCornerShape(14.dp)
            Box(Modifier.size(106.dp).zIndex(if (i==source) 1f else 0f)
                .graphicsLayer {
                    if (i==source) {
                        val left = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index==i }?.offset ?: 0
                        translationX = finger - left - size.width/2
                        alpha = .72f
                    } else { translationX = 0f; alpha = 1f }
                }.clip(shape).background(MaterialTheme.colorScheme.outlineVariant)
                .then(if (source>=0 && i==target) Modifier.border(3.dp,MaterialTheme.colorScheme.primary,shape) else Modifier)
                .semantics {
                    if (editor.editable) customActions = buildList {
                        if (i>0) add(CustomAccessibilityAction("向前移动") { move(i,i-1) })
                        if (i<photos.lastIndex) add(CustomAccessibilityAction("向后移动") { move(i,i+1) })
                    }
                }) {
                AsyncImage(photo.file(editor.directory), "已选照片 ${i+1}", Modifier.fillMaxSize()
                    .clickable(enabled = editor.editable, onClickLabel = "预览照片") { preview(i) },
                    contentScale = ContentScale.Crop)
                if (hasMotion(photo.file(editor.directory))) Text("实况",
                    Modifier.align(Alignment.BottomEnd).background(Color.Black.copy(alpha=.65f)).padding(4.dp),
                    color = Color.White, fontSize = 12.sp)
                if (editor.editable && i == 0) Text("首图", Modifier.align(Alignment.BottomStart)
                    .padding(6.dp).background(Color.Black.copy(.62f), CircleShape).padding(8.dp, 2.dp),
                    color = Color.White, fontSize = 12.sp)
                if (editor.editable) IconButton({ remove(photo) },
                    Modifier.align(Alignment.TopEnd).semantics { contentDescription = "移除第 ${i+1} 张" }) {
                    Box(Modifier.size(28.dp).background(Color.Black.copy(.55f), CircleShape), contentAlignment = Alignment.Center) {
                        Text("×", color = Color.White, fontSize = 20.sp)
                    }
                }
                if (editor.draft.uploaded > i) Text("已上传", Modifier.align(Alignment.BottomStart)
                    .background(Color.Black.copy(.55f)).padding(4.dp), color = Color.White, fontSize = 12.sp)
            }
        }
    }
    if (source >= 0 && target >= 0) Text("移至第 ${target+1} 张",
        Modifier.align(Alignment.TopCenter).background(MaterialTheme.colorScheme.primary,CircleShape)
            .padding(12.dp,4.dp),color=MaterialTheme.colorScheme.onPrimary,fontSize=13.sp)
    }
}

@Composable
private fun ColumnScope.TimeSection(editor: Editor) {
    val draft = editor.draft
    val context = LocalContext.current
    fun set(value: LocalDateTime?) = editor.edit(editor.draft.copy(time = value))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("时间", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        TextButton({ set(LocalDateTime.now().withNano(0)) }, enabled = editor.editable) { Text("现在") }
        if (draft.time != null) TextButton({ set(null) }, enabled = editor.editable) { Text("清除") }
    }
    Text(draft.time?.format(dateFormat) ?: "点发布时的手机时间", Modifier.fillMaxWidth()
        .clickable(enabled = editor.editable) { chooseDate(context, draft.time, ::set) }
        .padding(bottom = 14.dp, top = 5.dp), color = MaterialTheme.colorScheme.primary)
    val suggestion = draft.photos.firstNotNullOfOrNull { it.taken }
    if (editor.editable && editor.prefs.photoInfo && suggestion != null && draft.time != suggestion) {
        TextButton({ set(suggestion) }) { Text("用拍摄时间  " + suggestion.format(dateFormat)) }
    }
}

@Composable
private fun LocationSection(editor: Editor, locate: () -> Unit) {
    val draft = editor.draft
    val place = draft.place
    if (android.os.Build.VERSION.SDK_INT >= 29 && editor.prefs.photoInfo && !draft.skipPhotoLocation &&
        editor.editable && draft.photos.none { it.gps != null }) {
        val context = LocalContext.current
        val permission = android.Manifest.permission.ACCESS_MEDIA_LOCATION
        var allowed by remember { mutableStateOf(context.granted(permission)) }
        val request = androidx.activity.compose.rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { granted ->
            allowed = granted
            if (granted && draft.photos.isNotEmpty()) editor.notice = "已授权，请重新选择照片读取拍摄地点"
        }
        if (!allowed) TextButton({ request.launch(permission) }) { Text("允许读取拍摄地点") }
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("地点", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        TextButton(locate, enabled = editor.editable && !editor.finding) {
            Text(if (editor.finding) "定位中…" else "用当前位置")
        }
        if (place != null) TextButton({ editor.select(null) }, enabled = editor.editable) {
            Text("清除")
        }
    }
    if (place != null) {
        val source = when {
            place.manual -> "地图选点位置"
            place.photoKey != null -> "照片 ${draft.photos.indexOfFirst { it.key == place.photoKey } + 1} 的位置"
            else -> "当前定位"
        }
        val name = if (editor.lookingUp) "正在解析地点…" else place.label ?: "地点未解析"
        Text("$source · $name", Modifier.padding(bottom = 8.dp), color = colors.onSurfaceVariant)
    } else {
        Text(if (draft.skipPhotoLocation) "本条记录已清除地点，不再自动定位"
            else if (!editor.prefs.photoInfo || draft.photos.isEmpty()) "不定位也可以发布"
            else "按顺序使用第一张带 GPS 的照片。未读到位置时可手动选点。",
            Modifier.padding(bottom = 9.dp), color = colors.onSurfaceVariant, fontSize = 13.sp)
    }
    if (editor.editable && draft.photos.any { it.gps != null }) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (editor.prefs.photoInfo && (draft.skipPhotoLocation || place?.automatic == false)) item {
                FilterChip(false, { editor.select(draft.copy(place=null,skipPhotoLocation=false).orderedPlace(true)) },
                    label = { Text("随照片顺序") })
            }
            itemsIndexed(draft.photos) { i, photo ->
                photo.gps?.let { gps ->
                    FilterChip(selected = place?.photoKey == photo.key,
                        onClick = { editor.select(Place(gps, photo.key)) }, label = { Text("照片 ${i+1} 的位置") })
                }
            }
        }
    }
}

@Composable
internal fun MoodPicker(current: String?, dismiss: () -> Unit, title: String = "此刻的心情", select: (String?) -> Unit) {
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            moods.keys.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { key ->
                        FilterChip(current == key, { select(key) }, { Text(key.moodLabel()) }, Modifier.weight(1f))
                    }
                }
            }
        }
    }, confirmButton = { TextButton({ select(null) }) { Text("不选心情") } },
        dismissButton = { TextButton(dismiss) { Text("取消") } })
}
