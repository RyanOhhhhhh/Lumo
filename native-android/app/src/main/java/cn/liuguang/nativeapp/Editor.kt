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
    parent: CoroutineScope, private val expired: () -> Unit
) {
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
    var notice by mutableStateOf<String?>(null)
    val editable get() = loaded && !draft.started && !sending && !importing

    fun open() {
        visible = true
        if (loaded || loading) return
        loading = true
        scope.launch {
            try {
                notice = null
                prefs = withContext(Dispatchers.IO) { api.preferences(token) }
                files = DraftFiles(context, user, prefs.drafts)
                draft = if (prefs.drafts) withContext(Dispatchers.IO) { files.load() } else Draft()
                loaded = true
                notice = if (draft.started) "上次发布未完成，请继续上传"
                    else if (draft.hasChanges) "已恢复本机草稿" else null
                if (!draft.started && draft.place == null && prefs.locate &&
                    context.granted(android.Manifest.permission.ACCESS_COARSE_LOCATION)) locate()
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
            withContext(Dispatchers.IO) { files.save(value) }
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

    fun edit(next: Draft) {
        if (!editable) return
        draft = next
        notice = null
        autosave()
    }

    fun leave() {
        if (sending || importing) return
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

    fun select(place: Place?) {
        if (!editable) return
        stopLocation()
        edit(draft.copy(place = place))
        if (place == null) return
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

    fun locate() {
        if (!editable) return
        stopLocation()
        finding = true
        locating = scope.launch {
            val point = try { context.currentPoint() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            finding = false
            locating = null
            if (point != null && editable) select(Place(point))
            else notice = "未获取到位置，请检查系统定位，也可以直接发布"
        }
    }

    fun importPhotos(uris: List<Uri>, camera: File? = null) {
        if (!editable || (uris.isEmpty() && camera == null)) return
        importing = true
        notice = null
        scope.launch {
            var failure: String? = null
            val previous = draft.photos.size
            try {
                for (i in 0 until (if (camera == null) uris.size else 1)) {
                    try {
                        val image = withContext(Dispatchers.IO) {
                            if (camera == null) files.importUri(uris[i])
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
            } finally {
                importing = false
                camera?.delete()
            }
            if (prefs.photoInfo && draft.place == null) {
                val first = draft.photos.drop(previous).firstOrNull { it.gps != null }
                if (first != null) select(Place(requireNotNull(first.gps), first.key))
            }
            if (failure != null) notice = failure
        }
    }

    fun remove(photo: Attachment) {
        if (!editable) return
        if (draft.place?.photoKey == photo.key) select(null)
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
        if (!loaded || sending || importing) return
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
        storeLock.withLock { withContext(Dispatchers.IO) { files.clear(draft) } }
        draft = Draft()
        notice = null
    }

    fun send() {
        if (!loaded || sending || importing || !draft.publishable) return
        sending = true
        stopLocation()
        saving?.cancel()
        notice = null
        scope.launch {
            try {
                publish(draft, directory, api, token) { next ->
                    draft = next
                    save(next)
                }
                clean()
                published++
                visible = prefs.stay
                if (visible) notice = "已发布，可以继续记录"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = when {
                    e.needsLogin() -> { expired(); "登录已失效" }
                    e is PhotoIssue -> e.reason
                    e is DraftIssue -> "无法保存上传进度，请检查手机存储空间"
                    e is ApiFailure && e.status == 413 -> "照片超过服务器大小限制"
                    e is ApiFailure && e.status == 400 -> "服务器无法读取这张照片"
                    e is ApiFailure && e.status == 404 -> "记录已不可见，请停止重试"
                    else -> explain(e) + "，重试会跳过已上传的照片"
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
