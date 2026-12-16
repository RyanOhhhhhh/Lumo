package cn.liuguang.nativeapp

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class JournalTest {
    private val server = MockWebServer()
    private val api = LumoApi(server.url("/api").toString())
    private val row = """{"id":11,"content":"日出","happened_at":"2026-11-30T16:30:00.000123","happened_tz_offset":480,"media":[]}"""
    private fun reply(json: String) = server.enqueue(MockResponse().setBody(json))
    @After fun stop() = server.shutdown()

    @Test fun dateAtCaptureAndOldMood() {
        val entry = parseEntry(JSONObject(row)).entry
        assertEquals("2026-12-01T00:30:00.000123", entry.localTime.toString())
        val west = parseEntry(JSONObject(row).put("happened_at", "2026-01-01T01:00:00Z")
            .put("happened_tz_offset", -420)).entry
        assertEquals("2025-12-31T18:00", west.localTime.toString())
        assertEquals("😄 开心", "happy".moodLabel())
        assertEquals("小确幸", "小确幸".moodLabel())
        assertEquals(listOf(entry, west), listOf(west, entry).chronological())
    }

    @Test fun encodedPaginationAndScopedDetail() {
        val other = JSONObject(row).put("id", 12)
        reply("""{"items":[$row],"next_cursor":"a&b+","total":2}""")
        reply("""{"items":[$other],"next_cursor":null,"total":2}""")
        assertEquals(listOf(11L,12L), api.journal("t").map { it.entry.story.id })
        assertEquals("Bearer t", server.takeRequest().getHeader("Authorization"))
        assertEquals("a&b+", server.takeRequest().requestUrl!!.queryParameter("cursor"))
        reply(row)
        assertTrue(api.detail("t",11).entry.photos.isEmpty())
        assertEquals("/api/entries/11", server.takeRequest().path)
    }

    @Test fun cannotReplaceCacheFromPartialOrRepeatedPages() {
        reply("""{"items":[$row],"total":2}""")
        assertThrows(IllegalStateException::class.java) { api.journal("t") }
        repeat(2) { reply("""{"items":[$row],"next_cursor":"same"}""") }
        assertThrows(IllegalStateException::class.java) { api.journal("t") }
        assertThrows(IllegalArgumentException::class.java) {
            parseEntry(JSONObject(row).put("status","hidden"))
        }
    }

    @Test fun signedThumbnailsAreSameServerAndNeverCarryBearer() {
        val path = "/api/media/13/file?v=thumb&e=1&s=example"
        server.enqueue(MockResponse().setHeader("Content-Type","image/jpeg").setBody("sample"))
        assertEquals("sample", api.thumb(13,path).decodeToString())
        val request = server.takeRequest()
        assertEquals(path, request.path)
        assertNull(request.getHeader("Authorization"))
        listOf("https://example.org$path", "//example.org$path", path.replace("thumb","original"), "$path&v=display")
            .forEach { bad -> assertThrows(IllegalArgumentException::class.java) { api.thumb(13,bad) } }
    }
}
