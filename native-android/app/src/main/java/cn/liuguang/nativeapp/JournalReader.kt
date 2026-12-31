package cn.liuguang.nativeapp

import android.content.Context
import coil.ImageLoader
import coil.request.CachePolicy
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.Closeable

internal class JournalReader(
    context: Context, internal val userId: Long, private val api: LumoApi, private val token: String,
    private val db: JournalDb = JournalDb.open(context, userId),
    private val allowedNetwork: () -> Boolean = { context.applicationContext.unmetered() }
) : Closeable {
    private val dao = db.journal()
    private val app = context.applicationContext
    val letterSync=LetterSync(app,userId,{ api.letters(token,it) },{ api.saveLetters(token,it) })
    val motion = MotionLibrary(app, userId)
    val organizer = Organizer(app,userId)
    val stories = PhotoStories(app,userId)
    suspend fun syncStories(entries: List<Entry>) = stories.sync(entries,
        { api.storyIndex(token) }, { api.getStory(token,it) }, { id,body -> api.putStory(token,id,body) })
    suspend fun syncOrganizer(entries: List<Entry>) {
        organizer.sync(entries.mapTo(mutableSetOf()) { it.story.id }) { api.organize(token,it) }
    }
    val albums = WallAlbums(app,userId)
    val favorites = PhotoFavorites(app,userId)
    suspend fun syncAlbums(entries: List<Entry>) {
        val ids = entries.flatMap { it.photos }.mapTo(mutableSetOf()) { it.albumKey }
        albums.sync(ids) { api.albums(token,it) }
    }
    suspend fun syncFavorites(entries: List<Entry>) {
        val visible = entries.flatMap { it.photos }.mapTo(mutableSetOf()) { it.albumKey }
        if (visible.isEmpty()) return
        favorites.sync(visible) { api.favorites(token,it) }
    }
    val edits = LocalEdits(app,userId)
    private val manifest = JournalManifest(app, userId)
    suspend fun profile() = withContext(Dispatchers.IO) { api.profile(token, userId) }
    suspend fun nickname(name: String) = withContext(Dispatchers.IO) { api.nickname(token, userId, name) }
    suspend fun changePassword(old: String, next: String) = withContext(Dispatchers.IO) {
        api.changePassword(token, old, next)
    }
    suspend fun avatar(uri: android.net.Uri?) = withContext(Dispatchers.IO) {
        if (uri == null) {
            api.resetAvatar(token)
            api.profile(token, userId)
        } else {
            val files = DraftFiles(app, userId, false)
            val photo = files.importUri(uri)
            val file = photo.file(files.dir)
            try {
                ensureActive()
                api.avatar(token, userId, file, photo.mime)
            } finally { file.delete() }
        }
    }
    private val orders = PhotoOrders(context, userId)
    private val updates = Mutex()
    private val loads = Array(128) { Mutex() }
    private val downloads = kotlinx.coroutines.sync.Semaphore(4)
    private val cacheWrite = Mutex()
    @Volatile private var cacheGeneration = 0L
    @Volatile private var links = emptyMap<Long, Links>()
    fun photoLinks(id: Long): Links? = links[id]
    val images = ImageLoader.Builder(context)
        .memoryCache(coil.memory.MemoryCache.Builder(context)
            .maxSizeBytes(minOf(Runtime.getRuntime().maxMemory() / 6, 40L * 1024 * 1024).toInt())
            .build())
        .okHttpClient(api.client)
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()

    suspend fun storage() = withContext(Dispatchers.IO) {
        fun size(dir: java.io.File) = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
        val drafts = size(DraftFiles(app, userId, true).dir) + size(DraftFiles(app, userId, false).dir)
        val queue = size(app.noBackupFilesDir.resolve("$HOST-$userId-outbox"))
        cacheWrite.withLock { StorageUsage(dao.thumbnailCount(), dao.thumbnailBytes(), drafts, queue,
            motion.clips().sumOf { it.length() }) }
    }

    suspend fun clearThumbnails() = withContext(Dispatchers.IO) {
        cacheWrite.withLock {
            cacheGeneration++
            dao.clearThumbnails()
            images.memoryCache?.clear()
            val sql = db.openHelper.writableDatabase
            if (sql.path != ":memory:") runCatching { sql.execSQL("VACUUM") }
        }
    }

    suspend fun exportRecords(format: String, uri: android.net.Uri) = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        api.exportRecords(token, format, { requireNotNull(app.contentResolver.openOutputStream(uri, "wt")) }) { ensureActive() }
    }

    suspend fun totals() = withContext(Dispatchers.IO) { api.stats(token) }

    suspend fun local() = withContext(Dispatchers.IO) { dao.entries().map(orders::applyTo) }

    suspend fun reports(kind: String, before: Long?) = withContext(Dispatchers.IO) { api.reports(token, kind, before) }
    suspend fun generate(kind: String, anchor: java.time.LocalDate, force: Boolean) =
        withContext(Dispatchers.IO) { api.generate(token, kind, anchor, force) }
    suspend fun preferences(changes: org.json.JSONObject? = null) =
        withContext(Dispatchers.IO) { api.preferences(token, changes) }

    suspend fun hidden() = withContext(Dispatchers.IO) { api.hidden(token) { ensureActive() } }

    val currentOwner: Long get() = userId

    suspend fun adminLogin(account: String, password: String) =
        withContext(Dispatchers.IO) { api.adminSession(account, password) }

    suspend fun backupStatus(admin: AdminSession) =
        withContext(Dispatchers.IO) { api.backupStatus(admin) }

    suspend fun trash(admin: AdminSession, page: Int) =
        withContext(Dispatchers.IO) { api.trash(admin, page) }

    suspend fun recover(admin: AdminSession, row: DeletedRow) =
        withContext(Dispatchers.IO) { api.recover(admin, row) }

    suspend fun hide(entry: Entry) = removeVisible(entry) { api.hide(token, it) }

    suspend fun delete(entry: Entry, password: String) =
        removeVisible(entry) { api.deleteEntry(token, it, password) }

    private suspend fun removeVisible(entry: Entry, action: (Long) -> Unit) = withContext(Dispatchers.IO) {
        updates.withLock {
            val id = entry.story.id
            try {
                action(id)
            } catch (error: ApiFailure) {
                if (error.status != 404) throw error
                dao.update(id, null)
                links = links - entry.photos.map { it.id }.toSet()
                throw error
            }
            dao.update(id, null)
            links = links - entry.photos.map { it.id }.toSet()
        }
    }

    suspend fun restoreHidden(id: Long) = withContext(Dispatchers.IO) {
        updates.withLock {
            val result = api.restoreHidden(token, id)
            dao.update(id, result.entry)
            links = links + result.links
            orders.applyTo(result.entry)
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) {
        updates.withLock {
            val local = dao.entries()
            val known = manifest.reusable(local,dao.cachedIds().toSet())
            ensureActive()
            val cursor = manifest.cursor(local.size,known.size)
            val delta = api.delta(token,cursor)
            val next = delta?.getString("cursor")
            val remote = if (delta != null && cursor != null && !delta.getBoolean("full")) {
                mergeDelta(known,delta)
            } else {
                api.changes(token,known) ?: api.journal(token) { ensureActive() }
            }
            ensureActive()
            val snapshot = remote.map { it.entry }
            if (cursor == null || cursor != next || delta?.getBoolean("full") != false) {
                dao.replace(snapshot)
                manifest.save(remote,next)
            }
            motion.synced()
            if (motion.clips().isNotEmpty()) motion.prune(snapshot.asSequence().flatMap { it.photos }
                .map { "${it.storyId}-${it.id}" }.toSet())
            links = buildMap { remote.forEach { putAll(it.links) } }
            snapshot.chronological().map(orders::applyTo)
        }
    }

    suspend fun reorder(entry: Entry, ids: List<Long>) = withContext(Dispatchers.IO) {
        updates.withLock {
            require(ids.size == entry.photos.size && ids.toSet() == entry.photos.map { it.id }.toSet())
            orders.save(entry.story.id, ids)
            orders.applyTo(entry)
        }
    }

    suspend fun removePhoto(original: Entry, photo: Photo) = withContext(Dispatchers.IO) {
        updates.withLock {
            val id = original.story.id
            val fresh = api.detail(token, id)
            if (fresh.entry.photos.map { it.id }.toSet() != original.photos.map { it.id }.toSet()) throw EditConflict()
            check(photo.storyId == id && fresh.entry.photos.any { it.id == photo.id })
            if (fresh.entry.photos.size == 1 && fresh.entry.story.content.isBlank())
                throw PhotoIssue("请先添加正文，不能删除纯照片记录的最后一张照片")
            ensureActive()
            api.removePhoto(token, id, photo.id)
            val updated = fresh.copy(entry = fresh.entry.copy(photos = fresh.entry.photos.filterNot { it.id == photo.id }),
                links = fresh.links - photo.id)
            dao.update(id, updated.entry)
            links = (links + updated.links) - photo.id
            updated.copy(entry = orders.applyTo(updated.entry))
        }
    }

    suspend fun edit(original: Entry, changes: org.json.JSONObject): RemoteEntry = withContext(Dispatchers.IO) {
        updates.withLock {
            val id = original.story.id
            try {
                val fresh = api.detail(token, id)
                if (fresh.entry.story != original.story) throw EditConflict()
                ensureActive()
                val result = api.edit(token, id, changes)
                dao.update(id, result.entry)
                links = links + result.links
                result.copy(entry = orders.applyTo(result.entry))
            } catch (error: ApiFailure) {
                if (error.status == 404) dao.update(id, null)
                throw error
            }
        }
    }

    suspend fun detail(id: Long): RemoteEntry = withContext(Dispatchers.IO) {
        updates.withLock {
            try {
                val result = api.detail(token, id)
                ensureActive()
                dao.update(id, result.entry)
                links = links + result.links
                result.copy(entry = orders.applyTo(result.entry))
            } catch (error: ApiFailure) {
                if (error.status == 404) dao.update(id, null)
                throw error
            }
        }
    }

    private val detection = Mutex()

    suspend fun inspectMotion(photo: Photo, signed: Links, automatic: Boolean = true): Boolean? =
        withContext(Dispatchers.IO) {
            detection.withLock {
                motion.checked(photo)?.let { return@withLock it }
                if ((automatic && !motion.auto) || !allowedNetwork()) return@withLock null
                val candidate = api.mayHaveClip(photo.id,signed)
                ensureActive()
                val found = if (!candidate) false else {
                    if (!allowedNetwork()) return@withLock null
                    var source: OriginalFile? = null
                    try {
                        source = originalFile(photo,signed)
                        ensureActive()
                        motionOffset(source.file) != null
                    } finally { source?.file?.delete() }
                }
                ensureActive()
                motion.recordCheck(photo,found)
                found
            }
        }

    suspend fun scanMotion(report: (ScanProgress) -> Unit) {
        val targets = withContext(Dispatchers.IO) {
            check(allowedNetwork())
            dao.photos().filter { motion.checked(it) == null }
        }
        var found = 0
        var failed = 0
        var consecutive = 0
        report(ScanProgress(0,targets.size,0,0))
        for ((index,photo) in targets.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (!allowedNetwork()) throw java.io.IOException("Network changed")
            val link = links[photo.id] ?: withContext(Dispatchers.IO) {
                val refreshed = api.detail(token,photo.storyId).links
                updates.withLock { links = links + refreshed }
                refreshed[photo.id] ?: throw java.io.IOException("Missing link")
            }
            val match = try { inspectMotion(photo,link,false) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                failed++
                consecutive++
                report(ScanProgress(index+1,targets.size,found,failed))
                if (consecutive >= 3) throw java.io.IOException("Paused")
                continue
            }
            checkNotNull(match)
            consecutive = 0
            if (match) found++
            report(ScanProgress(index+1,targets.size,found,failed))
        }
    }

    suspend fun cachedThumbnail(id: Long) = withContext(Dispatchers.IO) { dao.thumbnail(id) }

    suspend fun thumbnail(id: Long): ByteArray? = loadThumbnail(id, cacheGeneration)

    private suspend fun loadThumbnail(id: Long, generation: Long): ByteArray? = withContext(Dispatchers.IO) {
        loads[(id % loads.size).toInt()].withLock {
            try {
                if (generation != cacheGeneration) return@withLock null
                dao.thumbnail(id)?.let { return@withLock it }
                val link = links[id] ?: return@withLock null
                val bytes = downloads.withPermit {
                    ensureActive()
                    if (generation != cacheGeneration) return@withLock null
                    api.thumb(id, link.thumb)
                }
                ensureActive()
                cacheWrite.withLock {
                    if (generation == cacheGeneration) dao.saveIfVisible(Thumbnail(id, bytes))
                }
                bytes
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    suspend fun fillThumbnails(): Boolean = withContext(Dispatchers.IO) {
        val generation = cacheGeneration
        val cached = dao.cachedIds().toSet()
        val missing = links.keys.asSequence().filterNot { it in cached }
        var failures = 0
        // Leave at least two download slots available for visible photos.
        missing.chunked(2).forEach { batch ->
            if (generation != cacheGeneration) return@withContext true
            val fetched = batch.map { async { loadThumbnail(it, generation) != null } }.awaitAll()
            if (generation != cacheGeneration) return@withContext true
            failures += fetched.count { !it }
            // Bound wasted requests if connectivity drops.
            if (failures >= 6) return@withContext false
        }
        failures == 0
    }

    suspend fun originalFile(photo: Photo, urls: Links) = withContext(Dispatchers.IO) {
        val url = imageUrl(photo, urls, true)
        val request = okhttp3.Request.Builder().url(url).build()
        api.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code)
            val body = requireNotNull(response.body)
            val mime = requireNotNull(body.contentType()).let { "${it.type}/${it.subtype}" }
            val suffix = when (mime) {
                "image/jpeg" -> ".jpg"
                "image/png" -> ".png"
                "image/webp" -> ".webp"
                "image/heic" -> ".heic"
                "image/heif" -> ".heif"
                "image/gif" -> ".gif"
                "image/avif" -> ".avif"
                else -> error("Unsupported image")
            }
            val dir = java.io.File(app.cacheDir, "shared-images").apply { mkdirs() }
            val file = java.io.File.createTempFile("Lumo-", suffix, dir)
            try {
                file.outputStream().use { output ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        ensureActive()
                        val size = input.read(buffer)
                        if (size < 0) break
                        total += size
                        require(total <= 32L * 1024 * 1024)
                        output.write(buffer, 0, size)
                    }
                    require(total > 0 && (body.contentLength() < 0 || total == body.contentLength()))
                }
                OriginalFile(file, mime)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
        }
    }

    fun imageUrl(photo: Photo, urls: Links, original: Boolean): String =
        if (original) api.mediaUrl(photo.id, "original", urls.original)
        else api.mediaUrl(photo.id, "display", urls.display)

    override fun close() {
        images.shutdown()
        db.close()
    }
}
