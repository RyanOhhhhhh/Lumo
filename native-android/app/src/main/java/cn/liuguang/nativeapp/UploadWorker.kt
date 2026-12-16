package cn.liuguang.nativeapp

import android.content.Context
import androidx.work.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val user = inputData.getLong("owner", 0)
        val key = inputData.getString("key") ?: return@withContext Result.failure()
        if (user <= 0) return@withContext Result.failure()
        val context = applicationContext
        val queue = Outbox(context, user)
        val tokens = TokenStore(context)
        val identity = OfflineIdentity(context)
        fun current() = runCatching { tokens.read() }.getOrNull()
        val token = current().orEmpty()
        try {
            val result = queue.deliver(key, LumoApi(), token, {
                token.isNotEmpty() && current() == token && identity.member(token)?.id == user
            }) { entry ->
                val db = JournalDb.open(context, user)
                try { db.journal().update(entry.story.id, entry) } finally { db.close() }
            }
            if (result == Phase.SIGN_IN && token.isNotEmpty() && current() == token &&
                identity.member(token)?.id == user) identity.revoke(token)
            if (result == Phase.RETRY) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }

    internal companion object {
        fun schedule(context: Context, owner: Long, key: String, replace: Boolean) {
            val request = OneTimeWorkRequestBuilder<UploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(workDataOf("owner" to owner, "key" to key))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .addTag("lumo-uploads-$owner")
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                "lumo-$owner-$key",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
                request
            )
        }
    }
}
