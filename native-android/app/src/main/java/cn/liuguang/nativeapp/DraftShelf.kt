package cn.liuguang.nativeapp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

@Composable
internal fun DraftShelf(editor: Editor,close: () -> Unit) {
    var deleting by remember { mutableStateOf<Draft?>(null) }
    val target = deleting
    if (target != null) {
        AlertDialog(onDismissRequest={ deleting=null },title={ Text("删除这份草稿？") },
            text={ Text("只清除这份草稿和它的本机照片副本。手机相册和其他草稿不受影响。") },
            dismissButton={ TextButton({ deleting=null }) { Text("取消") } },
            confirmButton={ TextButton({ close(); editor.switchDraft(target,delete=true) }) {
                Text("确认删除",color=MaterialTheme.colorScheme.error)
            } })
        return
    }
    AlertDialog(onDismissRequest=close,title={ Text("草稿箱") },text={
        Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            Text("仅保存在本机。切换草稿时会先保存当前内容。",style=MaterialTheme.typography.bodySmall)
            if (editor.shelf.isEmpty()) Text("还没有其他草稿")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=360.dp)) {
                items(editor.shelf,key={ it.key }) { item ->
                    Row(Modifier.fillMaxWidth().clickable { close(); editor.switchDraft(item) }.padding(vertical=10.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        item.photos.firstOrNull()?.let {
                            AsyncImage(it.file(editor.directory),null,Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                                contentScale=ContentScale.Crop)
                            Spacer(Modifier.width(8.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(item.text.ifBlank { item.place?.label ?: "未命名草稿" },maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(listOfNotNull(item.time?.toLocalDate()?.toString(),item.mood?.moodLabel(),
                                "${item.photos.size} 张照片").joinToString(" · "),style=MaterialTheme.typography.bodySmall,
                                color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton({ deleting=item }) { Text("删除") }
                    }
                }
            }
        }
    }, dismissButton={ TextButton(close) { Text("返回") } },
        confirmButton={ TextButton({ close(); editor.switchDraft() },enabled=editor.draft.hasChanges) { Text("保存并新建") } })
}
