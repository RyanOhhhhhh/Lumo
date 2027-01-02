package cn.liuguang.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.YearMonth

internal fun completeWallSelection(chosen:List<Photo>,visible:List<Photo>):List<Photo>? {
    val last=chosen.lastOrNull() ?: return chosen
    val keys=chosen.mapTo(mutableSetOf()) { it.albumKey }
    val extra=visible.filter { it.storyId==last.storyId && keys.add(it.albumKey) }
    return (chosen+extra).takeIf { it.size<=20 }
}

@Composable
internal fun WallHeading(month:YearMonth,records:List<Entry>,folded:Boolean,reader:JournalReader,
                         revision:Int,toggle:()->Unit) {
    val colors=MaterialTheme.colorScheme
    val count=remember(records) { records.sumOf { it.photos.size } }
    val angle by animateFloatAsState(if(folded) 0f else 180f,
        tween(if(LocalDisplay.current.motion) 180 else 0),label="照片月份")
    Row(Modifier.fillMaxWidth().background(colors.background).clickable(onClick=toggle)
        .heightIn(min=52.dp).padding(horizontal=6.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${month.year} 年 ${month.monthValue} 月",fontWeight=FontWeight.SemiBold,fontSize=18.sp)
            Text("${records.size} 条 · $count 张",fontSize=12.sp,color=colors.onSurfaceVariant)
        }
        if(folded) {
            val sample=remember(records) { records.asSequence().flatMap { it.photos.asSequence() }.take(3).toList() }
            Row(Modifier.padding(end=10.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                sample.forEach { p ->
                    Box(Modifier.size(32.dp).clip(RoundedCornerShape(7.dp))) {
                        Cover(p,reader,revision,"月份预览",enableMotion=false,hideBadge=true)
                    }
                }
            }
        }
        FoldArrow(!folded,angle)
    }
}

@Composable
internal fun BoxScope.WallCaption(day:Int?,index:Int,count:Int,tint:Color,compact:Boolean) {
    if(count>1) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(tint))
    if(day==null && count==1) return
    Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal=4.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if(day!=null && (!compact || count==1)) Text("${day}日",
            Modifier.background(Color.Black.copy(.58f),RoundedCornerShape(6.dp)).padding(horizontal=4.dp),
            fontSize=10.sp,lineHeight=16.sp,color=Color.White,maxLines=1)
        Spacer(Modifier.weight(1f))
        if(count>1) Text("${index+1}/$count",Modifier.background(Color.Black.copy(.65f),RoundedCornerShape(6.dp))
            .padding(horizontal=4.dp),color=Color.White,fontSize=11.sp,lineHeight=16.sp,maxLines=1)
    }
}
