package cn.liuguang.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import kotlinx.coroutines.runBlocking
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

class JournalDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val item = """{"id":1,"content":"早晨的第一缕光","happened_at":"2026-11-30T23:42:00","happened_tz_offset":480,
        "place_name":"湖边","mood":"calm","media":[
        {"id":8,"width":480,"height":320,"sort":0,"thumb_url":"/api/media/8/file?v=thumb","display_url":"/api/media/8/file?v=display","original_url":"/api/media/8/file?v=original"},
        {"id":9,"width":480,"height":320,"sort":1,"thumb_url":"/api/media/9/file?v=thumb","display_url":"/api/media/9/file?v=display","original_url":"/api/media/9/file?v=original"}]}"""
    private val text = """{"id":2,"content":"风小了，走路回家。","happened_at":"2026-11-25T10:20:00","happened_tz_offset":480,"media":[]}"""

    private fun memory() = Room.inMemoryDatabaseBuilder(context, JournalDb::class.java).build()

    private fun preview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("preview") != "yes") return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        context.cacheDir.resolve("$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun cachedTimelineAndTwoQueuedPostsWorkWithoutNetwork() {
        val db = memory()
        val tasks = Room.inMemoryDatabaseBuilder(context, OutboxDb::class.java).build()
        val calls = CopyOnWriteArrayList<String>()
        val api = LumoApi(transport = OkHttpClient.Builder().addInterceptor {
            calls.add(it.request().url.encodedPath)
            throw java.io.IOException()
        }.build())
        val reader = JournalReader(context, -95, api, "fixture", db)
        val queue = Outbox(context, -95, tasks.pending()) { _, _, _ -> }
        try {
            db.journal().replace(listOf(parseEntry(JSONObject(text)).entry))
            runBlocking {
                queue.enqueue(Draft(text = "早餐摊开门了，买了两个热包子。"), context.cacheDir)
                queue.enqueue(Draft(text = "路过公园，银杏叶落了一地。"), context.cacheDir)
            }
            val home = Screen.Home(Member(-95, "测试"), null, null, offline = true)
            compose.setContent { LumoTheme { JournalPage(home, reader, {}, outbox = queue) {} } }
            compose.waitUntil(8000) { compose.onAllNodesWithText("待同步 2 条").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("离线浏览 · 仅显示本机缓存").assertIsDisplayed()
            compose.onNodeWithText("风小了，走路回家。").assertIsDisplayed()
            compose.onNodeWithText("待同步 2 条").performClick()
            compose.onNodeWithText("同步队列").assertIsDisplayed()
            preview("queue")
            compose.onAllNodesWithText("移除")[0].performClick()
            compose.onNodeWithText("移除本机待发记录？").assertIsDisplayed()
            compose.onNode(hasText("移除") and hasAnyAncestor(isDialog())).performClick()
            compose.waitUntil(5000) { tasks.pending().all(-95).size == 1 }
            assertTrue(calls.isEmpty())
        } finally {
            reader.close()
            tasks.close()
        }
    }

    @Test fun accountCacheCanBeReopened() {
        // Negative IDs belong only to test fixtures.
        val entry = parseEntry(JSONObject(text)).entry
        fun visit(id: Long, block: (JournalDb) -> Unit) {
            val db = JournalDb.open(context, id)
            try { block(db) } finally { db.close() }
        }
        visit(-81) { it.journal().replace(listOf(entry)) }
        visit(-82) { assertTrue(it.journal().entries().isEmpty()) }
        visit(-81) {
            assertEquals(entry, it.journal().entries().single())
            it.journal().replace(emptyList())
        }
    }

    @Test fun replacementIsAtomicAndPrunesHiddenPhotos() {
        val db = memory()
        val other = memory()
        try {
            val dao = db.journal()
            val entry = parseEntry(JSONObject(item)).entry
            dao.replace(listOf(entry))
            dao.saveIfVisible(Thumbnail(8, byteArrayOf(7)))
            assertTrue(other.journal().entries().isEmpty())
            assertEquals(entry, dao.entries().single())
            assertTrue(runCatching { dao.replace(listOf(entry, entry)) }.isFailure)
            assertEquals(entry, dao.entries().single())
            dao.update(1, entry.copy(photos = entry.photos.takeLast(1)))
            assertNull(dao.thumbnail(8))
            dao.saveIfVisible(Thumbnail(9, byteArrayOf(6)))
            dao.replace(emptyList())
            dao.saveIfVisible(Thumbnail(9, byteArrayOf(5)))
            assertNull(dao.thumbnail(9))
            assertTrue(dao.entries().isEmpty())
        } finally {
            db.close()
            other.close()
        }
    }

    @Test fun readBrowseZoomAndReturn() {
        val calls = CopyOnWriteArrayList<String>()
        val sample = ByteArrayOutputStream().apply {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                .compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            val body = when (path) {
                "/api/entries" -> """{"items":[$item,$text],"total":2}""".toResponseBody()
                "/api/entries/1" -> item.toResponseBody()
                "/api/entries/2" -> text.toResponseBody()
                else -> {
                    check(request.header("Authorization") == null)
                    calls.add(request.url.queryParameter("v")!!)
                    sample.toResponseBody("image/png".toMediaType())
                }
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val reader = JournalReader(context, 77, LumoApi(transport = client), "fixture", memory())
        val home = Screen.Home(Member(77, "示例"), null, null)
        try {
            compose.setContent { LumoTheme { JournalPage(home, reader, { error("unexpected 401") }) {} } }
            compose.waitUntil(8000) { calls.count { it == "thumb" } >= 2 }
            compose.onNodeWithText("07:42").assertExists()
            preview("timeline")
            compose.onNodeWithText("12 月").performClick()
            compose.onNodeWithText("早晨的第一缕光").assertDoesNotExist()
            compose.onNodeWithText("12 月").performClick()
            compose.onNodeWithText("早晨的第一缕光").performClick()
            compose.waitUntil(8000) { calls.contains("display") }
            compose.onNodeWithText("2026 年 12 月 1 日").assertExists()
            preview("detail")
            compose.onNodeWithContentDescription("查看照片 1").performClick()
            compose.onNodeWithText("1 / 2").assertExists()
            assertFalse(calls.contains("original"))
            compose.onNodeWithText("查看原图").performClick()
            compose.waitUntil(8000) { calls.contains("original") }
            compose.onNodeWithContentDescription("照片 1").performTouchInput { swipeLeft() }
            compose.onNodeWithText("2 / 2").assertExists()
            compose.onNodeWithContentDescription("照片 2").performTouchInput { swipeRight() }
            compose.onNodeWithText("1 / 2").assertExists()
            compose.onNodeWithContentDescription("照片 1").performTouchInput { doubleClick() }
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("风小了，走路回家。").performScrollTo().performClick()
            compose.onNodeWithText("2026 年 11 月 25 日").assertExists()
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("2026 年").performClick()
            compose.onNodeWithText("12 月").assertDoesNotExist()
            compose.onNodeWithText("年月").performClick()
            compose.onNodeWithText("11 月").performClick()
            compose.onNodeWithText("风小了，走路回家。").assertIsDisplayed()
        } finally {
            reader.close()
        }
    }
}
