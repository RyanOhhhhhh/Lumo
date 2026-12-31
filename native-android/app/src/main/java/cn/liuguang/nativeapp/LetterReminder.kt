package cn.liuguang.nativeapp

import android.Manifest
import android.app.*
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.*
import java.time.LocalDate
import java.util.concurrent.TimeUnit

private const val MAIL="letter-reminder"
internal fun mailSettings(ctx:Context)=ctx.getSharedPreferences(MAIL,Context.MODE_PRIVATE)
internal fun mailAllowed(ctx:Context):Boolean {
    val manager=ctx.getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() && manager.getNotificationChannel(MAIL)?.importance!=NotificationManager.IMPORTANCE_NONE &&
        (Build.VERSION.SDK_INT<33 || ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)
}
internal fun mailReminder(ctx:Context,owner:Long) {
    val manager=ctx.getSystemService(NotificationManager::class.java)
    manager.cancel(76)
    mailSettings(ctx).edit().clear().putLong("owner",owner).apply()
    val work=WorkManager.getInstance(ctx)
    if (owner<=0) { work.cancelUniqueWork(MAIL); return }
    manager.createNotificationChannel(NotificationChannel(MAIL,"未来信到期",NotificationManager.IMPORTANCE_DEFAULT))
    work.enqueueUniquePeriodicWork(MAIL,ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,
        PeriodicWorkRequestBuilder<LetterWorker>(1,TimeUnit.HOURS)
            .setInputData(workDataOf("owner" to owner)).build())
}
class LetterWorker(ctx:Context,params:WorkerParameters):Worker(ctx,params) {
    override fun doWork():Result {
        val ctx=applicationContext
        val owner=inputData.getLong("owner",0)
        val prefs=mailSettings(ctx)
        fun active()=owner>0 && prefs.getLong("owner",0)==owner && mailAllowed(ctx)
        if (!active()) return Result.success()
        val due=runCatching { synchronized(LetterBox.lock) { LetterBox(ctx,owner).load() }
            .filter { !it.read && it.ready(LocalDate.now()) }.map { it.id }.toSet() }.getOrElse { return Result.retry() }
        if (active() && (due-prefs.getStringSet("seen",emptySet()).orEmpty()).isNotEmpty()) {
            val note=Notification.Builder(ctx,MAIL).setSmallIcon(R.drawable.ic_sun)
                .setContentTitle("留光").setContentText("有信可以拆开了，去时光里的「未来信」看看吧")
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
                .setContentIntent(ctx.action("letters")).build()
            ctx.getSystemService(NotificationManager::class.java).notify(76,note)
            prefs.edit().putStringSet("seen",due).apply()
        }
        return Result.success()
    }
}
