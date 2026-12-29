package cn.liuguang.nativeapp

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

internal class Editor(
    private val context: Context, val user: Long, private val api: LumoApi, private val token: String,
    parent: CoroutineScope, val outbox: Outbox = Outbox(context, user), private val expired: () -> Unit
) {
    var offline by mutableStateOf(false)
    private val preferences = context.getSharedPreferences("$HOST-$user-editor", Context.MODE_PRIVATE)

    private fun loadPrefs(): ComposePrefs {
        if (!offline) try {
            val result = api.preferences(token)
            preferences.edit().putBoolean("drafts", result.drafts).putBoolean("photo", result.photoInfo)
                .putBoolean("locate", result.locate).putBoolean("stay", result.stay).apply()
            return result
        } catch (e: java.io.IOException) {
            if (e.needsLogin()) throw e
        }
        return ComposePrefs(
            preferences.getBoolean("drafts", false), preferences.getBoolean("photo", false),
            preferences.getBoolean("locate", false), preferences.getBoolean("stay", false)
        )
    }
    private val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val storeLock = Mutex()
    private var saving: Job? = null
    private var resolving: Job? = null
    private var locating: Job? = null
    private lateinit var files: DraftFiles
    val directory get() = files.dir
    var prefs by mutableStateOf(ComposePrefs())
        private set
    var draft by mutableStateOf(Draft())
        private set
    var shelf by mutableStateOf<List<Draft>>(emptyList())
        private set
    var switching by mutableStateOf(false)
        private set
    var visible by mutableStateOf(false)
    var loaded by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var importing by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var finding by mutableStateOf(false)
        private set
    var lookingUp by mutableStateOf(false)
        private set
    var published by mutableIntStateOf(0)
        private set
    fun acknowledge() { published = 0 }
    private var nextPrefs: ComposePrefs? = null
    fun preferencesChanged(value: ComposePrefs) {
        preferences.edit().putBoolean("drafts", value.drafts).putBoolean("photo", value.photoInfo)
            .putBoolean("locate", value.locate).putBoolean("stay", value.stay).apply()
        if (!draft.hasChanges && !sending && !importing) loaded = false
        else nextPrefs = value
    }
    var notice by mutableStateOf<String?>(null)
    val editable get() = loaded && !draft.started && !sending && !importing && !switching

    fun open() {
        visible = true
        if (loaded || loading) return
        loading = true
        scope.launch {
            try {
                notice = null
                prefs = withContext(Dispatchers.IO) { loadPrefs() }
                files = DraftFiles(context, user, prefs.drafts)
                val book = if (prefs.drafts) withContext(Dispatchers.IO) { files.loadBook() } else Draft() to emptyList()
                draft = book.first
                shelf = book.second
                if (draft.started && outbox.contains(draft.key)) clean()
                loaded = true
                notice = if (draft.started) "上次发布未完成，请继续上传"
                    else if (draft.hasChanges) "已恢复本机草稿" else null
                followPhotos()
                if (!draft.started && draft.place == null && !draft.skipPhotoLocation && prefs.locate &&
                    context.granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)) locate(automatic = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.needsLogin()) expired() else notice = "暂时无法读取偏好或草稿，请重试"
            } finally {
                loading = false
            }
        }
    }

    private suspend fun save(value: Draft) {
        if (prefs.drafts) storeLock.withLock {
            withContext(Dispatchers.IO) { files.save(value,shelf) }
        }
    }

    private fun autosave() {
        if (!prefs.drafts) return
        saving?.cancel()
        val snapshot = draft
        saving = scope.launch {
            try {
                delay(300)
                save(snapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "草稿未能保存，请检查手机存储空间"
            }
        }
    }

    fun switchDraft(target: Draft? = null, delete: Boolean = false) {
        if (!editable || !prefs.drafts || (target != null && target !in shelf)) return
        if (target == null && (!draft.hasChanges || delete)) return
        val next = if (delete) draft else target ?: Draft()
        val rest = shelf.filterNot { it.key == target?.key }
        val stored = if (!delete && draft.hasChanges) listOf(draft) + rest else rest
        saving?.cancel()
        stopLocation()
        switching = true
        scope.launch {
            try {
                storeLock.withLock {
                    withContext(Dispatchers.IO) {
                        files.save(next,stored)
                        if (delete) target?.photos?.forEach { it.file(directory).delete() }
                    }
                }
                draft = next
                shelf = stored
                notice = when {
                    delete -> "已删除本机草稿"
                    target == null -> "已存入草稿箱"
                    else -> "已打开草稿"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { notice = "草稿未能保存，当前内容已保留" }
            finally { switching = false }
            followPhotos()
        }
    }

    fun divide(groups: PhotoGroups) {
        if (!editable || !prefs.drafts || groups.size < 2) return
        if (groups.flatten().toSet() != draft.photos.toSet()) {
            notice = "照片已变化，请重新整理"
            return
        }
        val parts = draft.divided(groups,prefs.photoInfo)
        val stored = parts.drop(1) + shelf
        saving?.cancel()
        stopLocation()
        switching = true
        scope.launch {
            try {
                storeLock.withLock {
                    withContext(Dispatchers.IO) {
                        if (draft.photos.any { !it.file(directory).isFile }) throw DraftIssue()
                        files.save(parts.first(),stored)
                    }
                }
                draft = parts.first()
                shelf = stored
                notice = "已分为 ${parts.size} 份草稿，其余 ${parts.size-1} 份在草稿箱"
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                notice = "未能分组，原草稿已保留，请检查照片和存储空间"
                autosave()
            } finally { switching = false }
        }
    }

    fun edit(next: Draft) {
        if (!editable) return
        val photosChanged = draft.photos != next.photos
        draft = next
        notice = null
        autosave()
        if (photosChanged) followPhotos()
    }

    fun leave() {
        if (sending || importing || switching) return
        stopLocation()
        if (loaded && prefs.drafts && !draft.started) {
            saving?.cancel()
            val snapshot = draft
            saving = scope.launch {
                try { save(snapshot) } catch (e: CancellationException) { throw e }
                catch (_: Exception) { notice = "草稿未能保存" }
            }
        }
        visible = false
    }

    private fun followPhotos() {
        val next = draft.orderedPlace(prefs.photoInfo)
        if (next != draft.place) select(next, fromOrder = true)
    }

    fun select(place: Place?, fromOrder: Boolean = false) {
        if (!editable) return
        stopLocation()
        edit(draft.copy(place = place, skipPhotoLocation = place == null && !fromOrder))
        if (place == null || offline) return
        lookingUp = true
        resolving = scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { api.reverse(token, place.point) }
                if (!draft.started && draft.place == place) {
                    draft = draft.copy(place = place.copy(label = name))
                    autosave()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.needsLogin()) expired()
            } finally {
                if (isActive) lookingUp = false
            }
        }
    }

    private fun stopLocation() {
        resolving?.cancel()
        locating?.cancel()
        lookingUp = false
        finding = false
    }

    fun locate(automatic: Boolean = false) {
        if (!editable) return
        stopLocation()
        finding = true
        locating = scope.launch {
            val point = try { context.currentPoint() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finding = false
            locating = null
            if (point != null && editable && (!automatic || draft.place == null && !draft.skipPhotoLocation))
                select(Place(point, automatic = automatic))
            else notice = "未获取到位置，请检查系统定位，也可以直接发布"
        }
    }

    fun importPhotos(uris: List<Uri>, camera: File? = null, matched: List<PhotoPair>? = null) {
        if (!editable || (uris.isEmpty() && camera == null)) return
        importing = true
        notice = null
        scope.launch {
            var failure: String? = null
            try {
                val pairs = if (camera != null) listOf(PhotoPair(0)) else
                    matched ?: withContext(Dispatchers.IO) { files.pairs(uris) }
                for (pair in pairs) {
                    try {
                        val image = withContext(Dispatchers.IO) {
                            if (camera == null) files.importUri(uris[pair.image], pair.clip?.let { uris[it] },
                                prefs.photoInfo && !draft.skipPhotoLocation)
                            else files.importStream(camera.inputStream())
                        }
                        draft = draft.copy(photos = draft.photos + image)
                        autosave()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = (e as? PhotoIssue)?.reason ?: "部分照片读取失败，请重新选择"
                    }
                }
            } catch (e: PhotoIssue) {
                failure = e.reason
            } finally {
                importing = false
                camera?.delete()
            }
            followPhotos()
            if (failure != null) notice = failure
        }
    }

    fun remove(photo: Attachment) {
        if (!editable) return
        edit(draft.copy(photos = draft.photos - photo))
        val write = saving
        scope.launch {
            write?.join()
            withContext(Dispatchers.IO) {
                val saved = if (prefs.drafts) runCatching { files.load() }.getOrNull() else null
                if (!prefs.drafts || saved?.photos?.none { it.key == photo.key } == true) {
                    photo.file(directory).delete()
                }
            }
        }
    }

    fun discard() {
        if (!loaded || sending || importing || switching) return
        stopLocation()
        saving?.cancel()
        sending = true
        scope.launch {
            try {
                clean()
                visible = false
            } catch (_: DraftIssue) {
                notice = "清除本机副本失败，请重试"
            } finally {
                sending = false
            }
        }
    }

    private suspend fun clean() {
        storeLock.withLock { withContext(Dispatchers.IO) { files.clear(draft,shelf) } }
        draft = Draft()
        nextPrefs?.let {
            prefs = it
            files = DraftFiles(context, user, it.drafts)
            nextPrefs = null
        }
        notice = null
    }

    fun send() {
        if (!loaded || sending || importing || switching || !draft.publishable) return
        sending = true
        stopLocation()
        saving?.cancel()
        notice = null
        scope.launch {
            try {
                val original = draft
                val ready = if (original.started) original else original.copy(
                    place = original.orderedPlace(prefs.photoInfo),
                    skipPhotoLocation = original.skipPhotoLocation || !prefs.photoInfo
                ).forQueue()
                save(ready)
                draft = ready
                try {
                    outbox.enqueue(ready, directory)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (!outbox.contains(ready.key)) {
                        save(original)
                        draft = original
                        throw e
                    }
                }
                clean()
                published++
                visible = prefs.stay
                if (visible) notice = "已存入本机，联网后自动同步"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = when {
                    e is PhotoIssue -> e.reason
                    else -> "未能保存到同步队列，请检查手机存储空间后重试"
                }
            } finally {
                sending = false
            }
        }
    }

    fun close() {
        scope.cancel()
        if (loaded && !prefs.drafts) runCatching { files.clear(draft) }
    }
}
