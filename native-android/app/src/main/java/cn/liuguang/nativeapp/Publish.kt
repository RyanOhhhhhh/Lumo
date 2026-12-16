package cn.liuguang.nativeapp

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Each acknowledgment is saved before attempting the next request.
internal suspend fun publish(
    draft: Draft, directory: File, api: LumoApi, token: String,
    checkpoint: suspend (Draft) -> Unit
): Draft {
    var current = draft.start()
    withContext(Dispatchers.IO) {
        for (photo in current.photos.drop(current.uploaded)) {
            if (photo.file(directory).length() <= 0L) throw PhotoIssue("待上传的照片已丢失，请检查本机文件")
        }
    }
    checkpoint(current)
    val id = current.entryId ?: withContext(Dispatchers.IO) { api.create(token, current) }
    if (current.entryId == null) {
        current = current.copy(entryId = id)
        checkpoint(current)
    }
    for (photo in current.photos.drop(current.uploaded)) {
        withContext(Dispatchers.IO) { api.upload(token, id, photo.file(directory), photo) }
        current = current.copy(uploaded = current.uploaded + 1)
        checkpoint(current)
    }
    return current
}
