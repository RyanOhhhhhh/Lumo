package cn.liuguang.nativeapp

import android.app.*
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.RemoteViews
import androidx.core.content.edit
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.*

internal const val MEMORIES = "cn.liuguang.nativeapp.MEMORIES"
private const val REMIND = "cn.liuguang.nativeapp.REMIND"
private const val CHANNEL = "daily-note"
internal fun Context.daily() = getSharedPreferences("daily", Context.MODE_PRIVATE)
internal fun Context.action(action: String): PendingIntent = PendingIntent.getActivity(this, 0,
    Intent(this, MainActivity::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

internal fun nextReminder(now: ZonedDateTime, minutes: Int): ZonedDateTime {
    require(minutes in 0..1439)
    fun at(day: LocalDate) = day.atTime(minutes/60, minutes%60).atZone(now.zone)
    val today = at(now.toLocalDate())
    return if (today > now) today else at(now.toLocalDate().plusDays(1))
}

internal fun notificationChannel(context: Context): NotificationManager {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL,"每日记录提醒",NotificationManager.IMPORTANCE_DEFAULT))
    return manager
}

internal fun schedule(context: Context) {
    val prefs = context.daily()
    val alarm = context.getSystemService(AlarmManager::class.java)
    val intent = PendingIntent.getBroadcast(context, 3, Intent(context,ReminderReceiver::class.java).setAction(REMIND),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    alarm.cancel(intent)
    if (!prefs.getBoolean("remind",false)) {
        context.getSystemService(NotificationManager::class.java).cancel(71)
        return
    }
    val next = nextReminder(ZonedDateTime.now(), prefs.getInt("minutes", 1260))
    alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), intent)
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = context.daily()
        if (intent.action == REMIND && prefs.getBoolean("remind",false)) {
            val manager = notificationChannel(context)
            val today = LocalDate.now().toString()
            if (prefs.getString("sent",null) != today && manager.areNotificationsEnabled() &&
                (android.os.Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED)) {
                val note = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_sun)
                    .setContentTitle("留光").setContentText("今天有什么想留下的？")
                    .setContentIntent(context.action(QUICK_NOTE)).setAutoCancel(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).build()
                manager.notify(71, note)
                prefs.edit { putString("sent", today) }
            }
        }
        schedule(context)
        if (intent.action != REMIND) {
            MemoryWidget.refresh(context)
            CalendarWidget.refresh(context)
        }
    }
}

internal fun widgetEntry(entries: List<Entry>, today: LocalDate, selected: Long? = null): Entry? {
    // Both the journal and the widget DAO return newest-first entries.
    val past = entries.filter { it.photos.isNotEmpty() && it.localTime.toLocalDate() < today }
    if (selected != null) past.firstOrNull { it.story.id == selected }?.let { return it }
    val pool = past.anniversaries(today).ifEmpty { past }
    return if (pool.isEmpty()) null else pool[Math.floorMod(today.toEpochDay(), pool.size.toLong()).toInt()]
}

internal fun Context.chosenPhoto(today: LocalDate): Long? = daily().let {
    if (it.getString("photoDay", null) == today.toString()) it.getLong("photoEntry",0) else null
}

internal data class WidgetPhoto(val entry: Long, val id: Long)

internal fun pickCachedPhoto(entries: List<Entry>, cached: Set<Long>, today: LocalDate,
                             selected: Long?, photo: Long?, shuffle: Boolean,
                             order: (Entry) -> Entry = { it }): WidgetPhoto? {
    val visible = entries.filter { row ->
        row.localTime.toLocalDate() < today && row.photos.any { it.id in cached }
    }
    val current = widgetEntry(visible,today,selected) ?: return null
    val chosen = if (current.story.id == selected)
        current.photos.firstOrNull { it.id == photo && it.id in cached } else null
    val first = chosen ?: order(current).photos.first { it.id in cached }
    val fallback = WidgetPhoto(current.story.id,first.id)
    if (!shuffle) return fallback
    // Reservoir sampling gives each other cached photo equal probability.
    var result = fallback
    var count = 0
    for (entry in visible) for (item in entry.photos) {
        if (item.id != first.id && item.id in cached && kotlin.random.Random.nextInt(++count) == 0)
            result = WidgetPhoto(entry.story.id,item.id)
    }
    return result
}

internal const val SHUFFLE = "cn.liuguang.nativeapp.SHUFFLE"
class MemoryWidget : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SHUFFLE) return super.onReceive(context,intent)
        val result = goAsync()
        refresh(context,shuffle=true) { result.finish() }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val result = goAsync()
        refresh(context) { result.finish() }
    }

    internal companion object {
        private var job: Job? = null
        private fun render(context: Context, photo: Bitmap? = null, date: String? = null) {
            val views = RemoteViews(context.packageName, R.layout.memory_widget)
            val accent = context.widgetAccent()
            views.setInt(R.id.memory_caption, "setBackgroundColor", accent)
            views.setInt(R.id.memory_actions, "setBackgroundColor", accent)
            if (photo != null) {
                views.setImageViewBitmap(R.id.memory_photo, photo)
                views.setTextViewText(R.id.memory_caption, "留光  ·  $date")
            } else {
                views.setImageViewResource(R.id.memory_photo,R.mipmap.ic_launcher_foreground)
                views.setTextViewText(R.id.memory_caption, context.getString(R.string.widget_name))
            }
            views.setOnClickPendingIntent(R.id.widget_camera, context.action(QUICK_CAMERA))
            views.setViewVisibility(R.id.widget_shuffle, if (photo == null) android.view.View.GONE else android.view.View.VISIBLE)
            views.setOnClickPendingIntent(R.id.widget_shuffle, PendingIntent.getBroadcast(context,0,
                Intent(context,MemoryWidget::class.java).setAction(SHUFFLE),PendingIntent.FLAG_IMMUTABLE))
            views.setOnClickPendingIntent(R.id.widget_write, context.action(QUICK_NOTE))
            views.setOnClickPendingIntent(R.id.memory_surface, context.action(MEMORIES))
            AppWidgetManager.getInstance(context).updateAppWidget(ComponentName(context, MemoryWidget::class.java),views)
        }

        fun hide(context: Context) {
            job?.cancel()
            context.daily().edit { remove("widget"); remove("photoDay"); remove("photoEntry"); remove("widgetPhoto") }
            if (AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context,MemoryWidget::class.java)).isNotEmpty())
                render(context)
        }

        fun refresh(context: Context, shuffle: Boolean = false, done: () -> Unit = {}) {
            val app = context.applicationContext
            job?.cancel()
            if (AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app,MemoryWidget::class.java)).isEmpty()) {
                done()
                return
            }
            val today = LocalDate.now()
            val owner = app.daily().getLong("widget", 0)
            fun allowed() = owner > 0 && app.daily().getLong("widget",0) == owner &&
                !app.getSharedPreferences("privacy",0).getBoolean("enabled",false)
            job = CoroutineScope(Dispatchers.Main.immediate).launch {
                try {
                    val result = if (allowed()) withContext(Dispatchers.IO) {
                        val token = TokenStore(app).read() ?: return@withContext null
                        if (OfflineIdentity(app).member(token)?.id != owner) return@withContext null
                        val db = JournalDb.open(app,owner)
                        try {
                            val dao = db.journal()
                            val entries = dao.entries()
                            val pick = pickCachedPhoto(entries,dao.cachedIds().toHashSet(),today,
                                app.chosenPhoto(today),app.daily().getLong("widgetPhoto",0L),shuffle) {
                                PhotoOrders(app,owner).applyTo(it)
                            } ?: return@withContext null
                            val entry = entries.first { it.story.id == pick.entry }
                            val bytes = dao.thumbnail(pick.id) ?: return@withContext null
                            val bitmap = BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return@withContext null
                            val scale = minOf(1f, 480f / maxOf(bitmap.width,bitmap.height))
                            Triple(Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).toInt().coerceAtLeast(1),
                                (bitmap.height*scale).toInt().coerceAtLeast(1),true), entry.localTime.toLocalDate().toString(),pick)
                        } finally { db.close() }
                    } else null
                    if (result != null && allowed()) {
                        app.daily().edit { putString("photoDay",today.toString()); putLong("photoEntry",result.third.entry); putLong("widgetPhoto",result.third.id) }
                        render(app,result.first,result.second)
                    } else render(app)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { render(app) }
                finally { done() }
            }
        }
    }
}
