package cn.liuguang.nativeapp

import java.util.Base64
import javax.net.ssl.SSLHandshakeException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class OfflineIdentityTest {
    private class Store(var value: String? = null) : Tokens {
        override fun read() = value
        override fun save(token: String) { value = token }
        override fun clear() { value = null }
    }
    private val user = Member(7, "小林")
    private val storage = Store()
    private val identity = OfflineIdentity(storage)
    private val now = System.currentTimeMillis() / 1000
    private val claims = """{"sub":"7","iat":$now,"exp":${now + 3600}}"""
    private val token = "test." + Base64.getUrlEncoder().withoutPadding().encodeToString(claims.toByteArray()) + ".test"

    @Test fun proofBindsVerifiedServerUserTokenAndLifetime() {
        assertNull(identity.member(token))
        identity.bind(token, Member(8, "别人"))
        assertNull(identity.member(token))
        identity.bind(token, user)
        assertEquals(user, identity.member(token))
        assertNull(identity.member(token + "x"))
        assertNull(identity.member(token, now - 301))
        assertNull(identity.member(token, now + 3600))
        identity.revoke(token + "x")
        assertEquals(user, identity.member(token))
        identity.revoke(token)
        assertNull(identity.member(token))
    }

    @Test fun offlineRequiresPriorVerificationAndCannotBypassRevocationOrTls() {
        MockWebServer().use { server ->
            val tokens = Store(token)
            val session = Session(LumoApi(server.url("/api").toString()), tokens, identity)
            server.enqueue(MockResponse().setResponseCode(503))
            assertFalse((session.restore() as Screen.Locked).canUnlock)
            server.enqueue(MockResponse().setBody("""{"id":7,"nickname":"小林","is_active":true}"""))
            server.enqueue(MockResponse().setBody("""{"entry_count":3,"media_count":2,"report_count":0}"""))
            assertFalse((session.restore() as Screen.Home).offline)
            val tls = LumoApi(transport = OkHttpClient.Builder().addInterceptor { throw SSLHandshakeException("test") }.build())
            assertFalse((Session(tls, tokens, identity).restore() as Screen.Locked).canUnlock)
            server.enqueue(MockResponse().setResponseCode(503))
            assertTrue((session.restore() as Screen.Locked).canUnlock)
            assertTrue((session.offline() as Screen.Home).offline)
            server.enqueue(MockResponse().setResponseCode(401))
            assertTrue(session.restore() is Screen.SignIn)
            assertNull(identity.member(token))
            assertTrue(session.offline() is Screen.Locked)
        }
    }
}
