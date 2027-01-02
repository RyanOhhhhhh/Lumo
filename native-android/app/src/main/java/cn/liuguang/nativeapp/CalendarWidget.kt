package cn.liuguang.nativeapp

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.*
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.*

internal const val CALENDAR = "cn.liuguang.nativeapp.CALENDAR"
internal fun monthMarks(entries: List<Entry>, today: LocalDate) = entries.mapNotNull {
    val day = it.localTime.toLocalDate()
    if (YearMonth.from(day) == YearMonth.from(today)) day.dayOfMonth else null
}.toSet()

// Widgets have a light paper background regardless of the app night mode.
internal fun Context.widgetAccent(): Int =
    journalColors(DisplayOptions.read(getSharedPreferences("reading",0)).palette,false).primary.toArgb()

private fun grid(today: LocalDate, marks: Set<Int>, accent: Int): Bitmap {
    val image = Bitmap.createBitmap(560,416,Bitmap.Config.ARGB_8888)
    val canvas = Canvas(image)
    val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    val month = YearMonth.from(today)
    ink.color = accent
    ink.textSize = 31f
    ink.isFakeBoldText = true
    canvas.drawText("${month.year} 年 ${month.monthValue} 月",280f,38f,ink)
    ink.isFakeBoldText = false
    ink.textSize = 23f
    "一二三四五六日".forEachIndexed { col, day ->
        canvas.drawText(day.toString(),40f+col*80f,81f,ink)
    }
    val offset = month.atDay(1).dayOfWeek.value - 1
    ink.textSize = 26f
    for (day in 1..month.lengthOfMonth()) {
        val index = offset + day - 1
        val x = 40f + index%7*80f
        val y = 120f + index/7*53f
        ink.color = accent
        if (day == today.dayOfMonth) canvas.drawCircle(x,y,21f,ink)
        if (day in marks) canvas.drawCircle(x,y+26f,3.5f,ink)
        ink.color = if (day == today.dayOfMonth) Color.WHITE else 0xff392d29.toInt()
        canvas.drawText(day.toString(),x,y+9f,ink)
    }
    return image
}

class CalendarWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val result = goAsync()
        refresh(context) { result.finish() }
    }

    internal companion object {
        private var job: Job? = null
        fun hide(context: Context) {
            context.daily().edit { remove("calendar") }
            refresh(context)
        }
        fun refresh(context: Context, done: () -> Unit = {}) {
            val app = context.applicationContext
            job?.cancel()
            val manager = AppWidgetManager.getInstance(app)
            val component = ComponentName(app,CalendarWidget::class.java)
            if (manager.getAppWidgetIds(component).isEmpty()) return done()
            val today = LocalDate.now()
            val owner = app.daily().getLong("calendar",0)
            fun allowed() = owner > 0 && app.daily().getLong("calendar",0) == owner &&
                !app.getSharedPreferences("privacy",0).getBoolean("enabled",false)
            fun render(days: Set<Int>) {
                val views = RemoteViews(app.packageName,R.layout.calendar_widget)
                views.setImageViewBitmap(R.id.month_grid,grid(today,days,app.widgetAccent()))
                views.setOnClickPendingIntent(R.id.month_grid,app.action(CALENDAR))
                manager.updateAppWidget(component,views)
            }
            job = CoroutineScope(Dispatchers.Main.immediate).launch {
                try {
                    if (!allowed()) return@launch render(emptySet())
                    val days = withContext(Dispatchers.IO) {
                        val token = TokenStore(app).read() ?: return@withContext emptySet<Int>()
                        if (OfflineIdentity(app).member(token)?.id != owner) return@withContext emptySet<Int>()
                        val db = JournalDb.open(app,owner)
                        try { monthMarks(db.journal().entries(),today) } finally { db.close() }
                    }
                    render(if (allowed()) days else emptySet())
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { render(emptySet()) }
                finally { done() }
            }
        }
    }
}
