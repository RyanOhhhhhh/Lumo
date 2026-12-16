package cn.liuguang.nativeapp

import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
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
) {
    private val client = OkHttpClient.Builder()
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
        return client.newCall(request.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw ApiFailure(response.code, response.header("Retry-After")?.toIntOrNull())
            }
            JSONObject(response.body!!.string())
        }
    }

    fun health(): String {
        val result = call("/health")
        check(result.getString("status") == "ok" && result.getString("app") == "留光")
        return result.getString("version")
    }

    fun login(account: String, password: String): String {
        val body = JSONObject().put("identifier", account.trim()).put("password", password)
        return call("/auth/login", body = body).getString("access_token").also { require(it.isNotBlank()) }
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
