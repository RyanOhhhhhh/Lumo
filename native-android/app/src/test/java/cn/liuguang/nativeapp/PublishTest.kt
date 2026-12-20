package cn.liuguang.nativeapp

import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.rules.TemporaryFolder

class PublishTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer()
    private val api = LumoApi(server.url("/api").toString())
    private fun reply(value: String, status: Int = 201) =
        server.enqueue(MockResponse().setResponseCode(status).setBody(value))
    @After fun close() = server.shutdown()

    @Test fun firstGpsFollowsOrderPreservesManualAndClear() {
        fun image(gps: Point?) = Attachment(UUID.randomUUID().toString(),"image/jpeg",gps)
        val a = image(null)
        val b = image(Point(30.0,120.0))
        val c = image(Point(31.0,121.0))
        val draft = Draft(photos=listOf(a,b,c),place=Place(Point(1.0,2.0),automatic=true))
        val picked = draft.orderedPlace(true)
        assertEquals(b.key,picked?.photoKey)
        val saved = Draft.decode(draft.copy(place=picked).encode())
        assertEquals(c.key,saved.copy(photos=listOf(c,a,b)).orderedPlace(true)?.photoKey)
        assertEquals(c.key,saved.copy(photos=listOf(a,c)).orderedPlace(true)?.photoKey)
        assertNull(saved.copy(photos=listOf(a)).orderedPlace(true))
        val manual = Place(Point(1.0,2.0),manual=true)
        assertEquals(manual,saved.copy(place=manual).orderedPlace(true))
        assertNull(Draft.decode(saved.copy(place=null,skipPhotoLocation=true).encode()).orderedPlace(true))
        assertNull(saved.copy(place=null).orderedPlace(false))
    }

    @Test fun serverClockOrExplicitLocalTime() {
        val zone = ZoneId.of("Asia/Shanghai")
        val instant = Draft(text = "  留光  ").start(zone).payload()
        assertFalse(instant.has("happened_at"))
        assertFalse(instant.has("lat"))
        assertEquals(480, instant.getInt("tz_offset_minutes"))
        assertEquals("留光", instant.getString("content"))
        val manual = Draft(text = "雪", mood = "happy", time = LocalDateTime.parse("2026-01-01T00:03:00"),
            place = Place(Point(30.3,120.2), label = "湖边")).start(ZoneId.of("America/New_York"))
        val data = manual.payload()
        assertEquals(-300, data.getInt("tz_offset_minutes"))
        assertEquals("2026-01-01T00:03", data.getString("happened_at"))
        assertEquals("wgs84", data.getString("coord_system"))
        assertEquals("湖边", data.getString("place_name"))
        assertEquals(manual, Draft.decode(manual.encode()))
        assertThrows(IllegalArgumentException::class.java) { Draft(text = "   ").start() }
    }

    @Test fun textOnlyLostAcknowledgementReusesSubmissionKey() = runBlocking {
        val input = Draft(text = "散步")
        var saved = input
        reply("{}", 503)
        val error = runCatching { publish(saved, folder.root, api, "session") { saved = it } }.exceptionOrNull()
        assertEquals(503, (error as ApiFailure).status)
        val frozen = Draft.decode(saved.encode())
        assertTrue(frozen.started)
        reply("""{"id":50}""")
        assertEquals(50L, publish(frozen, folder.root, api, "session") {}.entryId)
        assertEquals(2, server.requestCount)
        repeat(2) {
            val call = server.takeRequest()
            assertEquals("POST", call.method)
            assertEquals("/api/entries", call.path)
            assertEquals(input.key, call.getHeader("Idempotency-Key"))
            assertEquals("Bearer session", call.getHeader("Authorization"))
            assertEquals("散步", JSONObject(call.body.readUtf8()).getString("content"))
        }
    }

    @Test fun photoOnlyRetrySkipsFirstUpload() = runBlocking {
        val photos = List(2) { i ->
            Attachment(UUID.randomUUID().toString(), "image/jpeg").also { it.file(folder.root).writeText("image-$i") }
        }
        var saved = Draft(photos = photos)
        reply("""{"id":71}""")
        reply("""{"id":101}""")
        reply("{}", 503)
        val failure = runCatching { publish(saved, folder.root, api, "t") { saved = it } }.exceptionOrNull()
        assertEquals(503, (failure as ApiFailure).status)
        assertEquals(1, saved.uploaded)
        assertEquals(71L, saved.entryId)
        reply("""{"id":102}""")
        val result = publish(Draft.decode(saved.encode()), folder.root, api, "t") {}
        assertEquals(2, result.uploaded)
        assertEquals(4, server.requestCount)
        assertEquals("/api/entries", server.takeRequest().path)
        listOf(0,1,1).forEach { i ->
            val call = server.takeRequest()
            assertEquals("/api/entries/71/media", call.path)
            assertEquals(photos[i].key, call.getHeader("Idempotency-Key"))
            assertEquals("Bearer t", call.getHeader("Authorization"))
            val payload = call.body.readUtf8()
            assertTrue(payload.contains("name=\"file\""))
            assertTrue(payload.contains("image-$i"))
        }
    }

    @Test fun missingFileNeverCreatesEmptyEntry() = runBlocking {
        val input = Draft(photos = listOf(Attachment(UUID.randomUUID().toString(), "image/jpeg")))
        assertTrue(runCatching { publish(input, folder.root, api, "t") {} }.exceptionOrNull() is PhotoIssue)
        assertEquals(0, server.requestCount)
    }
}
