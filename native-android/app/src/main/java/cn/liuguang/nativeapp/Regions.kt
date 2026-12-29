package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.YearMonth

internal data class FootprintPeriod(val year: Int? = null, val month: Int? = null) {
    fun matches(pin: Pin): Boolean {
        val date = pin.entry.localTime
        return (year == null || date.year == year) && (month == null || date.monthValue == month)
    }
    val title get() = if (year == null) "全部年月" else "$year 年" + (month?.let { " $it 月" } ?: "")
}

internal val provinces = ("北京市 天津市 上海市 重庆市 河北省 山西省 辽宁省 吉林省 黑龙江省 江苏省 浙江省 安徽省 " +
    "福建省 江西省 山东省 河南省 湖北省 湖南省 广东省 海南省 四川省 贵州省 云南省 陕西省 甘肃省 青海省 台湾省 " +
    "内蒙古自治区 广西壮族自治区 西藏自治区 宁夏回族自治区 新疆维吾尔自治区 香港特别行政区 澳门特别行政区").split(" ").toSet()

private val compactCity = Regex("^([一-龥]{1,12}?(?:市|自治州|地区|盟))")
internal fun region(place: String?): Pair<String?, String?> {
    val address = place.orEmpty().trim()
    val prefix = provinces.firstOrNull { address.startsWith(it) }
    if (prefix != null && !prefix.endsWith("市") && !prefix.endsWith("特别行政区")) {
        val suffix = address.removePrefix(prefix).trimStart()
        val city = compactCity.find(suffix)?.value
        if (city != null && !city.endsWith("超市") && !city.endsWith("夜市")) return prefix to city
    }
    val words = place.orEmpty().split(Regex("[\\s,，·/]+")).filter { it.isNotEmpty() }
    val province = prefix ?: words.lastOrNull { it in provinces }
    val city = if (province?.endsWith("市") == true || province?.endsWith("特别行政区") == true) province
    else words.lastOrNull { it.length in 2..16 && (it.endsWith("市") || it.endsWith("自治州") || it.endsWith("地区") || it.endsWith("盟")) &&
        !it.endsWith("超市") && !it.endsWith("夜市") }
    return province to city
}

@Composable
internal fun FootprintTools(all: List<Pin>, visible: List<Pin>, period: FootprintPeriod,
    trips: (() -> Unit)? = null, locate: ((String) -> Unit)? = null,
    fog: Boolean = false, toggleFog: (() -> Unit)? = null, update: (FootprintPeriod) -> Unit) {
    val months = remember(all) { all.map { YearMonth.from(it.entry.localTime) }.distinct().sortedDescending() }
    val areas = remember(visible) { visible.map { region(it.entry.story.place) } }
    val cities = remember(areas) { areas.mapNotNull { it.second }.groupingBy { it }.eachCount() }
    val states = remember(areas) { areas.mapNotNull { it.first }.groupingBy { it }.eachCount() }
    var filter by remember { mutableStateOf(false) }
    var stats by remember { mutableStateOf(false) }
    val places = remember(visible) { visible.groupBy { it.placeName() }.entries.sortedByDescending { it.value.size } }
    Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 8.dp).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton({ filter = true },contentPadding = PaddingValues(horizontal = 10.dp)) { Text(period.title + " ▾") }
        if (toggleFog != null) FilterChip(fog,toggleFog,{ Text(if (fog) "关闭迷雾" else "迷雾") })
        if (trips != null) TextButton(trips) { Text("轨迹") }
        TextButton({ stats = true }) { Text("${states.size} 省级地区 · ${cities.size} 城市 ›") }
    }
    if (filter) {
        var year by remember { mutableStateOf(period.year) }
        fun apply(value: FootprintPeriod) { update(value); filter = false }
        AlertDialog(onDismissRequest = { filter = false }, title = { Text("足迹年月") },
            text = {
                Column {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        months.map { it.year }.distinct().forEach { y ->
                            FilterChip(year == y, { year = y }, { Text("$y 年") })
                        }
                    }
                    if (year != null) LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        item { TextButton({ apply(FootprintPeriod(year)) }, Modifier.fillMaxWidth()) { Text("查看全年") } }
                        items(months.filter { it.year == year }) { date ->
                            TextButton({ apply(FootprintPeriod(date.year, date.monthValue)) }, Modifier.fillMaxWidth()) {
                                Text("${date.monthValue} 月")
                            }
                        }
                    }
                }
            }, dismissButton = { TextButton({ filter = false }) { Text("取消") } },
            confirmButton = { TextButton({ apply(FootprintPeriod()) }) { Text("全部年月") } })
    }
    if (stats) AlertDialog(onDismissRequest = { stats = false }, title = { Text("足迹统计") },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                item {
                    Text("${period.title} · ${visible.size} 条 · ${visible.sumOf { it.entry.photos.size }} 张照片")
                    Text("按记录地点名称识别，省级地区未识别 ${areas.count { it.first == null }} 条，城市未识别 ${areas.count { it.second == null }} 条。",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (locate != null && places.isNotEmpty()) {
                    item { Text("常去地点 · 按名称归类，点击查看地图",color = MaterialTheme.colorScheme.primary) }
                    items(places) { (name,records) ->
                        Row(Modifier.fillMaxWidth().clickable { stats = false; locate(name) }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(name,Modifier.weight(1f),maxLines = 2)
                            Text("${records.size} 条 · ${records.sumOf { it.entry.photos.size }} 张 ›")
                        }
                    }
                }
                listOf("省级地区" to states, "城市及地区" to cities).forEach { (label, counts) ->
                    item { Text(label, color = MaterialTheme.colorScheme.primary) }
                    items(counts.entries.sortedByDescending { it.value }) { (name, count) ->
                        Row { Text(name, Modifier.weight(1f)); Text("$count 条") }
                    }
                }
            }
        }, confirmButton = { TextButton({ stats = false }) { Text("关闭") } })
}
