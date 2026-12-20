package cn.liuguang.nativeapp

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class Outbox(
    private val context: Context,
    val owner: Long,
    private val dao: PendingDao = OutboxDb.get(context).pending(),
    private val schedule: (Long, String, Boolean) -> Unit = { user, id, replace ->
        UploadWorker.schedule(context, user, id, replace)
    }
) {
    val rows = dao.observe(owner)
    val directory = context.noBackupFilesDir.resolve("$HOST-$owner-outbox")
    private val lock = Mutex()

    suspend fun contains(key: String) = withContext(Dispatchers.IO) { dao.find(owner, key) != null }

    suspend fun append(entry: Entry, uris: List<android.net.Uri>, matched: List<PhotoPair>? = null) = withContext(Dispatchers.IO) {
        if (uris.size !in 1..40) throw PhotoIssue("一次可追加 1 到 20 张照片")
        val files = DraftFiles(context, owner, false)
        val photos = mutableListOf<Attachment>()
        try {
            val selected = if (matched == null) uris.distinct() else uris
            val pairs = matched ?: files.pairs(selected)
            if (pairs.size !in 1..20) throw PhotoIssue("一次可追加 1 到 20 张照片")
            for (pair in pairs) {
                ensureActive()
                photos.add(files.importUri(selected[pair.image], pair.clip?.let { selected[it] }))
            }
            // A known entry ID makes publish() skip creation and only send these attachments.
            enqueue(Draft(entryId = entry.story.id, text = "追加照片 · ${entry.localTime.toLocalDate()}",
                photos = photos.toList()), files.dir)
        } finally {
            photos.forEach { it.file(files.dir).delete() }
        }
    }

    suspend fun enqueue(draft: Draft, source: File) = withContext(Dispatchers.IO) {
        lock.withLock {
            // A retry after a crash between queue commit and draft cleanup must reuse this task.
            if (dao.find(owner, draft.key) == null) {
                val ready = draft.forQueue()
                if (!directory.isDirectory && !directory.mkdirs()) throw DraftIssue()
                val copied = mutableListOf<File>()
                try {
                    ready.photos.forEachIndexed { index, photo ->
                        val original = photo.file(source)
                        if (!original.isFile && index < ready.uploaded) return@forEachIndexed
                        if (original.length() <= 0) throw PhotoIssue("待上传的照片不存在，请重新选择")
                        val target = photo.file(directory)
                        copied.add(target)
                        original.inputStream().use { input ->
                            target.outputStream().use { output ->
                                if (input.copyTo(output) != original.length()) throw DraftIssue()
                                output.fd.sync()
                            }
                        }
                    }
                    val payload = ready.encode()
                    if (payload.toByteArray().size > 1024 * 1024) throw PhotoIssue("这条记录文字过长，请拆分后再试")
                    dao.insert(Pending(owner, ready.key, System.currentTimeMillis(), payload))
                } catch (e: Exception) {
                    copied.forEach { it.delete() }
                    throw e
                }
            }
            // The durable row also lets us repair a missed scheduling request at the next start.
            try {
                schedule(owner, draft.key, false)
            } catch (_: IllegalStateException) {
                // The database commit succeeded. resume() will repair scheduling.
            }
        }
    }

    suspend fun resume() = withContext(Dispatchers.IO) {
        for (row in dao.all(owner)) {
            if (row.phase == Phase.FAILED) continue
            val restart = row.phase == Phase.SIGN_IN
            if (restart && dao.requeue(owner, row.id, row.phase) != 1) continue
            schedule(owner, row.id, restart)
        }
    }

    suspend fun retryInterrupted() = withContext(Dispatchers.IO) {
        for (row in dao.all(owner)) {
            if (row.phase == Phase.RETRY && dao.requeue(owner, row.id, Phase.RETRY) == 1) {
                schedule(owner, row.id, true)
            }
        }
    }

    suspend fun retry(id: String) = withContext(Dispatchers.IO) {
        val row = dao.find(owner, id) ?: return@withContext
        if (dao.requeue(owner, id, row.phase) == 1) {
            schedule(owner, id, true)
        }
    }

    suspend fun discard(id: String) = withContext(Dispatchers.IO) {
        val row = dao.find(owner, id) ?: return@withContext
        if (dao.deleteIdle(owner, id) == 1) removeCopies(row.draft())
    }

    private fun removeCopies(draft: Draft) {
        draft.photos.forEach { it.file(directory).delete() }
    }

    // All work runs in this app process. Serialize the requests, not the user's local saves.
    suspend fun deliver(
        id: String, api: LumoApi, sessionToken: String, authorized: () -> Boolean,
        onDelivered: (Entry) -> Unit
    ): Phase? = withContext(Dispatchers.IO) {
        uploadLock.withLock {
            var row = dao.find(owner, id) ?: return@withLock null
            if (row.phase == Phase.FAILED) return@withLock Phase.FAILED
            fun mark(phase: Phase, reason: String? = null): Phase {
                row = row.copy(phase = phase, reason = reason)
                dao.update(row)
                return phase
            }
            try {
                if (!authorized()) return@withLock mark(Phase.SIGN_IN)
                if (dao.claim(owner, id) == 0) return@withLock null
                val member = api.me(sessionToken)
                if (member.id != owner || !authorized()) return@withLock mark(Phase.SIGN_IN)
                val sent = publish(row.draft(), directory, api, sessionToken, MotionLibrary(context, owner)) { progress ->
                    row = row.copy(payload = progress.encode(), phase = Phase.SENDING, reason = null)
                    check(dao.update(row) == 1)
                    ensureActive()
                    if (!authorized()) throw ApiFailure(401)
                }
                val latest = api.detail(sessionToken, requireNotNull(sent.entryId))
                ensureActive()
                if (!authorized()) return@withLock mark(Phase.SIGN_IN)
                onDelivered(latest.entry)
                if (dao.delete(row) == 1) removeCopies(sent)
                null
            } catch (e: CancellationException) {
                mark(Phase.WAITING)
                throw e
            } catch (e: Exception) {
                when {
                    e.needsLogin() -> mark(Phase.SIGN_IN, "请重新登录此账号")
                    e is PhotoIssue -> mark(Phase.FAILED, e.reason)
                    e is ApiFailure && e.status in listOf(408, 429) -> mark(Phase.RETRY, "服务繁忙，稍后自动重试")
                    e is ApiFailure && e.status in 400..499 -> mark(Phase.FAILED, when (e.status) {
                        404 -> "服务器上已找不到这条记录"
                        413 -> "照片超过服务器大小限制"
                        400 -> "服务器无法读取照片"
                        else -> "服务器拒绝了这次提交（${e.status}）"
                    })
                    e is IOException -> mark(Phase.RETRY, "连接中断，稍后自动重试")
                    else -> mark(Phase.FAILED, "未能完成同步，已保留本机副本")
                }
            }
        }
    }

    companion object { private val uploadLock = Mutex() }
}
