package cn.liuguang.nativeapp

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class JournalTest {
    @Test fun repeatedAlertsIgnoreOrderAndDuplicates() {
        assertEquals("",alertKey(emptyList()))
        assertEquals(alertKey(listOf("云盘","NAS")),alertKey(listOf("NAS","云盘","NAS")))
        assertNotEquals(alertKey(listOf("云盘")),alertKey(listOf("云盘","NAS")))
    }

    @Test fun cursorSyncMergesVisibilityAndSupportsOldServers() {
        val cursor = "c".repeat(32)
        val saved = parseEntry(JSONObject(row)).copy(stamp="a".repeat(64))
        val known = mapOf(11L to saved)
        val changed = JSONObject(row).put("id",12).put("sync_stamp","b".repeat(64))
        reply("""{"cursor":"$cursor","full":false,"removed":[11],"items":[$changed]}""")
        val change = api.delta("t",cursor)!!
        assertEquals(12L, mergeDelta(known,change).single().entry.story.id)
        val request = server.takeRequest()
        assertEquals("/api/entries/delta",request.path)
        assertEquals(cursor,JSONObject(request.body.readUtf8()).getString("cursor"))
        val invalid = JSONObject("""{"removed":[12],"items":[$changed]}""")
        assertThrows(IllegalStateException::class.java) { mergeDelta(known,invalid) }
        server.enqueue(MockResponse().setResponseCode(404).setBody("{}"))
        assertNull(api.delta("t",null))
    }

    @Test fun mergeKeepsOnlyAcknowledgedEntriesAndRejectsBrokenManifest() {
        val saved = parseEntry(JSONObject(row)).copy(stamp="a".repeat(64))
        val known = mapOf(11L to saved)
        reply("""{"full":false,"keep":[11],"items":[],"total":1}""")
        assertEquals(listOf(saved),api.changes("t",known))
        val request = server.takeRequest()
        assertEquals("/api/entries/changes",request.path)
        assertEquals("a".repeat(64),JSONObject(request.body.readUtf8()).getString("11"))
        val changed = JSONObject(row).put("id",12).put("sync_stamp","b".repeat(64))
        assertEquals(12L,mergeChanges(known,JSONObject("""{"full":false,"keep":[],"items":[$changed],"total":1}"""))!!.single().entry.story.id)
        assertNull(mergeChanges(known,JSONObject("""{"full":true}""")))
        for (ids in listOf("[11,11]","[12]","[]")) {
            assertThrows(IllegalStateException::class.java) {
                mergeChanges(known,JSONObject("""{"full":false,"keep":$ids,"items":[],"total":1}"""))
            }
        }
    }

    private val server = MockWebServer()
    @Test fun mapChoiceConvertsToStoredWgsAndKeepsManualSource() {
        for (point in listOf(Point(31.2304,121.4737),Point(27.8,114.38),Point(51.5,-.12),Point(-34.0,151.0))) {
            val (x,y) = point.project()
            val restored = unproject(x,y)
            assertEquals(point.lat, restored.lat, .000001)
            assertEquals(point.lng, restored.lng, .000001)
        }
        val draft = Draft(text = "散步", place = Place(Point(31.2,121.4),manual = true))
        assertEquals(draft, Draft.decode(draft.encode()))
    }

    @Test fun regionAndPeriodUseSavedNamesAndLocalTime() {
        assertEquals("江西省" to "宜春市", region("宜阳小区 袁州区 宜春市 江西省"))
        assertEquals("上海市" to "上海市", region("外滩 黄浦区 上海市"))
        assertEquals(null to null, region("湖边超市"))
        val entry = parseEntry(JSONObject(row)).entry
        val pin = Pin(entry,0.0,0.0)
        assertTrue(FootprintPeriod(2026,12).matches(pin))
        assertTrue(FootprintPeriod(2026).matches(pin))
        assertFalse(FootprintPeriod(2026,11).matches(pin))
    }
    private val api = LumoApi(server.url("/api").toString())
    private val row = """{"id":11,"content":"日出","happened_at":"2026-11-30T16:30:00.000123","happened_tz_offset":480,"media":[]}"""
    private fun reply(json: String) = server.enqueue(MockResponse().setBody(json))
    @After fun stop() = server.shutdown()

    @Test fun milestonesPreferAnniversariesAndSkipToday() {
        val today = java.time.LocalDate.of(2026,12,29)
        val story = parseEntry(JSONObject(row)).entry.story
        fun entry(days: Long) = Entry(story.copy(id=days,happenedAt=today.minusDays(days).toString()+"T04:00:00",
            mood="happy",place=null,lat=null,lng=null),emptyList())
        val note = entry(100)
        val photo = entry(2).copy(photos=listOf(Photo(2,2,0,50,50)))
        assertNull(dailyHighlight(listOf(entry(0),entry(-1)),today))
        assertEquals(note,dailyHighlight(listOf(photo,note),today))
        assertEquals(entry(1000),dailyHighlight(listOf(photo,entry(1000)),today))
        assertEquals(entry(365),dailyHighlight(listOf(note,entry(365)),today))
        assertTrue(MemoryTheme.NOTE.accepts(note))
        assertTrue(MemoryTheme.JOY.accepts(note))
        assertFalse(MemoryTheme.PLACE.accepts(note))
        assertTrue(MemoryTheme.PHOTO.accepts(photo))
        assertFalse(MemoryTheme.NOTE.accepts(photo))
        val state = MemoryState()
        state.draw(listOf(note,photo))
        val first = state.surprise
        state.theme = MemoryTheme.PHOTO
        state.draw(listOf(photo))
        state.theme = MemoryTheme.ANY
        state.draw(listOf(note,photo))
        assertNotEquals(first,state.surprise)
    }

    @Test fun memoriesCountDistinctDatesAndOnlyEarlierAnniversaries() {
        val story = parseEntry(JSONObject(row)).entry.story
        fun day(id: Long, date: String) = Entry(story.copy(id = id, happenedAt = date + "T04:00:00"),
            listOf(Photo(id,id,0,50,50)))
        val all = listOf(day(1,"2024-02-28"),day(2,"2024-02-29"),day(3,"2024-02-29"),
            day(4,"2024-03-01"),day(5,"2024-03-04"),day(6,"2025-03-01"))
        val review = YearReview(all,2024)
        assertEquals(4,review.dates.size)
        assertEquals(5,review.photos)
        assertEquals(3,review.longest)
        assertEquals(3,review.months[2])
        val today = java.time.LocalDate.of(2025,3,1)
        assertEquals(listOf(all[3]), all.anniversaries(today))
        assertEquals(all[3], widgetEntry(all,today))
        assertEquals(all[0],widgetEntry(all,today,1L))
        assertEquals(all[3],widgetEntry(all,today,6L))
        assertEquals(all[3],widgetEntry(all,today,999L))
        val pair = listOf(all[0].copy(photos=all[0].photos+Photo(99,1,1,50,50)),all[5])
        assertEquals(WidgetPhoto(1,99),pickCachedPhoto(pair,setOf(1L,99L,6L),today,1L,1L,true))
        assertEquals(WidgetPhoto(1,99),pickCachedPhoto(pair,setOf(99L),today,1L,1L,false))
        assertEquals(WidgetPhoto(1,99),pickCachedPhoto(pair,setOf(1L,99L),today,1L,99L,false))
        assertNull(pickCachedPhoto(pair,setOf(6L),today,null,null,true))
        assertEquals(setOf(28,29),monthMarks(all,java.time.LocalDate.of(2024,2,29)))
        assertEquals(setOf(1),monthMarks(all,today))
        assertTrue(monthMarks(all,today.plusMonths(1)).isEmpty())
        assertNull(widgetEntry(listOf(all[5]),today))
        assertEquals(2, all.anniversaries(java.time.LocalDate.of(2028,2,29)).size)
    }

    @Test fun remindersAlwaysScheduleNextLocalTime() {
        val now = java.time.ZonedDateTime.parse("2026-12-31T20:00:00+08:00[Asia/Shanghai]")
        assertEquals(now.plusHours(1), nextReminder(now,21*60))
        assertEquals(now.plusDays(1), nextReminder(now,20*60))
        assertEquals(now.plusHours(4), nextReminder(now,0))
    }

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
        assertEquals(listOf(11L,12L), journal().map { it.entry.story.id })
        assertEquals("Bearer t", server.takeRequest().getHeader("Authorization"))
        assertEquals("a&b+", server.takeRequest().requestUrl!!.queryParameter("cursor"))
        reply(row)
        assertTrue(api.detail("t",11).entry.photos.isEmpty())
        assertEquals("/api/entries/11", server.takeRequest().path)
    }

    private fun journal() = kotlinx.coroutines.runBlocking { api.journal("t") }

    @Test fun retriesOnlyFailedPageOnce() {
        val other = JSONObject(row).put("id", 12)
        reply("""{"items":[$row],"next_cursor":"next","total":2}""")
        server.enqueue(MockResponse().setResponseCode(503))
        reply("""{"items":[$other],"total":2}""")
        assertEquals(2, journal().size)
        server.takeRequest()
        val failed = server.takeRequest()
        assertEquals("next", failed.requestUrl!!.queryParameter("cursor"))
        assertEquals(failed.path, server.takeRequest().path)
        for (status in listOf(401,403,429,504,504)) server.enqueue(MockResponse().setResponseCode(status))
        for (status in listOf(401,403,429,504))
            assertEquals(status, assertThrows(ApiFailure::class.java) { journal() }.status)
        assertEquals(8, server.requestCount)
    }

    @Test fun previewBudget() {
        assertEquals(2048, previewEdge(128L shl 20))
        assertEquals(4096, previewEdge(1024L shl 20))
    }

    @Test fun cannotReplaceCacheFromPartialOrRepeatedPages() {
        reply("""{"items":[$row],"total":2}""")
        assertThrows(IllegalStateException::class.java) { journal() }
        val other = JSONObject(row).put("id", 12)
        for (last in listOf(
            """{"items":[$other],"next_cursor":"same","total":3}""",
            """{"items":[$other],"total":2}""",
            """{"items":[$row,$other],"total":3}""",
            """{"items":[],"next_cursor":"new","total":3}""",
            """{"items":[$other]}"""
        )) {
            reply("""{"items":[$row],"next_cursor":"same","total":3}""")
            reply(last)
            assertThrows(IllegalStateException::class.java) { journal() }
        }
        assertThrows(IllegalArgumentException::class.java) {
            parseEntry(JSONObject(row).put("status","hidden"))
        }
    }

    @Test fun rangeCheckOnlyAcceptsExactSignedSuffix() {
        val url = "/api/media/13/file?v=original&e=1&s=example"
        val link = Links("","",url)
        fun tail(bytes: ByteArray,range: String = "bytes 98-99/100",status: Int = 206) {
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Content-Type","image/jpeg")
                .setHeader("Content-Range",range).setBody(okio.Buffer().write(bytes)))
        }
        tail(byteArrayOf(-1,-39))
        assertFalse(api.mayHaveClip(13,link))
        val req = server.takeRequest()
        assertEquals("bytes=-2",req.getHeader("Range"))
        assertNull(req.getHeader("Authorization"))
        tail(byteArrayOf(1,2))
        assertTrue(api.mayHaveClip(13,link))
        tail(byteArrayOf(1,2),"bytes 0-1/100")
        assertThrows(java.io.IOException::class.java) { api.mayHaveClip(13,link) }
        tail(byteArrayOf(1,2),status=200)
        assertThrows(java.io.IOException::class.java) { api.mayHaveClip(13,link) }
        assertThrows(IllegalArgumentException::class.java) { api.mayHaveClip(14,link) }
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
