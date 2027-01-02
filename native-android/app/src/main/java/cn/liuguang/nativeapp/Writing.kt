package cn.liuguang.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun writingStats(text: String): String {
    val paragraphs = text.lineSequence().count { it.isNotBlank() }
    val chars = text.codePointCount(0, text.length) - text.count { it.isWhitespace() }
    return "$chars 字 · $paragraphs 段"
}

@Composable
internal fun WritingTools(text: String, enabled: Boolean, update: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val stats = remember(text) { writingStats(text) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stats, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton({ focus.clearFocus(); open = true }, enabled = enabled) { Text("专注书写") }
    }
    if (open && enabled) Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false,
        decorFitsSystemWindows = false)) {
        var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
        val undo = remember { mutableStateListOf<TextFieldValue>() }
        val redo = remember { mutableStateListOf<TextFieldValue>() }
        val request = remember { FocusRequester() }
        fun move(source: MutableList<TextFieldValue>, target: MutableList<TextFieldValue>) {
            if (source.isEmpty()) return
            target.add(field.copy(composition = null))
            field = source.removeAt(source.lastIndex)
            update(field.text)
        }
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp).photoEntrance()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ move(undo, redo) }, enabled = undo.isNotEmpty()) { Text("撤销") }
                    TextButton({ move(redo, undo) }, enabled = redo.isNotEmpty()) { Text("重做") }
                    Spacer(Modifier.weight(1f))
                    TextButton({ open = false }) { Text("完成") }
                }
                BasicTextField(field, { next ->
                    if (next.text != field.text) {
                        if (undo.size >= 30) undo.removeAt(0)
                        undo.add(field.copy(composition = null))
                        redo.clear()
                        update(next.text)
                    }
                    field = next
                }, Modifier.weight(1f).fillMaxWidth().focusRequester(request)
                    .semantics { contentDescription = "专注正文" },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp,
                        fontFamily = LocalDisplay.current.family, fontWeight = LocalDisplay.current.weight,
                        lineHeight = LocalDisplay.current.leading(29), color = MaterialTheme.colorScheme.onSurface),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary))
                Text(stats, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }
        LaunchedEffect(Unit) { request.requestFocus() }
    }
    LaunchedEffect(enabled) { if (!enabled) open = false }
}
