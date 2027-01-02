package cn.liuguang.nativeapp

import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class DisplayOptions(
    val palette: Int = 0, val size: Int = 1, val motion: Boolean = true,
    val twelve: Boolean = false, val fullMonth: Boolean = false, val brightness: Int = 0,
    val spacing: Int = 1, val face: Int = 0
) {
    val family get() = if (face == 1) FontFamily.Serif else FontFamily.Default
    val weight get() = if (face == 2) FontWeight.Bold else FontWeight.Normal
    fun leading(normal: Int) = (normal + (spacing - 1) * 4).sp
    val clock = DateTimeFormatter.ofPattern(if (twelve) "a h:mm" else "HH:mm", Locale.CHINA)
    fun save(p: SharedPreferences) {
        p.edit {
            putInt("palette", palette)
            putInt("size", size)
            putInt("spacing", spacing)
            putInt("face", face)
            putBoolean("motion", motion)
            putBoolean("twelve", twelve)
            putBoolean("fullMonth", fullMonth)
            putInt("brightness", brightness)
        }
    }
    companion object {
        fun read(p: SharedPreferences) = DisplayOptions(p.getInt("palette", 0).coerceIn(0,5), p.getInt("size", 1),
            p.getBoolean("motion", true), p.getBoolean("twelve", false), p.getBoolean("fullMonth", false),
            p.getInt("brightness",0).coerceIn(0,2), p.getInt("spacing",1).coerceIn(0,2), p.getInt("face",0).coerceIn(0,2))
    }
}

internal val LocalMotionEnabled = compositionLocalOf { true }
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
        val colors = MaterialTheme.colorScheme
        Surface(shape = RoundedCornerShape(22.dp), color = colors.secondaryContainer) {
            Box(Modifier.fillMaxWidth()) {
                EveningHills(Modifier.matchParentSize())
                Column(Modifier.fillMaxWidth(.76f).padding(18.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                    Text(java.time.LocalTime.of(18, 35).format(options.clock), color = colors.onSecondaryContainer)
                    Text("傍晚的湖面，留住了今天最后一缕光。",style=MaterialTheme.typography.bodyLarge, lineHeight=options.leading(25),
                        fontFamily=options.family, fontWeight=options.weight,
                        color=colors.onSecondaryContainer)
                }
            }
        }
        DisplayChoice("明暗模式",listOf("跟随系统","浅色","深色"),options.brightness) { change(options.copy(brightness=it)) }
        Column {
            Text("主题配色")
            val palettes = listOf("暖阳","松林","海湾","暮紫","玫瑰","茶棕")
            palettes.indices.chunked(3).forEach { group ->
                Row(Modifier.fillMaxWidth().selectableGroup().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    group.forEach { index ->
                        val title = palettes[index]
                        val scheme = journalColors(index,LocalNight.current)
                        val selected = options.palette == index
                        val shape = RoundedCornerShape(16.dp)
                        Column(Modifier.weight(1f).background(scheme.secondaryContainer,shape)
                            .then(if (selected) Modifier.border(2.dp,scheme.primary,shape) else Modifier)
                            .selectable(selected,role=androidx.compose.ui.semantics.Role.RadioButton) { change(options.copy(palette=index)) }
                            .padding(vertical=10.dp),horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.spacedBy(5.dp)) {
                            Box(Modifier.size(19.dp).background(scheme.primary,androidx.compose.foundation.shape.CircleShape))
                            Text(title,color=scheme.onSecondaryContainer,style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            Text("桌面月历和回忆小组件同步使用主题色。",style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.padding(top=8.dp),color=colors.onSurfaceVariant)
        }
        DisplayChoice("正文字体", listOf("默认", "衬线", "加粗"), options.face) { change(options.copy(face = it)) }
        DisplayChoice("文字大小", listOf("紧凑", "标准", "放大"), options.size) { change(options.copy(size = it)) }
        DisplayChoice("正文行距", listOf("紧密", "自然", "舒展"), options.spacing) { change(options.copy(spacing = it)) }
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
        if (options.motion && !LocalMotionEnabled.current) {
            Text("系统已关闭动画，留光会保留你的偏好。", style = MaterialTheme.typography.bodySmall)
        }
        TextButton({ change(DisplayOptions()) }) { Text("恢复默认外观与阅读设置") }
        Text("外观设置只在这台设备上生效。",color=colors.onSurfaceVariant)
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
