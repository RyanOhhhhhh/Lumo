package cn.liuguang.nativeapp

import java.time.LocalDate
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReviewTest {
    @Test fun searchFiltersUseInclusiveLocalDaysAndIntersectWithWords() {
        val day = LocalDate.of(2026, 12, 1)
        val base = Story(1, "晚风", "2026-11-30T23:59:00", 480, "湖边", null, 0, null, null)
        val photo = Entry(base, listOf(Photo(2, 1, 0, 100, 100)))
        val text = Entry(base.copy(id = 2, offset = 0), emptyList())
        val entries = listOf(photo, text)
        assertEquals(listOf(photo), SearchFilters(day, day).apply(entries, ""))
        assertEquals(listOf(text), SearchFilters(until = day.minusDays(1)).apply(entries, "晚风 湖边"))
        assertEquals(listOf(photo), SearchFilters(hasPhotos = true).apply(entries, "湖边"))
        assertTrue(SearchFilters(day, hasPhotos = false).apply(entries, "").isEmpty())
        assertTrue(SearchFilters().apply(entries, "").isEmpty())
    }
    private val result = """{"id":42,"period_start":"2025-12-31T16:00:00","kind":"monthly","status":"done","content_md":"回忆","stale":true}"""
    @Test fun listAndGenerateUseAccountAndPeriod() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            server.enqueue(MockResponse().setBody("[$result]"))
            val first = api.reports("fixture", "monthly", null).single()
            assertEquals("2026 年 1 月", first.title)
            assertTrue(first.stale)
            assertEquals("/api/reports?kind=monthly&limit=1",server.takeRequest().path)
            server.enqueue(MockResponse().setBody("[]"))
            assertTrue(api.reports("fixture","monthly",42).isEmpty())
            assertEquals("/api/reports?kind=monthly&limit=8&before_id=42", server.takeRequest().path)
            server.enqueue(MockResponse().setBody(result))
            api.generate("fixture","monthly",LocalDate.of(2026,1,2),false)
            val request = server.takeRequest()
            assertEquals("Bearer fixture",request.getHeader("Authorization"))
            assertEquals("/api/reports/generate", request.path)
            val data = JSONObject(request.body.readUtf8())
            assertFalse(data.getBoolean("include_photos"))
            assertFalse(data.getBoolean("force"))
            assertEquals("2026-01-02", data.getString("anchor"))
        }
    }
    @Test fun onlyExplicitPreferencesArePatched() {
        MockWebServer().use { server ->
            val api = LumoApi(server.url("/api").toString())
            val before = ComposePrefs()
            val body = before.diff(before.copy(stay = true))
            assertEquals(1, body.length())
            server.enqueue(MockResponse().setBody(body.toString()))
            assertTrue(api.preferences("fixture", body).stay)
            val req = server.takeRequest()
            assertEquals("PATCH",req.method)
            assertEquals("/api/settings",req.path)
            assertEquals("stay", JSONObject(req.body.readUtf8()).getString("compose_after_save"))
        }
    }
}
