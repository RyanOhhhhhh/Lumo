package cn.liuguang.nativeapp

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class DisplayOptions(
    val palette: Int = 0, val size: Int = 1, val motion: Boolean = true,
    val twelve: Boolean = false, val fullMonth: Boolean = false
) {
    val clock = DateTimeFormatter.ofPattern(if (twelve) "a h:mm" else "HH:mm", Locale.CHINA)
    fun save(p: SharedPreferences) {
        p.edit {
            putInt("palette", palette)
            putInt("size", size)
            putBoolean("motion", motion)
            putBoolean("twelve", twelve)
            putBoolean("fullMonth", fullMonth)
        }
    }
    companion object {
        fun read(p: SharedPreferences) = DisplayOptions(p.getInt("palette", 0), p.getInt("size", 1),
            p.getBoolean("motion", true), p.getBoolean("twelve", false), p.getBoolean("fullMonth", false))
    }
}

internal val LocalDisplay = compositionLocalOf { DisplayOptions() }
internal val LocalChangeDisplay = compositionLocalOf<(DisplayOptions) -> Unit> { {} }

@Composable
internal fun DisplayPage(back: () -> Unit) {
    BackHandler(onBack = back)
    val options = LocalDisplay.current
    val change = LocalChangeDisplay.current
    Column(Modifier.safeDrawingPadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TextButton(back) { Text("‹  返回我的") }
        Text("外观与阅读", style = MaterialTheme.typography.headlineSmall)
        Text("只在这台设备上生效，明暗模式跟随系统。", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.primary.copy(.09f)) {
            Column(Modifier.fillMaxWidth().padding(20.dp)) {
                Text(java.time.LocalTime.of(18, 35).format(options.clock), color = MaterialTheme.colorScheme.primary)
                Text("傍晚的湖面，留住了今天最后一缕光。", style = MaterialTheme.typography.bodyLarge)
            }
        }
        DisplayChoice("主题配色", listOf("暖阳", "松林", "海湾"), options.palette) { change(options.copy(palette = it)) }
        DisplayChoice("文字大小", listOf("紧凑", "标准", "放大"), options.size) { change(options.copy(size = it)) }
        DisplayChoice("时间轴与详情时间", listOf("24 小时", "12 小时"), if (options.twelve) 1 else 0) {
            change(options.copy(twelve = it == 1))
        }
        DisplayChoice("最新月份默认展示", listOf("最近三条", "整月"), if (options.fullMonth) 1 else 0) {
            change(options.copy(fullMonth = it == 1))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("导航、列表和看图动效", Modifier.weight(1f))
            Switch(options.motion, { change(options.copy(motion = it)) })
        }
        TextButton({ change(DisplayOptions()) }) { Text("恢复默认外观与阅读设置") }
    }
}

@Composable
private fun DisplayChoice(label: String, values: List<String>, selected: Int, set: (Int) -> Unit) {
    Column {
        Text(label)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            values.forEachIndexed { i, title -> FilterChip(selected == i, { set(i) }, { Text(title) }) }
        }
    }
}
