package cn.liuguang.nativeapp

import java.io.File
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountTest {
    private val profile = """{"id":7,"username":"lin","nickname":"小林","email":"lin@example.org",
        "role":"user","is_active":true,"created_at":"2026-01-01T00:00:00","avatar_url":"/api/avatars/7?s=test"}"""

    @Test fun profileRejectsForeignIdentityAndAvatar() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setBody(profile))
            assertTrue(runCatching { api.profile("fixture", 8) }.isFailure)
            server.enqueue(MockResponse().setBody(profile.replace("/api/avatars/7","https://other.example/api/avatars/7")))
            assertNull(api.profile("fixture", 7).avatar)
            server.enqueue(MockResponse().setBody(profile.replace("/avatars/7","/avatars/8")))
            assertNull(api.profile("fixture", 7).avatar)
        }
    }

    @Test fun nameAndAvatarAreAuthenticatedAndSeparate() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setBody(profile))
            val info = api.nickname("fixture",7," 小林 ")
            assertEquals("小林", info.name)
            assertEquals(server.url("/api/avatars/7?s=test").toString(), info.avatar)
            val name = server.takeRequest()
            assertEquals("PATCH", name.method)
            assertEquals("/api/auth/me", name.path)
            assertEquals("""{"nickname":"小林"}""",name.body.readUtf8())
            val file = File.createTempFile("test-avatar", ".jpg")
            try {
                file.writeText("fixture")
                server.enqueue(MockResponse().setBody(profile))
                api.avatar("fixture",7,file,"image/jpeg")
                val upload = server.takeRequest()
                assertEquals("/api/auth/me/avatar", upload.path)
                assertEquals("Bearer fixture",upload.getHeader("Authorization"))
                assertTrue(upload.body.readUtf8().contains("name=\"file\""))
                server.enqueue(MockResponse().setResponseCode(204))
                api.resetAvatar("fixture")
                val reset = server.takeRequest()
                assertEquals("DELETE",reset.method)
                assertEquals("/api/auth/me/avatar",reset.path)
            } finally { file.delete() }
        }
    }

    @Test fun passwordValidationAndNoContentSuccess() {
        assertNotNull(passwordIssue("before", "short", "short"))
        assertNotNull(passwordIssue("before", "before", "before"))
        assertNotNull(passwordIssue("before", "after1", "after2"))
        assertNotNull(passwordIssue("before", "x".repeat(129), "x".repeat(129)))
        assertNull(passwordIssue("before","after1","after1"))
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setResponseCode(204))
            api.changePassword("fixture"," before "," after ")
            val req = server.takeRequest()
            assertEquals("/api/auth/me/password",req.path)
            assertEquals("POST",req.method)
            val body = JSONObject(req.body.readUtf8())
            assertEquals(" before ",body.getString("old_password"))
            assertEquals(" after ",body.getString("new_password"))
        }
    }
}
