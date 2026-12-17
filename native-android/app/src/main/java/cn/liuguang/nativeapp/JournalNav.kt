package cn.liuguang.nativeapp

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun JournalNav(active: Int, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surface) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            HorizontalDivider(color = colors.outlineVariant.copy(.45f))
            Row(Modifier.widthIn(max = 660.dp).fillMaxWidth().selectableGroup()) {
                listOf("时间轴", "照片", "足迹", "总结", "我的").forEachIndexed { i, label ->
                    val id = if (i == 4) 5 else i
                    val selected = active == id
                    val progress by animateFloatAsState(if (selected) 1f else 0f,
                        tween(if (LocalDisplay.current.motion) 210 else 0), label = "选中")
                    val ink = lerp(colors.onSurfaceVariant, colors.primary, progress)
                    Column(Modifier.weight(1f).selectable(selected, role = Role.Tab) { select(id) }
                        .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(54.dp, 30.dp).background(colors.primary.copy(.12f * progress), CircleShape),
                            contentAlignment = Alignment.Center) {
                            JournalGlyph(id, ink, Modifier.size((21 + 2 * progress).dp))
                        }
                        Text(label, color = ink, fontSize = 12.sp, lineHeight = 18.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

@Composable
internal fun JournalGlyph(id: Int, ink: Color, modifier: Modifier) {
    Canvas(modifier) {
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            val pen = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            fun line(x: Int, y: Int, u: Int, v: Int) =
                drawLine(ink, Offset(x.toFloat(), y.toFloat()), Offset(u.toFloat(), v.toFloat()), pen.width, StrokeCap.Round)
            fun outline(block: Path.() -> Unit) = drawPath(Path().apply(block), ink, style = pen)
            when (id) {
                0 -> {
                    outline { moveTo(6f,15f); cubicTo(6f,7f,18f,7f,18f,15f) }
                    line(2,15,22,15); line(6,19,18,19); line(12,3,12,5)
                    line(4,6,6,8); line(20,6,18,8)
                }
                1 -> {
                    drawRoundRect(ink, Offset(2f,3f), androidx.compose.ui.geometry.Size(20f,18f),
                        androidx.compose.ui.geometry.CornerRadius(4f), style = pen)
                    drawCircle(ink, 1.8f, Offset(8f,9f))
                    outline { moveTo(3f,18f); lineTo(9f,13f); lineTo(12f,16f); lineTo(17f,10f); lineTo(22f,15f) }
                }
                2 -> {
                    outline { moveTo(12f,22f); cubicTo(-14f,-4f,38f,-4f,12f,22f); close() }
                    drawCircle(ink, 3f, Offset(12f,10f), style = pen)
                }
                3 -> {
                    outline {
                        moveTo(12f,6f); quadraticTo(7f,3f,2f,5f); lineTo(2f,19f)
                        quadraticTo(7f,17f,12f,20f); quadraticTo(17f,17f,22f,19f)
                        lineTo(22f,5f); quadraticTo(17f,3f,12f,6f); close()
                    }
                    line(12,6,12,20)
                }
                5 -> {
                    drawCircle(ink, 4.4f, Offset(12f,7f), style = pen)
                    outline { moveTo(3f,21f); cubicTo(4f,12f,20f,12f,21f,21f) }
                }
            }
        }
    }
}
