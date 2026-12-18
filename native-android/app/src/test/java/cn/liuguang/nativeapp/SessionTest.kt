package cn.liuguang.nativeapp

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SessionTest {
    private val server = MockWebServer()
    private val api = LumoApi(server.url("/api").toString())
    private var saved: String? = null
    private val tokens = object : Tokens {
        override fun read() = saved
        override fun save(token: String) { saved = token }
        override fun clear() { saved = null }
    }
    private val session = Session(api, tokens)
    private val profile = """{"id":7,"nickname":"小林","is_active":true}"""
    private val totals = """{"entry_count":5,"media_count":7,"report_count":2}"""

    @After fun stop() = server.shutdown()
    private fun reply(json: String, code: Int = 200) {
        server.enqueue(MockResponse().setResponseCode(code).setBody(json))
    }

    @Test fun loginConfirmsIdentityAndCanRestoreWithoutPassword() {
        reply("""{"access_token":"session1","user":{"id":123}}""")
        reply(profile)
        reply(totals)
        val home = session.signIn(" lin@example.org ", " p + ") as Screen.Home
        assertEquals(Member(7, "小林"), home.member)
        assertEquals(Totals(5, 7, 2), home.totals)
        assertEquals("session1", saved)
        val login = server.takeRequest()
        assertEquals("POST", login.method)
        assertEquals("/api/auth/login", login.path)
        assertNull(login.getHeader("Authorization"))
        val body = JSONObject(login.body.readUtf8())
        assertEquals("lin@example.org", body.getString("identifier"))
        assertEquals(" p + ", body.getString("password"))
        listOf("/api/auth/me", "/api/settings/stats").forEach {
            val request = server.takeRequest()
            assertEquals(it, request.path)
            assertEquals("Bearer session1", request.getHeader("Authorization"))
        }
        reply(profile)
        assertEquals(home.copy(totals = null), session.restore())
        session.logout()
        assertNull(saved)
        assertEquals(Screen.SignIn(), session.restore())
        assertEquals(4, server.requestCount)
    }

    @Test fun failureAfterLoginNeverSavesUnverifiedToken() {
        reply("""{"access_token":"session1"}""")
        reply("{}", 401)
        assertTrue(session.signIn("lin", "p") is Screen.SignIn)
        assertNull(saved)
        assertEquals(2, server.requestCount)
    }

    @Test fun unavailableServerLocksDataAndRevocationClearsSession() {
        saved = "previous"
        reply("{}", 503)
        assertTrue(session.restore() is Screen.Locked)
        assertEquals("previous", saved)
        reply("{}", 401)
        assertTrue(session.restore() is Screen.SignIn)
        assertNull(saved)
    }

    @Test fun disabledAccountCannotSeeStats() {
        saved = "previous"
        reply("""{"is_active":false}""")
        assertTrue(session.restore() is Screen.SignIn)
        assertNull(saved)
        assertEquals(1, server.requestCount)
    }

    @Test fun statsFailureIsNotShownAsZero() {
        reply("""{"access_token":"first"}""")
        reply(profile)
        reply("invalid response", 502)
        assertNull((session.signIn("lin","pass") as Screen.Home).totals)
        reply("""{"access_token":"next"}""")
        reply(profile)
        reply("{}", 403)
        assertTrue(session.signIn("lin","pass") is Screen.SignIn)
        assertNull(saved)
    }

    @Test fun incorrectLoginAndRateLimit() {
        reply("{}", 401)
        assertEquals(Screen.SignIn("账号或密码不正确"), session.signIn("lin", "x"))
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", 31))
        val screen = session.signIn("lin", "x") as Screen.SignIn
        assertTrue(screen.error!!.contains("31"))
        assertNull(saved)
    }

    @Test fun doesNotForwardCredentialsToRedirects() {
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", "/untrusted"))
        assertTrue(session.signIn("lin", "p") is Screen.SignIn)
        assertEquals(1, server.requestCount)
    }

    @Test fun healthReadsExpectedServiceOnly() {
        reply("""{"status":"ok","app":"留光","version":"0.19.1"}""")
        assertEquals("0.19.1", api.health())
        assertEquals("/api/health", server.takeRequest().path)
        reply("""{"status":"ok","app":"other","version":"1"}""")
        assertThrows(IllegalStateException::class.java) { api.health() }
    }
}
