package cn.liuguang.nativeapp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.work.*
import kotlinx.coroutines.*
import java.util.concurrent.TimeUnit

private const val ALERTS = "backup-alerts"
private const val NOTE = 74
private fun Context.alertPrefs() = getSharedPreferences(ALERTS,Context.MODE_PRIVATE)
private fun Context.manager() = getSystemService(NotificationManager::class.java)

internal fun alertKey(messages: List<String>) = messages.distinct().sorted().joinToString("\n")

internal fun disableBackupAlerts(context: Context) {
    context.alertPrefs().edit().clear().apply()
    context.manager().cancel(NOTE)
    WorkManager.getInstance(context).cancelUniqueWork(ALERTS)
}

private fun enable(context: Context, owner: Long) {
    context.manager().createNotificationChannel(NotificationChannel(
        ALERTS,"备份与巡检异常",NotificationManager.IMPORTANCE_DEFAULT))
    val request = PeriodicWorkRequestBuilder<BackupAlertWorker>(1,TimeUnit.HOURS)
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setInputData(workDataOf("owner" to owner)).build()
    context.alertPrefs().edit().clear().putLong("owner",owner).apply()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        ALERTS,ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE,request)
}

@Composable
internal fun BackupAlertControl(owner: Long) {
    val context = LocalContext.current
    var enabled by remember(owner) { mutableStateOf(context.alertPrefs().getLong("owner",0)==owner) }
    var denied by remember { mutableStateOf(false) }
    fun start() {
        enable(context.applicationContext,owner)
        enabled = true
        denied = false
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) start() else denied = true
    }
    Text("异常通知",style=MaterialTheme.typography.titleMedium)
    Text("联网时约每小时检查一次，相同异常只提醒一次。系统省电设置可能延迟通知。")
    if (denied || enabled && (!context.manager().areNotificationsEnabled() ||
        context.manager().getNotificationChannel(ALERTS)?.importance == NotificationManager.IMPORTANCE_NONE)) {
        Text("请在系统设置中允许留光发送备份通知。",color=MaterialTheme.colorScheme.error)
    }
    OutlinedButton(onClick={
        if (enabled) {
            disableBackupAlerts(context)
            enabled = false
        } else if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else start()
    }) { Text(if (enabled) "关闭异常通知" else "开启异常通知") }
}

class BackupAlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val owner = inputData.getLong("owner",0)
        val prefs = ctx.alertPrefs()
        val store = TokenStore(ctx)
        fun active() = owner>0 && prefs.getLong("owner",0)==owner
        if (!active()) return@withContext Result.success()
        val token = runCatching { store.read() }.getOrNull() ?: return@withContext Result.success()
        if (OfflineIdentity(ctx).member(token)?.id!=owner) return@withContext Result.success()
        val warnings = try {
            val array = LumoApi().backupStatus(AdminSession(token,owner)).getJSONArray("warnings")
            prefs.edit().remove("errors").apply()
            List(array.length()) { array.getString(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiFailure && e.status in listOf(401,403)) return@withContext Result.success()
            val count = prefs.getInt("errors",0)+1
            prefs.edit().putInt("errors",count).apply()
            if (count<3) return@withContext Result.success()
            listOf("连续三次无法读取巡检状态，请检查网络和服务。")
        }
        ensureActive()
        if (!active() || runCatching { store.read() }.getOrNull()!=token) return@withContext Result.success()
        val manager = ctx.manager()
        val key = alertKey(warnings)
        if (key.isEmpty()) {
            manager.cancel(NOTE)
            prefs.edit().remove("last").apply()
        } else if (prefs.getString("last",null)!=key && manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(ALERTS)?.importance != NotificationManager.IMPORTANCE_NONE &&
            (Build.VERSION.SDK_INT<33 ||
                ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)) {
            val intent = PendingIntent.getActivity(ctx,NOTE,Intent(ctx,MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val note = Notification.Builder(ctx,ALERTS).setSmallIcon(R.drawable.ic_sun)
                .setContentTitle("留光 · 巡检提醒").setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentText(warnings.first()).setAutoCancel(true).setContentIntent(intent)
                .setStyle(Notification.BigTextStyle().bigText(key+"\n我的 → 数据与备份")).build()
            manager.notify(NOTE,note)
            prefs.edit().putString("last",key).apply()
        }
        Result.success()
    }
}
