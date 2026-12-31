package cn.liuguang.nativeapp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.launch

@Composable
internal fun LetterSyncPanel(sync:LetterSync,offline:Boolean) {
    var setup by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    if (offline) {
        Text("离线期间仅保存在本机，联网刷新后可同步")
        return
    }
    Row {
        if (!sync.enabled) {
            TextButton({ setup=true },enabled=!sync.busy) { Text("加密同步与换机") }
        } else {
            TextButton({ sync.schedule() },enabled=!sync.busy) { Text("立即同步") }
            TextButton({ confirm=true },enabled=!sync.busy) { Text("关闭本机同步") }
        }
    }
    if (sync.status.isNotEmpty()) Text(sync.status,style=MaterialTheme.typography.bodySmall)
    if (confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("关闭本机同步？")},
        text={ Text("清除这台设备记住的同步密码，本机和服务器的信件仍保留。再次启用需输入原密码。") },
        confirmButton={ TextButton({ scope.launch { sync.disconnect(); confirm=false } }) { Text("关闭同步") } },
        dismissButton={ TextButton({confirm=false}) { Text("取消") } })
    if (setup) {
        var pass by remember { mutableStateOf("") }
        var again by remember { mutableStateOf("") }
        AlertDialog(onDismissRequest={if(!sync.busy) setup=false},title={Text("加密同步与换机")},
            text={ Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("首次启用请设置独立密码，换机请输入原同步密码。设备会加密保存密码，联网刷新、封信和拆信时自动合并。服务器只保存加密信箱，无法找回密码。请另存密码。")
                OutlinedTextField(pass,{pass=it},singleLine=true,label={Text("同步密码（10–128 位）")},visualTransformation=PasswordVisualTransformation())
                OutlinedTextField(again,{again=it},singleLine=true,label={Text("再次输入")},visualTransformation=PasswordVisualTransformation())
                Text(sync.status)
            } },
            dismissButton={ TextButton({setup=false},enabled=!sync.busy) { Text("取消") } },
            confirmButton={ TextButton({ scope.launch { if(sync.sync(pass)) setup=false } },
                enabled=!sync.busy && pass==again && pass.trim().length>=10 && pass.length<=128) { Text("启用并合并") } })
    }
}
