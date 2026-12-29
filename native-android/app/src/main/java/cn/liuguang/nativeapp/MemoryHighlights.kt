package cn.liuguang.nativeapp

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.MonthDay

// Select in one pass, without allocating a second full list of old entries.
internal fun dailyHighlight(entries: List<Entry>, today: LocalDate): Entry? {
    var birthday: Entry? = null
    var milestone: Entry? = null
    val hundred = today.minusDays(100)
    val thousand = today.minusDays(1000)
    var photo: Entry? = null
    var note: Entry? = null
    val seed = today.toEpochDay()
    var bestPhoto = Long.MAX_VALUE
    var bestNote = Long.MAX_VALUE
    for (entry in entries) {
        val date = entry.localTime.toLocalDate()
        if (date >= today) continue
        if (date.month == today.month && date.dayOfMonth == today.dayOfMonth) {
            if (entry.photos.isNotEmpty()) return entry
            if (birthday == null) birthday = entry
        }
        if ((date == hundred || date == thousand) &&
            (milestone == null || milestone.photos.isEmpty() && entry.photos.isNotEmpty())) milestone = entry
        val score = java.lang.Long.rotateLeft((entry.story.id xor seed) * -7046029254386353131L, 23)
        if (entry.photos.isNotEmpty() && score < bestPhoto) { photo = entry; bestPhoto = score }
        if (score < bestNote) { note = entry; bestNote = score }
    }
    return birthday ?: milestone ?: photo ?: note
}

@Composable
internal fun Modifier.pageMotion(section: Int): Modifier {
    if (!LocalDisplay.current.motion) return this
    val progress = remember { Animatable(1f) }
    var previous by remember { mutableIntStateOf(section) }
    var direction by remember { mutableIntStateOf(1) }
    LaunchedEffect(section) {
        if (previous != section) {
            direction = if (section > previous) 1 else -1
            previous = section
            progress.snapTo(0f)
            progress.animateTo(1f, tween(230))
        }
    }
    return graphicsLayer {
        alpha = .82f + .18f * progress.value
        translationX = direction * (1f - progress.value) * 17.dp.toPx()
        scaleX = .992f + .008f * progress.value
        scaleY = scaleX
    }
}

@Composable
internal fun YearHeatmap(review: YearReview) {
    val colors = MaterialTheme.colorScheme
    val first = LocalDate.of(review.year,1,1)
    val skip = first.dayOfWeek.value - 1
    val days = first.lengthOfYear()
    val weeks = (skip + days + 6) / 7
    val counts = remember(review) { IntArray(days) { review.daily[first.plusDays(it.toLong())] ?: 0 } }
    val palette = listOf(colors.onSurface.copy(.07f), colors.primary.copy(.34f), colors.primary.copy(.65f), colors.primary)
    Text("全年记录热力图", style = MaterialTheme.typography.titleMedium)
    Canvas(Modifier.fillMaxWidth().aspectRatio(weeks / 7f)) {
        val unit = size.width / weeks
        val square = androidx.compose.ui.geometry.Size(unit * .81f, unit * .81f)
        for (i in counts.indices) {
            val cell = skip + i
            drawRoundRect(palette[counts[i].coerceAtMost(3)],
                androidx.compose.ui.geometry.Offset((cell / 7)*unit, (cell % 7)*unit), square,
                androidx.compose.ui.geometry.CornerRadius(unit*.18f))
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("每格一天", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.weight(1f))
        listOf("0","1","2","3+ 条").forEachIndexed { i, name ->
            Spacer(Modifier.padding(start = 9.dp, end = 4.dp).size(10.dp).background(palette[i], RoundedCornerShape(3.dp)))
            Text(name, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun HomeMemory(entry: Entry, reader: JournalReader, revision: Int, open: () -> Unit) {
    val date = entry.localTime.toLocalDate()
    val today = LocalDate.now()
    val elapsed = today.toEpochDay() - date.toEpochDay()
    val colors = MaterialTheme.colorScheme
    val photo = entry.photos.firstOrNull()
    Surface(onClick = open, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        shape = RoundedCornerShape(22.dp), color = colors.secondaryContainer) {
        Box {
            EveningHills(Modifier.matchParentSize(),compact=true)
            Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                if (photo != null) Box(Modifier.size(72.dp).clip(RoundedCornerShape(14.dp))) {
                    Cover(photo,reader,revision,"回忆封面")
                }
                Column(Modifier.padding(start=12.dp,end=6.dp).weight(1f),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                    Text(when {
                        MonthDay.from(date) == MonthDay.from(today) -> "${today.year - date.year} 年前的今天"
                        elapsed == 100L || elapsed == 1000L -> "$elapsed 天前的今天"
                        else -> "往日拾光"
                    },
                        color=colors.onSecondaryContainer,fontWeight=FontWeight.Bold,fontSize=18.sp)
                    Text("${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日",fontSize=13.sp,
                        color=colors.onSecondaryContainer)
                }
                Text("回看 ›",color=colors.onSecondaryContainer,fontSize=13.sp,modifier=Modifier
                    .background(colors.surface.copy(.84f),RoundedCornerShape(18.dp)).padding(10.dp,6.dp))
            }
        }
    }
}

@Composable
internal fun EveningHills(modifier: Modifier,compact: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val night = LocalNight.current
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val sun = androidx.compose.ui.geometry.Offset(w*(if (compact) .72f else .87f),h*.34f)
        val glow = if (night) androidx.compose.ui.graphics.Color(0xffffdda5) else androidx.compose.ui.graphics.Color(0xfffffbdd)
        drawCircle(glow.copy(.17f),h*.31f,sun)
        drawCircle(glow.copy(.88f),h*.17f,sun)
        if (night) drawCircle(colors.secondaryContainer,h*.16f,sun + androidx.compose.ui.geometry.Offset(h*.07f,-h*.05f))
        drawPath(androidx.compose.ui.graphics.Path().apply {
            moveTo(w*.20f,h)
            cubicTo(w*.58f,h*.96f,w*.60f,h*.40f,w*.83f,h*.64f)
            quadraticTo(w*.94f,h*.74f,w,h*.55f)
            lineTo(w,h)
            close()
        },colors.primary.copy(.11f))
        drawPath(androidx.compose.ui.graphics.Path().apply {
            moveTo(w*.44f,h)
            cubicTo(w*.74f,h*.98f,w*.8f,h*.54f,w,h*.76f)
            lineTo(w,h)
            close()
        },colors.primary.copy(.16f))
    }
}
