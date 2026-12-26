package cn.liuguang.nativeapp

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class TrashTest {
    @Test fun alertOwnerMustMatchCurrentAccount() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setBody("""{"access_token":"test"}"""))
            server.enqueue(MockResponse().setBody("""{"role":"admin","is_active":true,"id":23}"""))
            val admin = api.adminSession("a","p")
            assertEquals(23L,admin.alertOwner(23L))
            assertNull(admin.alertOwner(24L))
        }
    }

    @Test fun userAndDisabledAdminCannotOpenTrash() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            for (profile in listOf("""{"role":"user","is_active":true}""", """{"role":"admin","is_active":false}""")) {
                server.enqueue(MockResponse().setBody("""{"access_token":"test"}"""))
                server.enqueue(MockResponse().setBody(profile))
                assertEquals(403, (runCatching { api.adminSession("a","p") }.exceptionOrNull() as ApiFailure).status)
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun adminReceivesOnlyDeletedAndRecoveryPreservesHiddenState() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            val admin = AdminSession("test-admin",1L)
            val row = """{"id":8,"user_id":5,"status":"deleted","happened_at":"2026-12-16T18:30:00",
                "happened_tz_offset":480,"content":"片段","media_count":2}"""
            server.enqueue(MockResponse().setBody("""{"items":[$row],"total":21}"""))
            val item = api.trash(admin,2).rows.single()
            assertEquals("2026-12-17",item.date.toString())
            assertEquals("/api/admin/entries?state=deleted&page=2&size=20", server.takeRequest().path)
            server.enqueue(MockResponse().setBody(row.replace("deleted","hidden")))
            assertTrue(api.recover(admin,item))
            val request = server.takeRequest()
            assertEquals("/api/admin/entries/8",request.path)
            assertEquals("PATCH",request.method)
            assertEquals("Bearer test-admin",request.getHeader("Authorization"))
            assertEquals("""{"deleted":false}""",request.body.readUtf8())
            server.enqueue(MockResponse().setBody("""{"items":[${row.replace("deleted","normal")}],"total":1}"""))
            assertTrue(runCatching { api.trash(admin,1) }.isFailure)
        }
    }

    @Test fun invalidSessionIsNotTreatedAsBadPassword() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setResponseCode(403))
            server.enqueue(MockResponse().setResponseCode(401))
            val e = runCatching { api.deleteEntry("stale",1,"p") }.exceptionOrNull()
            assertEquals(401,(e as ApiFailure).status)
        }
    }
}
