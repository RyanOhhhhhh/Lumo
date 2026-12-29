package cn.liuguang.nativeapp

import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit

@Composable
internal fun DailySettings(owner: Long, back: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.daily() }
    var enabled by remember { mutableStateOf(prefs.getBoolean("remind",false)) }
    var minutes by remember { mutableIntStateOf(prefs.getInt("minutes",1260)) }
    var widget by remember { mutableStateOf(prefs.getLong("widget",0L) == owner) }
    var marked by remember(owner) { mutableStateOf(prefs.getLong("calendar",0L) == owner) }
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val privacy = LocalPrivacy.current?.first == true
    val widgets = AppWidgetManager.getInstance(context)
    fun enable(value: Boolean) {
        enabled = value && notificationChannel(context).areNotificationsEnabled()
        error = if (value && !enabled) "请先在系统设置中允许留光发送通知。" else ""
        prefs.edit { putBoolean("remind",enabled) }
        schedule(context)
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enable(it)
        if (!it) error = "未获通知权限，提醒未开启。"
    }
    ToolPage("桌面与提醒", back, false) {
        ToolCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("每日记录提醒", Modifier.weight(1f))
                Switch(enabled, { on ->
                    if (on && Build.VERSION.SDK_INT >= 33) permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    else enable(on)
                })
            }
            OutlinedButton({
                TimePickerDialog(context,{ _,h,m ->
                    minutes = h*60+m
                    prefs.edit { putInt("minutes",minutes) }
                    schedule(context)
                },minutes/60,minutes%60,true).show()
            }) { Text("提醒时间 · %02d:%02d".format(minutes/60,minutes%60)) }
            Text("按手机当地时间提醒，点通知可记一笔。系统省电策略可能延迟通知。提醒不展示记录内容。")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        }
        ToolCard {
            Text("桌面回忆", style = MaterialTheme.typography.titleMedium)
            Text("优先展示往年今天的照片，否则每天从以前的记录选一张。仅使用已缓存的缩略图。点「拍照」或「记一笔」进入草稿，开启照片展示后可点「换一张」随机切换往日照片。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("允许展示本账号照片", Modifier.weight(1f))
                Switch(widget && !privacy, { on ->
                    if (on) confirm = true else { MemoryWidget.hide(context); widget = false }
                }, enabled = !privacy)
            }
            if (privacy) Text("隐私锁已开启，小组件只显示入口。")
            if (widgets.isRequestPinAppWidgetSupported) Button({
                if (!widgets.requestPinAppWidget(ComponentName(context,MemoryWidget::class.java),null,null))
                    error = "请长按桌面手动添加留光小组件。"
            }) { Text("添加到桌面") }
        }
        ToolCard {
            Text("时光日历",style=MaterialTheme.typography.titleMedium)
            Text("点击桌面日历回到今天。开启标记后，能看到桌面的人都能看到本月哪些天有记录。其他设备的改动需同步后生效。")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("允许标记本账号的记录日",Modifier.weight(1f))
                Switch(marked && !privacy,{ on ->
                    marked = on
                    if (on) {
                        prefs.edit { putLong("calendar",owner) }
                        CalendarWidget.refresh(context)
                    } else CalendarWidget.hide(context)
                },enabled = !privacy)
            }
            if (privacy) Text("隐私锁已开启，仅显示普通日历。")
            if (widgets.isRequestPinAppWidgetSupported) Button({
                if (!widgets.requestPinAppWidget(ComponentName(context,CalendarWidget::class.java),null,null))
                    error = "请长按桌面手动添加留光小组件。"
            }) { Text("添加日历到桌面") }
            Text("也可长按桌面空白处，在小组件列表中添加留光。")
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("允许桌面显示照片？") },
        text = { Text("任何能看到桌面的人都能看到照片和日期。其他设备上的隐藏或删除操作需本机同步后才会生效。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({
            confirm = false
            prefs.edit { putLong("widget", owner) }
            widget = true
            MemoryWidget.refresh(context)
        }) { Text("允许展示") } })
}
