package cn.liuguang.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun FoldArrow(open:Boolean,angle:Float) {
    val color=MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(18.dp).graphicsLayer { rotationZ=angle }.semantics {
        stateDescription=if(open) "已展开" else "已收起"
    }) {
        val u=size.width/18
        drawLine(color,Offset(4*u,7*u),Offset(9*u,12*u),2*u,StrokeCap.Round)
        drawLine(color,Offset(9*u,12*u),Offset(14*u,7*u),2*u,StrokeCap.Round)
    }
}

internal val memoryGroups = listOf(
    "回看日常" to listOf(0 to "日历",1 to "那年今日",4 to "大事记",2 to "年度统计"),
    "照片与足迹" to listOf(5 to "旅行",3 to "足迹回顾",8 to "人物与宠物",7 to "放映机"),
    "写给自己" to listOf(6 to "未来信",9 to "语音")
)
private val titles=memoryGroups.flatMap { it.second }.toMap()

@Composable
private fun MemoryIcon(id:Int) {
    val ink=MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(21.dp)) {
        val u=size.width/24f
        fun point(x:Int,y:Int)=Offset(x*u,y*u)
        val pen=Stroke(1.8f*u,cap=StrokeCap.Round)
        fun line(x:Int,y:Int,a:Int,b:Int)=drawLine(ink,point(x,y),point(a,b),pen.width,StrokeCap.Round)
        fun ring(x:Int,y:Int,r:Int)=drawCircle(ink,r*u,point(x,y),style=pen)
        fun box(x:Int,y:Int,w:Int,h:Int)=drawRoundRect(ink,point(x,y),Size(w*u,h*u),CornerRadius(3*u),style=pen)
        when(id) {
            0 -> { box(3,5,18,16);line(3,10,21,10);line(8,3,8,7);line(16,3,16,7);line(8,15,11,15) }
            1 -> { ring(12,12,9);line(12,6,12,12);line(12,12,16,14) }
            2 -> { line(4,20,20,20);line(6,14,6,19);line(12,5,12,19);line(18,10,18,19) }
            3 -> { ring(8,8,5);ring(8,8,1);line(4,11,8,18);line(12,11,8,18);line(12,21,18,21);line(20,18,20,16) }
            4 -> { line(5,21,5,3);line(5,3,20,3);line(20,3,16,8);line(16,8,20,13);line(20,13,5,13) }
            5 -> { box(3,7,18,13);box(9,3,6,4);line(8,8,8,19);line(16,8,16,19) }
            6 -> { box(2,5,20,14);line(3,7,12,14);line(12,14,21,7) }
            7 -> { ring(12,12,10);line(10,8,16,12);line(16,12,10,16);line(10,16,10,8) }
            8 -> { ring(12,16,5);ring(4,10,2);ring(10,5,2);ring(16,5,2);ring(21,11,2) }
            9 -> { box(9,2,6,12);drawArc(ink,0f,180f,false,point(5,4),Size(14*u,14*u),style=pen);line(12,18,12,22) }
            else -> { for(x in listOf(3,14)) for(y in listOf(3,14)) box(x,y,7,7) }
        }
    }
}

@Composable
internal fun MemoryLinks(state:MemoryState) {
    var menu by rememberSaveable { mutableStateOf(false) }
    fun select(index:Int) {
        menu=false
        if(index==state.section) return
        if(index==1) state.onThisDay(null) else state.show(index)
    }
    val colors=MaterialTheme.colorScheme
    if(state.section<0) {
        Row(Modifier.widthIn(max=660.dp).fillMaxWidth().padding(horizontal=14.dp,vertical=4.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            for(id in listOf(0,1,2,-1)) {
                Surface(onClick={ if(id<0) menu=true else select(id) },modifier=Modifier.weight(1f),
                    shape=RoundedCornerShape(17.dp),
                    color=if(id<0) colors.primaryContainer else colors.surfaceContainerLow) {
                    Column(Modifier.padding(vertical=9.dp),horizontalAlignment=Alignment.CenterHorizontally,
                        verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        MemoryIcon(id)
                        Text(titles[id] ?: "时光中心",fontSize=13.sp,fontWeight=FontWeight.Medium)
                    }
                }
            }
        }
    } else TextButton({menu=true}) {
        MemoryIcon(-1)
        Spacer(Modifier.width(6.dp))
        Text("时光中心")
    }
    if(menu) Dialog({menu=false},properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.safeDrawingPadding().padding(12.dp).widthIn(max=480.dp).fillMaxWidth(),
            shape=RoundedCornerShape(28.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().background(colors.secondaryContainer)) {
                    EveningHills(Modifier.matchParentSize(),compact=true)
                    Row(Modifier.fillMaxWidth().padding(18.dp,14.dp),verticalAlignment=Alignment.CenterVertically) {
                        Text("时光中心",Modifier.weight(1f),fontSize=22.sp,fontWeight=FontWeight.Bold,color=colors.onSecondaryContainer)
                        TextButton({menu=false}) { Text("关闭") }
                    }
                }
                Column(Modifier.padding(start=16.dp,end=16.dp,bottom=20.dp)) {
                    for((group,links) in memoryGroups) {
                        Text(group,Modifier.padding(top=14.dp,bottom=6.dp),style=MaterialTheme.typography.labelLarge,
                            color=colors.onSurfaceVariant)
                        for(pair in links.chunked(2)) Row(Modifier.padding(vertical=3.dp),
                            horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                            for((id,title) in pair) {
                                val current=id==state.section
                                Surface(onClick={select(id)},modifier=Modifier.weight(1f).semantics { selected=current },
                                    shape=RoundedCornerShape(15.dp),color=if(current) colors.primaryContainer else colors.surfaceContainerLow) {
                                    Row(Modifier.heightIn(min=54.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                                        MemoryIcon(id)
                                        Spacer(Modifier.width(8.dp))
                                        Text(title,style=MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
