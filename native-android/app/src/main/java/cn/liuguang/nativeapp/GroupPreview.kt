package cn.liuguang.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun GroupPreview(editor: Editor, close: () -> Unit) {
    val draft = editor.draft
    val photos = draft.photos
    val metadata = editor.prefs.photoInfo
    val location = metadata && !draft.skipPhotoLocation && photos.any { it.gps != null }
    var mode by remember { mutableIntStateOf(if (metadata) 0 else 2) }
    var groups by remember(mode) { mutableStateOf(if (mode == 2) photos.map { listOf(it) }
        else groupPhotos(photos,mode == 1)) }
    var move by remember { mutableStateOf<Attachment?>(null) }
    var duplicates by remember { mutableStateOf<Set<String>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(photos) {
        try { duplicates = withContext(Dispatchers.IO) { duplicatePhotos(photos,editor.directory) } }
        catch (_: java.io.IOException) { failed = true }
    }
    val moving = move
    if (moving != null) {
        AlertDialog(onDismissRequest={ move=null },title={ Text("移动照片") },text={
            LazyColumn {
                itemsIndexed(groups) { index,items ->
                    if (moving !in items) TextButton({
                        groups = groups.movePhoto(moving,index,photos)
                        move = null
                    }) { Text("第 ${index+1} 组 · ${items.size} 张") }
                }
                if (groups.any { moving in it && it.size > 1 }) item {
                    TextButton({ groups = groups.movePhoto(moving,groups.size,photos); move = null }) { Text("单独成组") }
                }
            }
        },confirmButton={ TextButton({ move=null }) { Text("取消") } })
        return
    }
    AlertDialog(onDismissRequest=close,title={ Text("整理 ${photos.size} 张照片") },text={
        LazyColumn(verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf("按日期","日期和地点","每张一组").forEachIndexed { i,label ->
                        if (i == 2 || i == 0 && metadata || i == 1 && location)
                            FilterChip(mode == i,{ mode=i },{ Text(label) })
                    }
                }
                Text("点照片调整分组，切换方式会重排。第一组留在编辑页，保留文字、心情及手选时间，其余存到草稿箱。")
                Text(when {
                    !metadata -> "照片信息已关闭，仅手动分组。"
                    mode == 1 -> "同日距组内首张约 2 公里以内归一组。缺少定位的照片另分组。"
                    else -> "按组内最早拍摄时间填写，缺少日期时可手动设置。"
                },style=MaterialTheme.typography.bodySmall)
                Text(when {
                    failed -> "未能完成重复检查"
                    duplicates == null -> "正在对比本次照片…"
                    duplicates!!.isEmpty() -> "本次未发现完全相同的文件"
                    else -> "标有「重复」的文件内容相同，仍会保留。"
                },color=MaterialTheme.colorScheme.primary)
            }
            itemsIndexed(groups) { index,items ->
                val day = if (metadata) items.mapNotNull { it.taken?.toLocalDate() }.distinct() else emptyList()
                val label = when {
                    !metadata -> ""
                    day.size > 1 -> " · 多个日期"
                    else -> " · ${day.firstOrNull() ?: "日期未知"}"
                }
                Text("第 ${index+1} 组$label · ${items.size} 张",style=MaterialTheme.typography.titleSmall)
                if (mode == 1 && items.none { it.gps != null }) Text("无定位",style=MaterialTheme.typography.bodySmall)
                LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    items(items,key={ it.key }) { photo ->
                        Column(Modifier.clickable { move = photo }) {
                            AsyncImage(photo.file(editor.directory),"调整第 ${photos.indexOf(photo)+1} 张照片",
                                Modifier.size(68.dp).clip(RoundedCornerShape(10.dp)),contentScale=ContentScale.Crop)
                            if (photo.key in duplicates.orEmpty()) Text("重复",color=MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    },dismissButton={ TextButton(close) { Text("取消") } },
        confirmButton={ Button({ editor.divide(groups); close() },enabled=groups.size>1) {
            Text(if (groups.size>1) "分为 ${groups.size} 份草稿" else "仅一组")
        } })
}
