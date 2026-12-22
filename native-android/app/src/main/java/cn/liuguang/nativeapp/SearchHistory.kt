package cn.liuguang.nativeapp

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import org.json.JSONArray

internal class SearchHistory(context: Context,owner: Long) {
    private val prefs = context.getSharedPreferences("$HOST-$owner-search",0)
    var enabled by mutableStateOf(prefs.getBoolean("enabled",false))
        private set
    var recent by mutableStateOf(if (enabled) runCatching {
        val json = JSONArray(prefs.getString("queries","[]"))
        List(json.length()) { json.getString(it) }
    }.getOrDefault(emptyList()) else emptyList())
        private set

    fun enable(value: Boolean) {
        enabled = value
        if (!value) recent = emptyList()
        prefs.edit {
            putBoolean("enabled",value)
            if (!value) remove("queries")
        }
    }

    fun record(raw: String) {
        val query = raw.trim().replace(Regex("\\s+")," ")
        if (!enabled || query.isEmpty() || query.length > 120) return
        update((listOf(query) + recent.filterNot { it.equals(query,true) }).take(10))
    }

    fun remove(query: String) = update(recent - query)
    fun clear() = update(emptyList())
    private fun update(items: List<String>) {
        recent = items
        prefs.edit { putString("queries",JSONArray(items).toString()) }
    }
}

@Composable
internal fun HistoryPanel(history: SearchHistory, recall: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxWidth().imePadding(),contentPadding=PaddingValues(16.dp)) {
        item {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text("本机搜索历史",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                Switch(history.enabled,history::enable)
            }
            Text("开启后，按键盘搜索或打开结果时会记住最近 10 个关键词。关闭会清空历史。",
                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(history.recent,key={ it }) { word ->
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton({ recall(word) },Modifier.weight(1f)) {
                    Text(word,Modifier.fillMaxWidth(),maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                TextButton({ history.remove(word) }) { Text("移除") }
            }
        }
        if (history.recent.isNotEmpty()) item { TextButton(history::clear) { Text("清空历史") } }
    }
}

internal fun searchExcerpt(raw: String, terms: List<String>): String {
    val index = terms.map { raw.indexOf(it,ignoreCase=true) }.filter { it>=0 }.minOrNull() ?: return raw
    if (index <= 36 && raw.take(index).count { it == '\n' } < 3) return raw
    var start = maxOf(index-16,raw.lastIndexOf('\n',index)+1)
    if (start>0 && raw[start].isLowSurrogate()) start--
    return if (start==0) raw else "…" + raw.substring(start)
}

@Composable
internal fun markedText(raw: String,terms: List<String>): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    return remember(raw,terms,colors) {
        buildAnnotatedString {
            append(raw)
            val style = SpanStyle(color=colors.onPrimary,background=colors.primary,fontWeight=FontWeight.Bold)
            for (term in terms) {
                if (term.isBlank()) continue
                var cursor = 0
                while (cursor < raw.length) {
                    val start = raw.indexOf(term,cursor,ignoreCase=true)
                    if (start < 0) break
                    cursor = start+term.length
                    addStyle(style,start,cursor)
                }
            }
        }
    }
}
