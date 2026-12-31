package cn.liuguang.nativeapp

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

internal const val HOST = "n100.tiantianyaoheshui.cn"
private const val SERVER = "https://$HOST:8443/api"

internal data class Member(val id: Long, val name: String)
internal data class Totals(val entries: Int, val photos: Int, val reports: Int)
internal class ApiFailure(val status: Int, val seconds: Int? = null) : IOException()

// Only the address changes. TLS SNI, certificate verification and Host stay on the N100 domain.
internal object HomeDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname != HOST) return Dns.SYSTEM.lookup(hostname)
        val publicAddresses = try {
            Dns.SYSTEM.lookup(hostname)
        } catch (_: UnknownHostException) {
            emptyList()
        }
        return (publicAddresses + InetAddress.getByName("192.168.31.26")).distinct()
    }
}

internal class LumoApi(
    private val base: String = SERVER,
    dns: Dns = HomeDns,
    transport: OkHttpClient = OkHttpClient(),
) {
    val client = transport.newBuilder()
        .dns(dns)
        .connectTimeout(4, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun call(path: String, token: String? = null, body: JSONObject? = null): JSONObject {
        val request = Request.Builder().url(base + path).header("Cache-Control", "no-store")
        if (token != null) request.header("Authorization", "Bearer $token")
        if (body != null) {
            request.post(body.toString().toRequestBody("application/json".toMediaType()))
        }
        return execute(request.build())
    }

    private fun execute(request: Request, transport: OkHttpClient = client) =
        JSONObject(responseText(request, transport))

    private fun responseText(request: Request, transport: OkHttpClient = client): String =
        transport.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiFailure(response.code, response.header("Retry-After")?.toIntOrNull())
            }
            response.body!!.string()
        }

    private val uploads = client.newBuilder().callTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()

    fun letters(token:String,known:String)=call("/api/letters?known=$known",token)
    fun saveLetters(token:String,body:JSONObject)=call("/api/letters",token,body).getString("revision")

    fun storyIndex(token: String): Map<String,String> {
        val items = call("/api/media/stories",token).getJSONArray("items")
        return buildMap {
            repeat(items.length()) {
                val obj = items.getJSONObject(it)
                put("${obj.getLong("entry")}-${obj.getLong("photo")}",obj.getString("revision"))
            }
        }
    }
    fun getStory(token: String, id: Long) = call("/api/media/$id/story",token)
    fun putStory(token: String, id: Long, body: JSONObject) =
        call("/api/media/$id/story",token,body).getString("revision")

    fun reports(token: String, kind: String, before: Long?): List<Summary> {
        require(kind in periods)
        val cursor = before?.let { "&before_id=$it" }.orEmpty()
        val limit = if (before == null) 1 else 8
        val request = Request.Builder().url("$base/reports?kind=$kind&limit=$limit$cursor")
            .header("Authorization", "Bearer $token").build()
        val array = org.json.JSONArray(responseText(request))
        return List(array.length()) { summary(array.getJSONObject(it)) }
    }

    fun generate(token: String, kind: String, anchor: java.time.LocalDate, force: Boolean): Summary {
        require(kind in periods)
        val body = JSONObject().put("kind", kind).put("anchor", anchor.toString())
            .put("force", force).put("include_photos", false)
        val request = Request.Builder().url("$base/reports/generate").header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        return summary(execute(request, uploads))
    }

    fun preferences(token: String, changes: JSONObject? = null): ComposePrefs {
        val prefs = if (changes == null) call("/settings", token) else execute(
            Request.Builder().url("$base/settings").header("Authorization", "Bearer $token")
                .patch(changes.toString().toRequestBody("application/json".toMediaType())).build()
        )
        return ComposePrefs(
            prefs.optBoolean("compose_draft", true), prefs.optBoolean("compose_use_photo_exif", true),
            prefs.optBoolean("compose_auto_location", false), prefs.optString("compose_after_save") == "stay"
        )
    }

    fun reverse(token: String, point: Point): String? {
        val data = call("/geo/reverse?lat=${point.lat}&lng=${point.lng}", token)
        return if (data.isNull("place_name")) null else data.getString("place_name").ifBlank { null }
    }

    private fun write(path: String, token: String, key: String) =
        Request.Builder().url(base + path).header("Authorization", "Bearer $token")
            .header("Idempotency-Key", key)

    fun edit(token: String, id: Long, changes: JSONObject): RemoteEntry {
        require(changes.length() > 0)
        val body = changes.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$base/entries/$id").header("Authorization", "Bearer $token")
            .patch(body).build()
        return parseEntry(execute(request)).also { require(it.entry.story.id == id) }
    }

    fun create(token: String, draft: Draft): Long {
        val json = draft.payload().toString().toRequestBody("application/json".toMediaType())
        return execute(write("/entries", token, draft.key).post(json).build()).getLong("id")
    }

    fun removePhoto(token: String, entry: Long, photo: Long) {
        val request = Request.Builder().url("$base/entries/$entry/media/$photo")
            .header("Authorization", "Bearer $token").delete().build()
        client.newCall(request).execute().use {
            if (it.code != 204) throw ApiFailure(it.code)
        }
    }

    fun upload(token: String, entry: Long, file: File, photo: Attachment, useLocation: Boolean = true): Long {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", photo.key, file.asRequestBody(photo.mime.toMediaType())).build()
        val request = write("/entries/$entry/media", token, photo.key)
            .header("Use-Photo-Location", useLocation.toString()).post(form).build()
        return execute(request, uploads).getLong("id")
    }

    fun delta(token: String, cursor: String?): JSONObject? {
        val result = try { call("/entries/delta",token,JSONObject().put("cursor",cursor)) }
        catch (e: ApiFailure) {
            if (e.status in listOf(404,405,422)) return null
            throw e
        }
        check(result.getString("cursor").matches(Regex("[0-9a-f]{32}")))
        return result
    }

    fun changes(token: String, known: Map<Long,RemoteEntry>): List<RemoteEntry>? {
        if (known.isEmpty() || known.size > 20000) return null
        val request = JSONObject()
        known.forEach { (id,row) -> request.put(id.toString(),row.stamp) }
        val response = try { call("/entries/changes", token, request) }
        catch (e: ApiFailure) {
            if (e.status in listOf(404,405,413,422)) return null
            throw e
        }
        return mergeChanges(known,response)
    }

    suspend fun journal(token: String, active: () -> Unit = {}): List<RemoteEntry> {
        var expected: Int? = null
        val entries = linkedMapOf<Long, RemoteEntry>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        do {
            active()
            val url = "$base/entries".toHttpUrl().newBuilder().addQueryParameter("limit", "80")
            cursor?.let { url.addQueryParameter("cursor", it) }
            val path = "/entries?" + url.build().encodedQuery
            val page = try {
                call(path, token)
            } catch (e: IOException) {
                if (e is javax.net.ssl.SSLException ||
                    (e is ApiFailure && e.status !in 502..504)) throw e
                kotlinx.coroutines.delay(550)
                active()
                call(path, token)
            }
            check(!page.isNull("total"))
            val total = page.getInt("total")
            check(total >= 0 && (expected == null || expected == total))
            expected = total
            val items = page.getJSONArray("items")
            for (index in 0 until items.length()) {
                val entry = parseEntry(items.getJSONObject(index))
                check(entries.put(entry.entry.story.id, entry) == null)
            }
            cursor = if (page.isNull("next_cursor")) null else page.getString("next_cursor")
            check(cursor == null || (cursor.isNotBlank() && cursors.add(cursor)))
            check(if (cursor == null) entries.size == total else items.length() > 0 && entries.size < total)
        } while (cursor != null)
        return entries.values.toList()
    }

    fun exportRecords(token: String, format: String, open: () -> java.io.OutputStream, active: () -> Unit) {
        require(format == "json" || format == "md")
        val request = Request.Builder().url("$base/settings/export?format=$format")
            .header("Authorization", "Bearer $token").header("Cache-Control", "no-store").build()
        uploads.newCall(request).execute().use { response ->
            if (response.code != 200) throw ApiFailure(response.code)
            val body = requireNotNull(response.body)
            val expected = if (format == "md") "text/markdown" else "application/json"
            require(body.contentType()?.toString()?.substringBefore(';') == expected)
            active()
            open().use { output ->
                val input = body.byteStream()
                val buffer = ByteArray(32768)
                var written = 0L
                while (true) {
                    active()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    written += count
                }
                require(written > 0 && (body.contentLength() < 0 || body.contentLength() == written))
            }
        }
    }

    fun hidden(token: String, active: () -> Unit): List<HiddenEntry> {
        if (call("/settings/stats", token).getInt("hidden_count") == 0) return emptyList()
        active()
        val request = Request.Builder().url("$base/settings/export?format=json")
            .header("Authorization", "Bearer $token").header("Cache-Control", "no-store").build()
        return uploads.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code)
            android.util.JsonReader(requireNotNull(response.body).charStream()).use { readHidden(it, active) }
        }
    }

    fun deleteEntry(token: String, id: Long, password: String) {
        require(password.isNotEmpty())
        val result = try {
            call("/entries/$id/delete", token, JSONObject().put("password", password))
        } catch (e: ApiFailure) {
            if (e.status != 403) throw e
            me(token) // Distinguish a rejected password from a revoked account.
            throw PasswordRejected()
        }
        check(result.getLong("id") == id && result.getString("status") == "deleted")
    }

    fun adminSession(account: String, password: String): AdminSession {
        val credential = login(account, password)
        val user = call("/auth/me", credential)
        if (!user.getBoolean("is_active") || user.getString("role") != "admin") throw ApiFailure(403)
        return AdminSession(credential,user.getLong("id"))
    }

    fun backupStatus(admin: AdminSession) = call("/admin/checks", admin.token)

    fun trash(admin: AdminSession, page: Int): TrashPage {
        require(page >= 1)
        val result = call("/admin/entries?state=deleted&page=$page&size=20", admin.token)
        val items = result.getJSONArray("items")
        return TrashPage(List(items.length()) { i ->
            val row = items.getJSONObject(i)
            require(row.getString("status") == "deleted")
            val owner = row.getLong("user_id")
            val name = row.optString("nickname").ifBlank { if (row.isNull("username")) "" else row.getString("username") }
            val date = java.time.LocalDateTime.parse(row.getString("happened_at"),
                java.time.format.DateTimeFormatter.ISO_DATE_TIME).plusMinutes(row.getLong("happened_tz_offset"))
            DeletedRow(row.getLong("id"), owner, name, date.toLocalDate(), row.getString("content"), row.getInt("media_count"))
        }, result.getInt("total"))
    }

    fun recover(admin: AdminSession, row: DeletedRow): Boolean {
        val body = JSONObject().put("deleted", false).toString().toRequestBody("application/json".toMediaType())
        val result = execute(Request.Builder().url("$base/admin/entries/${row.id}")
            .header("Authorization", "Bearer ${admin.token}").patch(body).build())
        check(result.getLong("id") == row.id && result.getLong("user_id") == row.owner)
        val status = result.getString("status")
        check(status == "normal" || status == "hidden")
        return status == "hidden"
    }

    fun hide(token: String, id: Long) {
        val result = call("/entries/$id/hide", token, JSONObject())
        check(result.getLong("id") == id && result.getString("status") == "hidden")
    }

    fun restoreHidden(token: String, id: Long): RemoteEntry {
        val result = call("/entries/$id/restore", token, JSONObject())
        check(result.getLong("id") == id && result.getString("status") == "normal")
        return parseEntry(result)
    }

    fun detail(token: String, id: Long) = parseEntry(call("/entries/$id", token)).also {
        require(it.entry.story.id == id)
    }

    fun mediaUrl(id: Long, variant: String, relative: String): String {
        val server = base.toHttpUrl()
        val path = "/api/media/$id/file"
        require(relative.startsWith("$path?"))
        val url = requireNotNull(server.resolve(relative))
        require(url.encodedPath == path && url.queryParameterValues("v") == listOf(variant))
        return url.toString()
    }

    fun thumb(id: Long, relative: String): ByteArray {
        val url = mediaUrl(id, "thumb", relative)
        val request = client.newCall(Request.Builder().url(url).build())
        request.timeout().timeout(8, java.util.concurrent.TimeUnit.SECONDS)
        return request.execute().use { response ->
            if (!response.isSuccessful) throw ApiFailure(response.code)
            val body = requireNotNull(response.body)
            require(body.contentType()?.type == "image" && !body.source().request(1024 * 1024))
            body.bytes()
        }
    }

    fun favorites(token: String, changes: Map<String,Boolean>): Set<String> {
        val items = org.json.JSONArray()
        for ((key,saved) in changes) {
            items.put(JSONObject().put("entry",key.substringBefore('-').toLong())
                .put("photo",key.substringAfter('-').toLong()).put("saved",saved))
        }
        val result = call("/media/favorites",token,JSONObject().put("changes",items)).getJSONArray("favorites")
        return buildSet { for (i in 0 until result.length()) add(result.getString(i)) }
    }

    fun albums(token: String, changes: org.json.JSONArray) =
        call("/media/albums",token,JSONObject().put("changes",changes)).getJSONArray("items")

    fun organize(token: String, changes: org.json.JSONArray) =
        call("/entries/organize",token,JSONObject().put("changes",changes)).getJSONArray("items")

    fun health(): String {
        val result = call("/health")
        check(result.getString("status") == "ok" && result.getString("app") == "留光")
        return result.getString("version")
    }

    fun login(account: String, password: String): String {
        val body = JSONObject().put("identifier", account.trim()).put("password", password)
        return call("/auth/login", body = body).getString("access_token").also { require(it.isNotBlank()) }
    }

    private fun profileResult(user: JSONObject, owner: Long): AccountProfile {
        check(user.getLong("id") == owner && user.getBoolean("is_active"))
        val path = "/api/avatars/$owner"
        val avatar = if (user.isNull("avatar_url")) null else user.getString("avatar_url").let { relative ->
            val url = base.toHttpUrl().resolve(relative)
            if (relative.startsWith("$path?") && url?.encodedPath == path) url.toString() else null
        }
        return AccountProfile(
            if (user.isNull("username")) "" else user.getString("username"),
            user.getString("email"), user.getString("nickname"), user.getString("role"),
            user.getString("created_at").take(10), avatar
        )
    }

    fun profile(token: String, owner: Long) = profileResult(call("/auth/me", token), owner)

    fun nickname(token: String, owner: Long, value: String): AccountProfile {
        require(value.trim().codePointsCount() in 1..24)
        val body = JSONObject().put("nickname", value.trim()).toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$base/auth/me").header("Authorization", "Bearer $token")
            .patch(body).build()
        return profileResult(execute(request), owner)
    }

    fun avatar(token: String, owner: Long, file: File, mime: String): AccountProfile {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "avatar", file.asRequestBody(mime.toMediaType())).build()
        val request = Request.Builder().url("$base/auth/me/avatar").header("Authorization", "Bearer $token")
            .post(form).build()
        return profileResult(execute(request, uploads), owner)
    }

    fun resetAvatar(token: String) {
        val request = Request.Builder().url("$base/auth/me/avatar").header("Authorization", "Bearer $token")
            .delete().build()
        responseText(request)
    }

    fun changePassword(token: String, old: String, next: String) {
        require(old.isNotEmpty() && next.codePointsCount() in 6..128 && old != next)
        val body = JSONObject().put("old_password",old).put("new_password",next)
            .toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("$base/auth/me/password").header("Authorization", "Bearer $token")
            .post(body).build()
        responseText(request)
    }

    fun me(token: String): Member {
        val user = call("/auth/me", token)
        if (!user.getBoolean("is_active")) throw ApiFailure(403)
        return Member(user.getLong("id"), user.getString("nickname").ifBlank {
            user.optString("username", "").ifBlank { user.getString("email") }
        })
    }

    fun stats(token: String): Totals {
        val data = call("/settings/stats", token)
        return Totals(data.getInt("entry_count"), data.getInt("media_count"), data.getInt("report_count"))
    }
}
