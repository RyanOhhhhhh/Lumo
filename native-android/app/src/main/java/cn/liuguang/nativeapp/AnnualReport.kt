package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

internal fun YearReview.annualSummary(dates:Boolean=false, places:Boolean=false, feelings:Boolean=false):Summary {
    val title=if (dates) "$year 年度回忆" else "我的年度回忆"
    val lines=buildList {
        add("这一年，我在 ${this@annualSummary.dates.size} 天里写下 ${rows.size} 条记录，留下 ${photos} 张照片。")
        add("有记录的月份共 ${months.size} 个，最长连续记录 ${longest} 天。")
        if (dates && rows.isNotEmpty()) {
            val peak=months.values.max()
            val best=months.filterValues { it==peak }.keys.sorted().joinToString("、") { "${it}月" }
            add("第一篇写于 ${this@annualSummary.dates.first()}。\n记录最多的月份是 $best，单月 $peak 条。")
        }
        if (places) {
            val names=rows.mapNotNull { it.story.place?.trim()?.takeIf(String::isNotBlank) }.distinct()
            if (names.isNotEmpty()) add("记下的地点 · "+names.take(3).joinToString("、") { it.take(40) })
        }
        if (feelings) {
            val labels=this@annualSummary.moods.filter { it.key.lowercase() in cn.liuguang.nativeapp.moods }.take(3)
            if (labels.isNotEmpty()) add("心情 · "+labels.joinToString("、") { "${it.key.moodLabel()} ${it.value} 次" })
        }
    }
    return Summary(0,title,lines.joinToString("\n\n"),false,rows.size)
}

@Composable
internal fun AnnualReport(review:YearReview,reader:JournalReader,revision:Int,close:()->Unit) {
    val marks=reader.organizer.rows
    val stars=reader.favorites.keys
    val leaves=remember(review,marks,stars) { memoryLeaves(review.rows,Book(review.year),marks,stars) }
    val pager=rememberPagerState(pageCount={leaves.size+2})
    val scope=rememberCoroutineScope()
    val motion=LocalDisplay.current.motion
    val colors=MaterialTheme.colorScheme
    var dates by remember { mutableStateOf(false) }
    var places by remember { mutableStateOf(false) }
    var feelings by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Summary?>(null) }
    fun go(page:Int) { scope.launch { if (motion) pager.animateScrollToPage(page) else pager.scrollToPage(page) } }
    Dialog(close,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.background(Brush.verticalGradient(listOf(colors.primaryContainer,colors.surface)))
                .safeDrawingPadding().padding(horizontal=20.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("${review.year}   /   年度回忆报告",Modifier.weight(1f))
                    TextButton(close) { Text("关闭") }
                }
                Row(horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    repeat(pager.pageCount) { index ->
                        Spacer(Modifier.weight(1f).height(3.dp).background(if(index<=pager.currentPage) colors.primary else colors.outlineVariant))
                    }
                }
                HorizontalPager(pager,Modifier.weight(1f).fillMaxWidth(),pageSpacing=18.dp) { page ->
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical=24.dp),
                        verticalArrangement=Arrangement.spacedBy(16.dp,Alignment.CenterVertically)) {
                        when(page) {
                            0 -> {
                                Text("这一年，留住了",style=MaterialTheme.typography.headlineSmall)
                                Text("${review.dates.size} 天",style=MaterialTheme.typography.displayLarge,color=colors.primary)
                                Text("${review.rows.size} 条记录  ·  ${review.photos} 张照片  ·  ${leaves.size} 个月")
                                val peak=review.months.values.maxOrNull() ?: 1
                                Row(Modifier.fillMaxWidth().height(112.dp),horizontalArrangement=Arrangement.spacedBy(5.dp),
                                    verticalAlignment=Alignment.Bottom) {
                                    for (m in 1..12) {
                                        val count=review.months[m] ?: 0
                                        Column(Modifier.weight(1f),horizontalAlignment=Alignment.CenterHorizontally) {
                                            Spacer(Modifier.fillMaxWidth().height((3+80*count/peak).dp)
                                                .background(if(count>0) colors.primary else colors.outlineVariant,RoundedCornerShape(6.dp)))
                                            Text("$m",style=MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                Text("每月记录数 · 最高 $peak 条\n最长连续记录 ${review.longest} 天")
                                Text("向左滑，看看每个月留下的片段。")
                            }
                            pager.pageCount-1 -> {
                                Text("把这一年带走",style=MaterialTheme.typography.headlineLarge)
                                Text("长图默认只含统计数字。正文和照片不会出现在长图里。")
                                @Composable fun option(label:String,value:Boolean,set:(Boolean)->Unit) {
                                    Row(verticalAlignment=Alignment.CenterVertically) {
                                        Text(label,Modifier.weight(1f))
                                        Switch(value,set)
                                    }
                                }
                                option("显示年份、日期与月份",dates) { dates=it }
                                option("显示地点名称（最多三个）",places) { places=it }
                                option("显示心情统计",feelings) { feelings=it }
                                Button({preview=review.annualSummary(dates,places,feelings)}) { Text("预览分享长图") }
                            }
                            else -> {
                                val leaf=leaves[page-1]
                                val entry=leaf.entry
                                Text("${entry.localTime.monthValue} 月  ·  ${leaf.count} 条记录",style=MaterialTheme.typography.headlineLarge)
                                leaf.photo?.let { photo ->
                                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(22.dp))) {
                                        Cover(photo,reader,revision,"本月精选",enableMotion=false)
                                    }
                                }
                                Text(entry.localTime.toLocalDate().toString(),color=colors.primary)
                                if(entry.story.content.isNotBlank()) Text(entry.story.content,style=MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                    TextButton({go((pager.currentPage-1).coerceAtLeast(0))},enabled=pager.currentPage>0) { Text("上一页") }
                    Text("${pager.currentPage+1} / ${pager.pageCount}")
                    val last=pager.currentPage==pager.pageCount-1
                    TextButton({go(if(last) 0 else (pager.currentPage+1).coerceAtMost(pager.pageCount-1))}) { Text(if(last) "再看一次" else "下一页") }
                }
            }
        }
        preview?.let { ReportPoster(it) { preview=null } }
    }
}
