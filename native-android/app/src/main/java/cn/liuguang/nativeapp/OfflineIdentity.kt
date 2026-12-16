package cn.liuguang.nativeapp

import android.content.Context
import java.security.MessageDigest
import java.util.Base64
import org.json.JSONObject

// The encrypted proof is written only after /auth/me. JWT claims never establish identity locally.
internal class OfflineIdentity(private val storage: Tokens) {
    constructor(context: Context) : this(TokenStore(context, "verified-account"))

    private fun fingerprint(token: String) = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
    )

    fun bind(token: String, user: Member) = synchronized(lock) {
        val encoded = JSONObject().put("server", HOST).put("id", user.id).put("name", user.name)
            .put("fingerprint", fingerprint(token)).toString()
        if (runCatching { storage.read() }.getOrNull() != encoded) storage.save(encoded)
    }

    fun member(token: String, now: Long = System.currentTimeMillis() / 1000): Member? = synchronized(lock) {
        runCatching {
            val data = JSONObject(requireNotNull(storage.read()))
            require(data.getString("server") == HOST && data.getString("fingerprint") == fingerprint(token))
            val claims = JSONObject(Base64.getUrlDecoder().decode(token.split('.')[1]).decodeToString())
            val id = data.getLong("id")
            require(claims.getLong("sub") == id && claims.getLong("exp") > now && claims.getLong("iat") <= now + 300)
            Member(id, data.getString("name"))
        }.getOrNull()
    }

    fun revoke(token: String) = synchronized(lock) {
        val saved = runCatching { storage.read()?.let { JSONObject(it).getString("fingerprint") } }.getOrNull()
        if (saved == fingerprint(token)) storage.clear()
    }

    fun clear() = synchronized(lock) { storage.clear() }

    companion object { private val lock = Any() }
}
