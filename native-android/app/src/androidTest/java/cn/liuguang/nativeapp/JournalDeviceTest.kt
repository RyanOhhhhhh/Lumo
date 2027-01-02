package cn.liuguang.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.dp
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

    // Older mock servers only handle full pages and the changes endpoint.
    private fun legacyServer() = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        if (req.url.encodedPath == "/api/entries/delta") {
            check(req.method == "POST")
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(404).message("Not Found").body("{}".toResponseBody()).build()
        } else chain.proceed(req)
    }

    @Test fun cursorSyncUsesCurrentServerBeforeFullPage() = runBlocking {
        val cursor = "a".repeat(32)
        var probes = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val body = when (req.url.encodedPath) {
                "/api/entries/delta" -> {
                    check(req.method == "POST")
                    probes++
                    """{"full":true,"cursor":"$cursor"}"""
                }
                "/api/entries" -> """{"items":[$text],"total":1}"""
                else -> error("Unexpected request: ${req.url.encodedPath}")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context, -687, LumoApi(transport = client), "fixture", memory())
        try {
            assertEquals(2L, reader.refresh().single().story.id)
            assertEquals(1, probes)
        } finally { reader.close() }
    }

    @Test fun motionBudgetIsSharedByReaderAndWorkerButIsolatedByAccount() {
        val library = MotionLibrary(context, -680)
        val worker = MotionLibrary(context, -680)
        val other = MotionLibrary(context, -681)
        val photo = Photo(56, 3, 0, 12, 12)
        val file = java.io.File.createTempFile("test-movie", ".mp4", context.cacheDir)
        try {
            library.changeBudget(32)
            other.changeBudget(128)
            assertEquals(32, worker.budgetMb)
            assertEquals(128, other.budgetMb)
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            worker.store(photo, file)
            assertTrue(library.cached(photo))
            assertFalse(library.copyForPlayback(photo, file))
            assertFalse(worker.cached(photo))
            val fixture = InstrumentationRegistry.getInstrumentation().context.assets
                .open("motion-fixture.mp4").use { it.readBytes() }
            file.writeBytes(fixture)
            worker.store(photo, file)
            assertTrue(library.copyForPlayback(photo, file))
            other.store(photo, file)
            library.changeBudget(0)
            assertFalse(worker.cached(photo))
            worker.store(photo, file)
            assertFalse(library.cached(photo))
            assertTrue(other.cached(photo))
            assertArrayEquals(fixture, file.readBytes())
        } finally {
            file.delete()
            library.clear()
            other.clear()
            library.changeBudget(64)
            other.changeBudget(64)
        }
    }

    @Test fun syncRequestUsesAuthenticatedPhotoPairs() {
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/api/media/favorites",request.url.encodedPath)
            assertEquals("Bearer fixture",request.header("Authorization"))
            val body = okio.Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
            val change = JSONObject(body).getJSONArray("changes").getJSONObject(0)
            assertEquals(1,change.getInt("entry"))
            assertEquals(8,change.getInt("photo"))
            assertFalse(change.getBoolean("saved"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"favorites":["1-9"]}""".toResponseBody()).build()
        }.build()
        assertEquals(setOf("1-9"),LumoApi(transport=transport).favorites("fixture",mapOf("1-8" to false)))
    }

    @Test fun batchShareUsesReadOnlyUrisInSelectionOrder() {
        val dir = context.cacheDir.resolve("shared-images").apply { mkdirs() }
        val files = List(2) {
            val file = java.io.File.createTempFile("batch-test",".jpg",dir)
            file.outputStream().use { Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,90,it) }
            OriginalFile(file,"image/jpeg")
        }
        try {
            val chooser = sharePhotos(context,files)
            @Suppress("DEPRECATION")
            val intent = requireNotNull(chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT))
            assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE,intent.action)
            assertEquals(0,intent.flags and android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertEquals(2,intent.clipData!!.itemCount)
            for ((i,original) in files.withIndex()) {
                assertEquals(original.file.name,intent.clipData!!.getItemAt(i).uri.lastPathSegment)
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val uri = original.save(context)
                    try {
                        val actual = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                        assertArrayEquals(original.file.readBytes(),actual)
                    } finally { context.contentResolver.delete(uri,null,null) }
                }
            }
        } finally { files.forEach { it.file.delete() } }
    }

    @Test fun legacyStarsMergeAndOfflineRemovalSurvivesRestart() = runBlocking {
        val uid = -98452L
        val prefs = context.getSharedPreferences("$HOST-$uid-photo-favorites",0)
        prefs.edit().clear().putStringSet("ids",setOf("1-8")).commit()
        try {
            val visible = setOf("1-8","1-9")
            val stars = PhotoFavorites(context,uid)
            stars.sync(visible) {
                assertEquals(mapOf("1-8" to true),it)
                visible
            }
            assertEquals(visible,stars.keys)
            stars.toggle(parseEntry(JSONObject(item)).entry.photos.first())
            val restored = PhotoFavorites(context,uid)
            restored.sync(visible) {
                assertEquals(mapOf("1-8" to false),it)
                setOf("1-9")
            }
            restored.sync(visible) {
                assertTrue(it.isEmpty())
                visible
            }
            assertEquals(visible,restored.keys)
        } finally { prefs.edit().clear().apply() }
    }

    @Test fun multiSelectionRequiresConfirmationAndCanBeCancelled() {
        val reader = JournalReader(context,-98543,LumoApi(),"fixture",memory())
        try {
            val entry = parseEntry(JSONObject(item)).entry
            compose.setContent { LumoTheme {
                PhotoWall(listOf(entry),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),false) {}
            } }
            compose.onNodeWithText("多选").performClick()
            compose.onNodeWithText("2/2").performClick()
            compose.onNodeWithText("1/2").performClick()
            compose.onNodeWithText("已选 2 / 20").assertExists()
            compose.onNodeWithText("批量分享").performClick()
            compose.onNodeWithText("分享 2 张照片").assertExists()
            compose.onNodeWithText("1600 像素",substring=true).assertExists()
            compose.onNodeWithText("高清静态图").performClick()
            compose.onNodeWithText("3200 像素",substring=true).assertExists()
            compose.onNodeWithText("原图 · 保留实况").performClick()
            compose.onNodeWithText("精确位置",substring=true).assertExists()
            compose.onNodeWithText("返回").performClick()
            compose.onNodeWithText("批量分享").performClick()
            compose.onNodeWithText("1600 像素",substring=true).assertExists()
            compose.onNodeWithText("返回").performClick()
            compose.onNodeWithText("批量保存").performClick()
            compose.onNodeWithText("保存 2 张原图？").assertExists()
            compose.onNodeWithText("返回").performClick()
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithText("多选").assertExists()
        } finally { reader.close() }
    }

    @Test fun migrateAlbumAndSyncCover() = runBlocking {
        val uid = -38044L
        val old = context.getSharedPreferences("$HOST-$uid-wall-albums",0)
        val prefs = context.getSharedPreferences("$HOST-$uid-album-sync",0)
        prefs.edit().clear().apply()
        old.edit().clear().putStringSet("海边",setOf("1-2","1-3")).apply()
        val store = WallAlbums(context,uid)
        store.manage("海边","旅行")
        store.cover("旅行","1-2")
        val next = WallAlbums(context,uid)
        assertEquals("1-2",next.covers["旅行"])
        val response = org.json.JSONArray("""[{"name":"旅行","key":"1-2","cover":true}]""")
        next.sync(setOf("1-2")) { changes ->
            assertEquals(3,changes.length())
            assertEquals("rename",changes.getJSONObject(1).getString("action"))
            assertEquals("cover",changes.getJSONObject(2).getString("action"))
            response
        }
        assertTrue(next.waiting)
        val restored = WallAlbums(context,uid)
        restored.sync(setOf("1-2","1-3")) { changes ->
            assertEquals("旅行",changes.getJSONObject(0).getString("name"))
            response.put(JSONObject("""{"name":"旅行","key":"1-3","cover":false}"""))
        }
        assertFalse(restored.waiting)
        assertEquals(setOf("1-2","1-3"),restored.groups["旅行"])
        val second = WallAlbums(context,uid-1)
        second.sync(setOf("1-2","1-3")) { response }
        assertEquals(restored.covers,second.covers)
        second.manage("旅行",null)
        second.sync(setOf("1-2")) { org.json.JSONArray() }
        assertTrue(WallAlbums(context,uid-1).groups.isEmpty())
        old.edit().clear().apply()
        prefs.edit().clear().apply()
    }

    @Test fun memoryPosterUsesStaticPixelsAndOptionalCaptions() = runBlocking {
        val entry = parseEntry(JSONObject(item)).entry
        val sample = Bitmap.createBitmap(120,80,Bitmap.Config.ARGB_8888)
        sample.eraseColor(android.graphics.Color.BLUE)
        val bytes = java.io.ByteArrayOutputStream().also { sample.compress(Bitmap.CompressFormat.PNG,100,it) }.toByteArray()
        sample.recycle()
        val leaf = MemoryLeaf(entry,entry.photos.first(),1)
        val card = renderMemory(context,listOf(leaf),false) { bytes }
        try {
            val image = BitmapFactory.decodeFile(card.file.path)
            assertEquals(960,image.width)
            assertEquals(android.graphics.Color.BLUE,image.getPixel(480,400))
            image.recycle()
            val undated = renderMemory(context,listOf(leaf),false,false) { bytes }
            val saved = java.io.File.createTempFile("memory-saved",".png",context.cacheDir)
            try {
                assertEquals(card.height-74,undated.height)
                OriginalFile(undated.file,"image/png").write(context,android.net.Uri.fromFile(saved))
                assertArrayEquals(undated.file.readBytes(),saved.readBytes())
            } finally { saved.delete(); undated.file.delete() }
            val poster = renderMemory(context,List(6) { leaf },true) { bytes }
            try {
                assertEquals(card.height+5*598+6*156,poster.height)
                assertEquals(android.content.Intent.ACTION_CHOOSER,posterShare(context,listOf(poster),"分享回忆").action)
            } finally { poster.file.delete() }
        } finally { card.file.delete() }
        Unit
    }

    @Test fun annualBookIncludesTextAndKeepsPage() {
        val reader = JournalReader(context,-42048L,LumoApi(),"fixture",memory())
        val entries = listOf(item,text).map { parseEntry(JSONObject(it)).entry }
        reader.favorites.setSaved(entries.first().photos.map { it.albumKey }.toSet(),false)
        val state = MemoryState().apply { year = 2026; show(2) }
        val both = entries + entries.last().copy(story = entries.last().story.copy(id=3,
            happenedAt=entries.first().story.happenedAt,offset=480))
        assertEquals(3L,memoryLeaves(both,Book(2026),mapOf(3L to Marks(starred=true)),emptySet()).last().entry.story.id)
        assertEquals(2,memoryLeaves(entries,Book(2026,12,true),emptyMap(),emptySet()).size)
        try {
            compose.setContent { LumoTheme { MemoryPage(state,entries,reader,0,true) {} } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            tap("年度回忆")
            tap("分享回忆")
            compose.onNodeWithText("回忆卡片").assertExists()
            compose.waitUntil(12000) { compose.onAllNodesWithText("选择接收方").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("保存图片").assertExists()
            tap("选页")
            tap("第 1 页")
            tap("第 2 页")
            tap("第 1 页")
            compose.onNode(hasText("第 2 页") and hasText("已选 1")).assertExists()
            tap("应用顺序")
            compose.onNodeWithText("回忆长图").assertExists()
            tap("−")
            compose.onNodeWithText("回忆卡片").assertExists()
            tap("返回")
            compose.onNodeWithText("风小了，走路回家。").assertExists()
            compose.onNodeWithText("风小了，走路回家。").performTouchInput { swipeLeft() }
            compose.waitForIdle()
            compose.onNodeWithText("2 / 2").assertExists()
            tap("月度回顾")
            compose.onNodeWithText("2026 年 12 月").assertExists()
            tap("照片故事")
            compose.onNodeWithText("1 / 2").assertExists()
            tap("自动轮播")
            compose.onNodeWithText("暂停轮播").assertExists()
            compose.waitUntil(12000) { compose.onAllNodesWithText("2 / 2").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithText("自动轮播").assertExists()
            tap("照片目录")
            compose.onNodeWithContentDescription("跳到第 2 张").performClick()
            compose.onNodeWithText("2 / 2").assertExists()
            compose.onNodeWithContentDescription("放大回忆照片").performClick()
            compose.onNode(isDialog()).performTouchInput { swipeRight() }
            compose.waitForIdle()
            tap("收藏")
            tap("关闭")
            compose.onNodeWithText("1 / 2").assertExists()
            tap("只看收藏")
            compose.onNodeWithText("1 / 1").assertExists()
            compose.onNodeWithContentDescription("放大回忆照片").performClick()
            tap("已收藏")
            tap("关闭")
            compose.onNodeWithText("还没有收藏照片",substring=true).assertExists()
            tap("只看收藏")
            tap("‹ 返回")
            tap("‹ 返回")
            compose.onNodeWithText("2 / 2").assertExists()
        } finally { reader.close() }
    }

    @Test fun exploreFogAndFocusProvince() {
        val reader = JournalReader(context,-41048L,LumoApi(),"fixture",memory())
        val original = parseEntry(JSONObject(item)).entry
        val pin = requireNotNull(original.copy(story=original.story.copy(place="浙江省杭州市西湖区",lat=30.0,lng=120.0)).pin())
        val camera = MapCamera()
        try {
            compose.setContent { LumoTheme {
                androidx.compose.foundation.layout.Column {
                    TripMap(listOf(pin),listOf(pin),FootprintPeriod(),camera,reader,0,true,{}) {}
                }
            } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            tap("迷雾")
            tap("探索足迹 ›")
            compose.onNodeWithText("浙江").performScrollTo().performClick()
            compose.onNodeWithText("浙江省 · 1 条 ›").assertExists()
            tap("退出筛选")
            tap("关闭迷雾")
            compose.onNodeWithText("探索足迹 ›").assertDoesNotExist()
        } finally { reader.close() }
    }

    @Test fun travelPreviewSplitAndSave() {
        val uid=-59001L
        val prefs=context.getSharedPreferences("$HOST-$uid-album-sync",0)
        prefs.edit().clear().apply()
        val reader=JournalReader(context,uid,LumoApi(),"fixture",memory())
        val original=parseEntry(JSONObject(item)).entry
        val a=original.copy(story=original.story.copy(lat=30.0,lng=120.0))
        val b=original.copy(story=original.story.copy(id=2,lat=30.2,lng=120.1,happenedAt="2026-12-02T06:00:00"),
            photos=listOf(Photo(123,2,0,10,10)))
        val state=MemoryState().apply { show(5) }
        try {
            compose.setContent { LumoTheme { MemoryPage(state,listOf(a,b),reader,0,true) {} } }
            fun tap(label:String)=compose.onNodeWithText(label).performClick()
            tap("预览行程 ›")
            tap("路线")
            tap("返回预览")
            tap("播放照片故事")
            compose.onNodeWithText("1 / 3").assertExists()
            tap("‹ 返回")
            compose.onNodeWithText("从这里拆分").performScrollTo().performClick()
            tap("保存成册")
            compose.onNodeWithText("保存 2 本相册").assertExists()
            compose.runOnIdle { assertTrue(reader.albums.groups.isEmpty()) }
            tap("确认成册")
            compose.runOnIdle {
                val restored=WallAlbums(context,uid)
                assertEquals(2,restored.groups.size)
                assertTrue(restored.waiting)
                assertEquals(listOf(a,b).travelKeys(),restored.groups.values.flatten().toSet())
                assertFalse(restored.createTrips(listOf(restored.groups.keys.first() to setOf("2-123"))))
            }
        } finally { reader.close(); prefs.edit().clear().apply() }
    }

    @Test fun mapReplayControlsAndReturn() {
        val reader=JournalReader(context,-60123L,LumoApi(),"fixture",memory())
        val entry=parseEntry(JSONObject(item)).entry
        val pins=(1..4).map { i -> requireNotNull(entry.copy(story=entry.story.copy(
            id=i.toLong(),place="站点$i",lat=30.0+i*0.2,lng=120.0)).pin()) }.reversed()
        val camera=MapCamera()
        try {
            compose.setContent { LumoTheme {
                androidx.compose.foundation.layout.Column {
                    TripMap(pins,pins,FootprintPeriod(),camera,reader,0,true,{}) {}
                }
            } }
            fun tap(label:String)=compose.onNodeWithText(label).performClick()
            val start=compose.runOnIdle { camera.frame() }
            tap("回放")
            tap("暂停")
            tap("1×")
            compose.onNodeWithText("2×").assertExists()
            compose.onNodeWithContentDescription("回放进度").performSemanticsAction(
                androidx.compose.ui.semantics.SemanticsActions.SetProgress) { it(2f) }
            compose.onNodeWithText("站点3").assertExists()
            tap("下一站")
            compose.onNodeWithText("站点4").assertExists()
            tap("重播")
            tap("＋")
            compose.onNodeWithText("播放").assertExists()
            tap("退出回放")
            compose.onNodeWithText("回放").assertExists()
            compose.runOnIdle { assertEquals(start,camera.frame()) }
        } finally { reader.close() }
    }

    @Test fun studioMovie() {
        val target=java.io.File.createTempFile("test-movie",".mp4",context.cacheDir)
        val live=java.io.File.createTempFile("test-live",".mp4",context.cacheDir)
        val bitmap=Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        val bytes=ByteArrayOutputStream().also {bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray()
        bitmap.recycle()
        val music=java.io.File.createTempFile("test-audio",".mp4",context.cacheDir)
        InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { input ->
            music.outputStream().use { input.copyTo(it) }
        }
        val scene=Scene(Photo(1,1,0,160,120),"留光")
        try {
            kotlinx.coroutines.runBlocking {
                makeFilm(context,live,listOf(scene),null,{null},{bytes},{})
                makeFilm(context,target,listOf(scene,scene.copy(photo=scene.photo.copy(id=2))),android.net.Uri.fromFile(music),
                    {if(it.id==1L) live else null},{bytes},{})
            }
            val frames=android.media.MediaMetadataRetriever()
            try {
                frames.setDataSource(target.path)
                assertEquals("yes",frames.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                val duration=frames.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                assertTrue(duration in 5800L..6200L)
                for(time in listOf(500000L,4500000L)) {
                    val frame=frames.getFrameAtTime(time,android.media.MediaMetadataRetriever.OPTION_CLOSEST)!!
                    assertTrue(android.graphics.Color.red(frame.getPixel(320,240))>180)
                    frame.recycle()
                }
            } finally { frames.release() }
        } finally {target.delete();live.delete();music.delete()}
    }

    @Test fun studioVoice() {
        val shelf=VoiceShelf(context,-6501)
        val note=Voice(text="测试",sound=ByteArray(32000) {it.toByte()})
        var restored:Voice?=null
        try {
            shelf.save(note)
            val pass="fixture-pass-65"
            val data=shelf.backup(shelf.load(note.id),pass)
            assertTrue(runCatching { VoiceShelf(context,-6502).restore(data,pass) }.isFailure)
            shelf.save(note.copy(sound=byteArrayOf()))
            assertTrue(shelf.load(note.id).sound.isEmpty())
            shelf.delete(note.id)
            assertFalse(note.id in shelf.list())
            val copy=shelf.restore(data,pass)
            restored=copy
            assertArrayEquals(note.sound,copy.sound)
            assertEquals(note.text,copy.text)
        } finally {shelf.delete(note.id);restored?.let {shelf.delete(it.id)}}
    }

    @Test fun studioLabels() {
        val bitmap=Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888)
        val labeler=com.google.mlkit.vision.label.ImageLabeling.getClient(com.google.mlkit.vision.label.defaults.ImageLabelerOptions.DEFAULT_OPTIONS)
        try {
            val image=com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0)
            com.google.android.gms.tasks.Tasks.await(labeler.process(image),30,java.util.concurrent.TimeUnit.SECONDS)
        } finally {labeler.close();bitmap.recycle()}
    }

    @Test fun studioScreens() {
        val reader=JournalReader(context,-6503L,LumoApi(),"fixture",memory())
        val entries=listOf(parseEntry(JSONObject(item)).entry)
        val page=androidx.compose.runtime.mutableIntStateOf(0)
        try {
            compose.setContent {
                when(page.intValue) {
                    0 -> Cinema(entries,reader,0,true)
                    1 -> Subjects(entries,reader,0)
                    else -> VoicePage(reader.userId)
                }
            }
            compose.onNodeWithText("按时间选取前 30 张").performClick()
            compose.onNodeWithText("生成预览").assertIsEnabled()
            compose.runOnIdle {page.intValue=1}
            compose.onAllNodesWithText("纠正")[0].performClick()
            compose.onAllNodesWithText("猫").onLast().performClick()
            compose.onNodeWithText("清空标签").performClick()
            compose.onNodeWithText("清空").performClick()
            compose.runOnIdle {page.intValue=2}
            compose.onNodeWithText("开始录音").assertExists()
        } finally {reader.close()}
    }

    @Test fun annualPages() {
        val reader=JournalReader(context,-64047L,LumoApi(),"fixture",memory())
        val row=parseEntry(JSONObject(item)).entry.copy(photos=emptyList())
        val review=YearReview(listOf(row),row.localTime.year)
        try {
            compose.setContent { AnnualReport(review,reader,0) {} }
            fun tap(label:String) = compose.onNodeWithText(label).performClick()
            tap("下一页")
            compose.onNodeWithText("2 / 3").assertExists()
            tap("下一页")
            tap("预览分享长图")
            compose.onNodeWithText("选择接收方").assertExists()
            tap("取消")
            tap("再看一次")
            compose.onNodeWithText("1 / 3").assertExists()
        } finally { reader.close() }
    }

    @Test fun letterCloudMerge() {
        val user=-63047L
        val store=TokenStore(context,"letters-$user")
        val key=TokenStore(context,"letter-sync-$user")
        val today=java.time.LocalDate.now()
        val a=Letter(today,today.plusDays(1),"本机",emptyList())
        val b=a.copy(body="另一台",id=java.util.UUID.randomUUID().toString())
        val pass="test-letters-63000"
        var remote=""
        var rev=""
        var writes=0
        fun device()=LetterSync(context,user,{ known ->
            JSONObject().put("revision",rev).apply { if (known!=rev) put("archive",remote) }
        },{ body ->
            writes++
            if (writes==1) {
                remote=java.util.Base64.getEncoder().encodeToString(LetterBox(context,user).pack(listOf(b),pass))
                rev="first"
                throw ApiFailure(409)
            }
            check(body.getString("revision")==rev)
            remote=body.getString("archive")
            rev="rev$writes"
            rev
        })
        try {
            store.clear()
            key.clear()
            val local=device()
            local.box.update(listOf(a))
            kotlinx.coroutines.runBlocking {
                assertTrue(local.sync(pass))
                assertEquals(setOf(a,b),local.box.load().toSet())
                assertTrue(local.sync())
                assertEquals(2,writes)
                local.disconnect()
                store.clear()
                val second=device()
                assertFalse(second.sync(pass+"x"))
                assertTrue(second.box.load().isEmpty())
                assertEquals(2,writes)
                assertTrue(second.sync(pass))
                assertEquals(setOf(a,b),second.box.load().toSet())
                assertEquals(2,writes)
            }
        } finally { store.clear(); key.clear() }
    }

    @Test fun letterTransfer() {
        val owner=-62047L
        val box=LetterBox(context,owner)
        val store=TokenStore(context,"letters-$owner")
        val today=java.time.LocalDate.now()
        val letter=Letter(today,today.plusDays(1),"给未来的我",listOf("1-2"))
        val reader=JournalReader(context,owner,LumoApi(),"fixture",memory())
        try {
            store.clear()
            box.update(listOf(letter))
            val pass="instrument-letters"
            val file=box.export(pass)
            store.clear()
            assertTrue(runCatching { LetterBox(context,owner-1).restore(file,pass) }.isFailure)
            assertEquals(listOf(letter),box.restore(file,pass))
            compose.setContent { Letters(reader,emptyList(),0) }
            compose.waitUntil(10000) { compose.onAllNodesWithText("还有 1 天").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(letter.body).assertDoesNotExist()
            compose.onNodeWithText("拆信").assertDoesNotExist()
        } finally { reader.close(); store.clear() }
    }

    @Test fun compareVisits() {
        val reader=JournalReader(context,-61047L,LumoApi(),"fixture",memory())
        val e=parseEntry(JSONObject(item)).entry
        fun visit(id: Long, day: String)=requireNotNull(e.copy(story=e.story.copy(id=id,place="湖边",
            lat=30.0,lng=120.0,happenedAt="${day}T08:00:00+08:00"),photos=listOf(Photo(id,id,0,100,100))).pin())
        val all=listOf(visit(1,"2024-05-01"),visit(2,"2025-05-01"),visit(3,"2026-05-01"))
        try {
            compose.setContent { ComparePlace(all.last(),all,reader,0,true) }
            compose.onNodeWithText("过去与现在").performClick()
            compose.onNodeWithText("过去 · 2024-05-01 · 湖边").assertExists()
            compose.onNodeWithContentDescription("过去 2025-05-01").performClick()
            compose.onNodeWithText("过去 · 2025-05-01 · 湖边").assertExists()
            compose.onNodeWithContentDescription("现在 2025-05-01").assertDoesNotExist()
            compose.onNodeWithContentDescription("左右对比").assertExists()
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("过去与现在").assertExists()
        } finally { reader.close() }
    }

    @Test fun dailyTripAndPlaceDrillDown() {
        val reader = JournalReader(context,-41047L,LumoApi(),"fixture",memory())
        val original = parseEntry(JSONObject(item)).entry
        val first = original.copy(story=original.story.copy(place="湖边",lat=30.0,lng=120.0))
        val later = first.copy(story=first.story.copy(id=2,place="山顶",lat=30.2,lng=120.3,
            happenedAt="2026-12-01T07:00:00+06:00",offset=360),photos=listOf(Photo(28,2,0,100,100)))
        assertNull(first.copy(photos=emptyList()).pin())
        val pins = listOf(later,first).mapNotNull { it.pin() }
        val date = java.time.LocalDate.of(2026,12,1)
        assertEquals(listOf(date),tripDays(pins).keys.toList())
        assertEquals(listOf(1L,2L),tripPins(pins,TripFilter(day=date)).map { it.entry.story.id })
        val camera = MapCamera()
        try {
            compose.setContent { LumoTheme {
                androidx.compose.foundation.layout.Column {
                    TripMap(pins,pins,FootprintPeriod(),camera,reader,0,true,{}) {}
                }
            } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            tap("轨迹")
            tap("2026-12-01")
            compose.onNodeWithText("起").assertExists()
            compose.onNodeWithText("终").assertExists()
            tap("2026-12-01 · 2 条 ›")
            compose.onNodeWithText("当天行程").assertExists()
            tap("关闭")
            tap("退出筛选")
            compose.onNodeWithText("省级地区",substring=true).performClick()
            tap("湖边")
            compose.onNodeWithText("湖边 · 1 条 ›").assertExists()
            compose.onNodeWithContentDescription("山顶").assertDoesNotExist()
            tap("退出筛选")
            compose.onNodeWithText("轨迹").assertExists()
        } finally { reader.close() }
    }

    @Test fun wallBadgePlaysInPlaceThenRestoresPhoto() {
        val reader = JournalReader(context,-39045L,LumoApi(),"fixture",memory())
        val entry = parseEntry(JSONObject(item)).entry
        val photo = entry.photos.first()
        val clip = java.io.File.createTempFile("wall-test",".mp4",context.cacheDir)
        try {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
                .open("motion-fixture.mp4").use { input -> clip.outputStream().use { input.copyTo(it) } }
            reader.motion.store(photo,clip)
            compose.setContent { LumoTheme {
                PhotoWall(listOf(entry),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),true) {
                    error("Opened a record during inline playback")
                }
            } }
            val badge = hasText("实况") and !isSelectable()
            compose.waitUntil(10000) { compose.onAllNodes(badge).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(badge).performClick()
            compose.waitUntil(15000) { reader.motion.inline?.ready == true }
            compose.onNodeWithText("关闭").assertDoesNotExist()
            compose.waitUntil(15000) { reader.motion.inline == null }
            compose.onNode(badge).assertExists()
            val tile = compose.onNodeWithText("1/2")
            tile.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(800)
            compose.waitUntil(15000) { reader.motion.inline?.ready == true }
            compose.onNodeWithText("松开停止").assertExists()
            tile.performTouchInput { up() }
            compose.waitUntil(5000) { reader.motion.inline == null }
            compose.onNodeWithText("关闭").assertDoesNotExist()
            tile.performTouchInput { swipeUp() }
            compose.runOnIdle { assertNull(reader.motion.inline) }
            compose.onNodeWithText("多选").performClick()
            tile.performTouchInput { longClick() }
            compose.runOnIdle { assertNull(reader.motion.inline) }
            compose.onNodeWithText("取消").performClick()
            tile.performClick()
            compose.onNodeWithText("关闭").assertExists()
        } finally { reader.motion.clear(); reader.close(); clip.delete() }
    }

    @Test fun wallFoldSelectAndReset() {
        val uid=-67007L
        val prefs=context.getSharedPreferences("wall-layout-$uid",0)
        prefs.edit().clear().apply()
        val reader=JournalReader(context,uid,LumoApi(),"fixture",memory())
        val entry=parseEntry(JSONObject(item)).entry
        try {
            compose.setContent { LumoTheme {
                PhotoWall(listOf(entry),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),true) {}
            } }
            fun tap(label:String)=compose.onNodeWithText(label).performClick()
            compose.onNodeWithText("1日").assertExists()
            preview("wall67")
            tap("全部收起")
            compose.onNodeWithText("1/2").assertDoesNotExist()
            compose.onNodeWithText("全部展开").performClick()
            tap("紧凑排列")
            assertTrue(prefs.getBoolean("compact",false))
            tap("多选")
            tap("2/2")
            tap("选同条")
            compose.onNodeWithText("已选 2 / 20").assertExists()
            tap("取消")
            tap("收藏夹")
            tap("清除筛选")
            compose.onNodeWithText("1/2").assertExists()
        } finally { prefs.edit().clear().apply();reader.close() }
    }

    @Test fun offlineAlbumAndBatchStars() {
        val uid = -37043L
        val reader = JournalReader(context,uid,LumoApi(),"fixture",memory())
        val entry = parseEntry(JSONObject(item)).entry
        val keys = entry.photos.mapTo(mutableSetOf()) { it.albumKey }
        reader.albums.update("海边",keys,false)
        reader.favorites.setSaved(keys,false)
        try {
            compose.setContent { LumoTheme {
                PhotoWall(listOf(entry),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),true) {}
            } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            tap("多选"); tap("1/2"); tap("2/2"); tap("批量收藏")
            tap("收藏夹")
            assertTrue(PhotoFavorites(context,uid).keys.containsAll(keys))
            tap("多选"); tap("2/2"); tap("加入相册")
            compose.onNode(hasSetTextAction()).performTextInput("海边")
            tap("加入")
            tap("相册"); tap("海边")
            compose.onNodeWithText("海边  ·  1 张  ×").assertExists()
            tap("管理相册")
            tap("删除相册")
            tap("返回")
            tap("取消")
            val groups = WallAlbums(context,uid).groups
            assertEquals(setOf(entry.photos.last().albumKey),groups["海边"])
            assertTrue(WallAlbums(context,uid-1).groups.isEmpty())
            val albums = wallAlbums(listOf(entry),groups,mapOf(entry.story.id to Marks(tags=listOf("海边"))))
            assertEquals(keys,albums[WallAlbum("海边",true)])
            assertTrue(wallAlbums(emptyList(),groups,emptyMap()).isEmpty())
            tap("多选"); tap("○"); tap("移出相册")
            compose.onNodeWithText("2/2").assertExists()
            assertTrue(WallAlbums(context,uid).groups.isEmpty())
            tap("多选"); tap("1/2"); tap("2/2"); tap("取消收藏")
            compose.runOnIdle { assertFalse(reader.favorites.keys.any { it in keys }) }
        } finally { reader.close() }
    }

    @Test fun favoriteAndLiveFiltersKeepOriginalRecordAndAccount() {
        val uid = -987321L
        val reader = JournalReader(context,uid,LumoApi(),"fixture",memory())
        val entry = parseEntry(JSONObject(item)).entry
        val photo = entry.photos.last()
        try {
            if (reader.favorites.contains(photo)) reader.favorites.toggle(photo)
            reader.motion.mark(photo.storyId,photo.id)
            compose.setContent { LumoTheme {
                PhotoWall(listOf(entry),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),true) {}
            } }
            compose.onNodeWithText("2/2").performClick()
            compose.onNodeWithText("收藏").performClick()
            compose.onNodeWithText("已收藏").assertExists()
            assertTrue(PhotoFavorites(context,uid).contains(photo))
            assertFalse(PhotoFavorites(context,uid-1).contains(photo))
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("收藏夹").performClick()
            compose.onAllNodesWithText("实况")[0].performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithText("★").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("全部收起").performClick()
            compose.onNodeWithText("跳转年月").performClick()
            compose.onNodeWithText("12 月").performClick()
            compose.onNodeWithText("★").performClick()
            compose.onNodeWithText("1 / 1").assertExists()
            compose.onNodeWithText("照片信息").performClick()
            compose.onNodeWithText("本条记录第 2 张，共 2 张").assertExists()
            compose.onNodeWithText("完成").performClick()
            compose.onNodeWithText("已收藏").performClick()
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("收藏中还没有已识别的实况照片").assertExists()
        } finally {
            if (reader.favorites.contains(photo)) reader.favorites.toggle(photo)
            reader.close()
        }
    }

    @Test fun migrateStoryRetryConflictAndClear() = runBlocking {
        val uid=-5806L
        val entry=parseEntry(JSONObject(item)).entry
        val photo=entry.photos.first()
        val key=storyKey(photo,java.util.UUID.randomUUID().toString().toByteArray())
        val file=java.io.File(context.noBackupFilesDir,"$HOST-$uid-photo-stories/$key.json")
        file.parentFile!!.mkdirs()
        val legacy=PhotoStory(StoryLine("旧版本"))
        file.writeText(legacy.encode())
        val store=PhotoStories(context,uid)
        store.enable(false)
        var version=""
        var server=PhotoStory()
        var writes=0
        suspend fun runSync(visible: List<Entry> = listOf(entry)) {
            store.sync(visible,{ if (version.isEmpty()) emptyMap() else mapOf(photo.albumKey to version) },
                { JSONObject().put("key",key).put("revision",version).put("story",JSONObject(server.encode())) },
                { _, body ->
                    assertEquals(version,body.getString("revision"))
                    server=PhotoStory.read(body.getJSONObject("story").toString())
                    writes++
                    version="v$writes"
                    version
                })
        }
        try {
            runSync()
            assertEquals(0,writes)
            store.enable(true)
            runSync(emptyList())
            assertEquals(0,writes)
            runSync()
            assertEquals(legacy,server)
            val changed=legacy.replace(null,"离线",false)
            store.save(key,legacy,changed)
            server=legacy.replace(null,"另一台手机",false)
            version="remote"
            runSync()
            assertEquals(1,writes)
            val conflict=store.conflicts.getValue(key)
            val merged=combineStories(changed,conflict.story)
            store.resolve(key,changed,conflict,merged)
            runSync()
            assertEquals(merged,server)
            assertEquals(2,server.notes.size)
            file.delete()
            runSync()
            assertEquals(merged,store.load(key))
            store.save(key,merged,PhotoStory())
            runSync()
            assertTrue(server.empty)
            runSync()
            assertEquals(3,writes)
        } finally { store.enable(false); file.delete() }
        Unit
    }

    @Test fun writePhotoStoryOfflineAndReopen() {
        val db=memory()
        val uid=-5707L
        val photo=Photo(175,18,0,100,100)
        val bytes=java.util.UUID.randomUUID().toString().toByteArray()
        val key=storyKey(photo,bytes)
        db.journal().put(Thumbnail(photo.id,bytes))
        val reader=JournalReader(context,uid,LumoApi(),"fixture",db)
        try {
            compose.setContent { LumoTheme { PhotoStoryButton(reader,photo) } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            fun waitText(label: String) {
                compose.waitUntil(8000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
            }
            tap("故事")
            waitText("写描述")
            tap("写描述")
            compose.onNode(hasSetTextAction()).performTextInput("海风")
            tap("保存文字")
            waitText("海风")
            tap("添补记")
            compose.onNode(hasSetTextAction()).performTextInput("又来这里")
            tap("保存文字")
            waitText("又来这里")
            tap("完成")
            tap("故事")
            waitText("海风")
            compose.onNodeWithText("又来这里").assertExists()
            runBlocking {
                val story=PhotoStories(context,uid).load(key)
                assertEquals("海风",story.caption?.text)
                assertEquals("又来这里",story.notes.single().text)
                assertTrue(PhotoStories(context,uid-1).load(key).empty)
                reader.stories.save(key,story,PhotoStory())
                assertTrue(reader.stories.load(key).empty)
            }
        } finally { reader.close() }
    }

    @Test fun wallStartsOnTappedPhotoAndCrossesRecordsOffline() {
        val reader = JournalReader(context,-9823,LumoApi(),"fixture",memory())
        val first = parseEntry(JSONObject(item)).entry
        val second = Entry(parseEntry(JSONObject(text)).entry.story,listOf(Photo(10,2,0,640,480)))
        var opened: Long? = null
        try {
            compose.setContent { LumoTheme {
                PhotoWall(listOf(first,second),reader,0,androidx.compose.foundation.lazy.grid.rememberLazyGridState(),true) {
                    opened = it.story.id
                }
            } }
            compose.onNodeWithText("2/2").performClick()
            compose.onNodeWithText("2 / 3").assertExists()
            compose.onNode(isDialog()).performTouchInput { swipeLeft() }
            compose.waitForIdle()
            compose.onNodeWithText("3 / 3").assertExists()
            compose.onNodeWithText("照片信息").performClick()
            compose.onNodeWithText("尺寸  640 × 480 像素").assertExists()
            compose.onNodeWithText("完成").performClick()
            compose.onNodeWithText("2026-11-25 · 查看记录").performClick()
            compose.runOnIdle { assertEquals(2L,opened) }
        } finally { reader.close() }
    }

    @Test fun scanChecksOnlyCandidatesAndResumesAfterFailure() = runBlocking {
        val owner = -9875L
        val prefs = context.getSharedPreferences("$HOST-$owner-motion",0)
        prefs.edit().clear().apply()
        val clip = InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { it.readBytes() }
        val jpg = ByteArrayOutputStream().use { stream ->
            Bitmap.createBitmap(16,16,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,85,stream)
            stream.toByteArray()
        }
        val calls = CopyOnWriteArrayList<String>()
        var unmetered = true
        var fail = true
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val reply = Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("OK")
            if (req.url.encodedPath == "/api/entries") {
                reply.code(200).body("""{"items":[$item],"total":1}""".toResponseBody()).build()
            } else {
                check(req.header("Authorization") == null)
                val id = req.url.pathSegments[2]
                val data = if (id == "8") jpg + clip else jpg
                if (req.header("Range") == "bytes=-2") {
                    calls.add("probe$id")
                    if (id == "8" && fail) throw java.io.IOException("offline")
                    val n = data.size
                    reply.code(206).header("Content-Range","bytes ${n-2}-${n-1}/$n")
                        .body(data.copyOfRange(n-2,n).toResponseBody("image/jpeg".toMediaType())).build()
                } else {
                    calls.add("full$id")
                    reply.code(200).body(data.toResponseBody("image/jpeg".toMediaType())).build()
                }
            }
        }.build()
        val reader = JournalReader(context,owner,LumoApi(transport=client),"fixture",memory()) { unmetered }
        try {
            val photos = reader.refresh().single().photos
            val url = Links("","","/api/media/8/file?v=original")
            assertNull(reader.inspectMotion(photos.first(),url))
            reader.motion.auto = true
            unmetered = false
            assertNull(reader.inspectMotion(photos.first(),url))
            assertTrue(calls.isEmpty())
            unmetered = true
            var result: ScanProgress? = null
            reader.scanMotion { result = it }
            assertEquals(1,result?.failed)
            assertNull(reader.motion.checked(photos.first()))
            fail = false
            reader.scanMotion { result = it }
            assertEquals(ScanProgress(1,1,1,0),result)
            assertEquals(true,reader.motion.checked(photos.first()))
            assertEquals(false,reader.motion.checked(photos.last()))
            assertEquals(1,calls.count { it == "probe9" })
            assertEquals(listOf("full8"),calls.filter { it.startsWith("full") })
            reader.scanMotion { result = it }
            assertEquals(0,result?.total)
        } finally { reader.close(); prefs.edit().clear().apply() }
    }

    @Test fun deltaUsesCachedEntryThenDropsHiddenAndProtectsLocalEdits() = runBlocking {
        val uid = -24001L
        val stamp = "a".repeat(64)
        val original = JSONObject(text).put("sync_stamp",stamp)
        var calls = 0
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val json = if (calls++ == 0) {
                check(req.method == "GET")
                """{"items":[$original],"total":1}"""
            } else {
                check(req.url.encodedPath == "/api/entries/changes")
                val body = okio.Buffer()
                req.body!!.writeTo(body)
                check(JSONObject(body.readUtf8()).getString("2") == stamp)
                if (calls == 2) """{"full":false,"keep":[2],"items":[],"total":1}"""
                else """{"full":false,"keep":[],"items":[],"total":0}"""
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,uid,LumoApi(transport=client),"fixture",memory())
        try {
            val entry = reader.refresh().single()
            val edit = LocalEdit(entry.localStamp(),"离线改过","湖边",entry.localTime,null)
            reader.edits.save(2,edit)
            assertEquals(edit,LocalEdits(context,uid).read(2))
            assertNull(LocalEdits(context,uid-1).read(2))
            assertNotEquals(edit.base,entry.copy(story=entry.story.copy(content="线上修改")).localStamp())
            assertEquals(entry,reader.refresh().single())
            assertTrue(reader.refresh().isEmpty())
            assertTrue(reader.local().isEmpty())
            assertEquals(3,calls)
        } finally { reader.edits.save(2,null); reader.close() }
    }

    @Test fun motionCacheIsolationBudgetAndCleanup() {
        val first = MotionLibrary(context,-620,5L)
        val other = MotionLibrary(context,-621,5L)
        val file = java.io.File.createTempFile("clip-test", ".bin",context.cacheDir)
        val one = Photo(91,3,0,10,10)
        val two = one.copy(id=92)
        try {
            first.clear()
            other.clear()
            file.writeBytes(byteArrayOf(1,2,3,4))
            first.store(one,file)
            assertFalse(other.cached(one))
            assertTrue(first.cached(one))
            first.store(two,file)
            assertEquals(1, first.clips().size)
            other.store(one,file)
            first.prune(emptySet())
            assertTrue(first.clips().isEmpty())
            assertTrue(other.copyCached(one,file))
            assertArrayEquals(byteArrayOf(1,2,3,4),file.readBytes())
        } finally { first.clear(); other.clear(); file.delete() }
    }

    @Test fun interruptedSyncRetainsEntriesAndPhotosUntilRecovery() = runBlocking {
        var stage = 0
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val body = when {
                req.url.encodedPath.contains("/media/") -> byteArrayOf(1,2).toResponseBody("image/jpeg".toMediaType())
                req.url.queryParameter("cursor") != null -> throw java.io.IOException("offline")
                stage == 0 -> """{"items":[$item],"total":1}""".toResponseBody()
                stage == 1 -> """{"items":[$text],"total":2,"next_cursor":"next"}""".toResponseBody()
                else -> """{"items":[$text],"total":1}""".toResponseBody()
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val db = memory()
        val reader = JournalReader(context,-219,LumoApi(transport=client),"fixture",db)
        try {
            reader.refresh()
            assertNotNull(reader.thumbnail(8))
            val last = reader.motion.lastSync()
            assertNotNull(last)
            stage = 1
            assertTrue(runCatching { reader.refresh() }.exceptionOrNull() is java.io.IOException)
            assertEquals(last, reader.motion.lastSync())
            assertEquals(1L, reader.local().single().story.id)
            assertArrayEquals(byteArrayOf(1,2), db.journal().thumbnail(8))
            stage = 2
            reader.refresh()
            assertEquals(2L, reader.local().single().story.id)
        } finally {
            reader.close()
        }
    }

    @Test fun unlockButtonRequestsVerification() {
        var requests = 0
        compose.setContent { PrivacyGate { requests++ } }
        compose.onNodeWithText("留光已锁定").assertIsDisplayed()
        compose.onNodeWithText("验证并解锁").assertHasClickAction().performClick()
        compose.runOnIdle { assertEquals(1, requests) }
        preview("privacy")
    }

    private fun preview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("preview") != "yes") return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        context.cacheDir.resolve("$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private fun openFixtureYear(month:String) {
        compose.waitUntil(8000) { compose.onAllNodesWithText("2026 年").fetchSemanticsNodes().isNotEmpty() }
        if(java.time.LocalDate.now().year!=2026) {
            compose.onNodeWithText(month).assertDoesNotExist()
            compose.onNodeWithText("2026 年").performClick()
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
        val attached = androidx.compose.runtime.mutableStateOf(true)
        try {
            db.journal().replace(listOf(parseEntry(JSONObject(text)).entry))
            runBlocking {
                queue.enqueue(Draft(text = "早餐摊开门了，买了两个热包子。"), context.cacheDir)
                queue.enqueue(Draft(text = "路过公园，银杏叶落了一地。"), context.cacheDir)
            }
            val home = Screen.Home(Member(-95, "测试"), null, null, offline = true)
            compose.setContent { if (attached.value) LumoTheme { JournalPage(home, reader, {}, outbox = queue) {} } }
            openFixtureYear("11 月")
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
            compose.waitUntil(5000) { compose.onAllNodesWithText("立即重试").fetchSemanticsNodes().size == 1 }
            assertTrue(calls.isEmpty())
        } finally {
            compose.runOnIdle { attached.value = false }
            compose.waitForIdle()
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

    @Test fun largeSnapshotOnlyWritesDifferencesAndRollsBackConflicts() {
        val db = memory()
        try {
            val dao = db.journal()
            val base = parseEntry(JSONObject(text)).entry
            val rows = List(3000) { i ->
                val id = i + 1L
                Entry(base.story.copy(id = id), listOf(Photo(id,id,0,300,200)))
            }
            assertEquals(6000,dao.replace(rows))
            dao.put(Thumbnail(1,byteArrayOf(1)))
            dao.put(Thumbnail(3000,byteArrayOf(2)))
            assertEquals(0,dao.replace(rows))
            val changed = rows.toMutableList()
            changed[0] = rows.first().copy(story = rows.first().story.copy(content = "新文字"))
            assertEquals(1,dao.replace(changed))
            changed[0] = changed.first().copy(photos = listOf(Photo(2,1,0,300,200)))
            assertTrue(runCatching { dao.replace(changed) }.isFailure)
            assertEquals(3000,dao.photos().size)
            assertEquals(1L,dao.photos().single { it.storyId == 1L }.id)
            changed[0] = rows.first().copy(story = rows.first().story.copy(content = "新文字"))
            assertEquals(1800,dao.replace(changed.take(1200)))
            assertEquals(1200,dao.stories().size)
            assertEquals("新文字",dao.stories().single { it.id == 1L }.content)
            assertNotNull(dao.thumbnail(1))
            assertNull(dao.thumbnail(3000))
        } finally { db.close() }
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

    @Test fun browseAndEditWithoutChangingOtherFields() {
        val located = JSONObject(item).put("lat",30.2).put("lng",120.1)
        val plain = JSONObject(text).put("lat",31.0).put("lng",121.0)
        val entry = parseEntry(located).entry
        assertNull(parseEntry(plain).entry.pin())
        assertNull(parseEntry(JSONObject(item)).entry.pin())
        assertTrue(requireNotNull(entry.pin()).x > 300.1/360)
        val patch = entry.changes(entry.story.content, "湖边", entry.localTime.plusHours(1), null)
        assertEquals(480, patch.getInt("tz_offset_minutes"))
        assertFalse(patch.has("content"))
        assertEquals("", patch.getString("mood"))
        val bodies = CopyOnWriteArrayList<String>()
        val sample = ByteArrayOutputStream().apply {
            Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply { eraseColor(0xff357a6a.toInt()) }
                .compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val body = when (req.url.encodedPath) {
                "/api/entries" -> """{"items":[$located,$plain],"total":2}""".toResponseBody()
                "/api/entries/1" -> {
                    if (req.method == "PATCH") {
                        check(req.header("Authorization") == "Bearer fixture")
                        bodies.add(okio.Buffer().apply { req.body!!.writeTo(this) }.readUtf8())
                        located.put("content", "早安").put("edit_count",1)
                    }
                    located.toString().toResponseBody()
                }
                else -> {
                    check(req.header("Authorization") == null)
                    sample.toResponseBody("image/png".toMediaType())
                }
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val reader = JournalReader(context, 77, LumoApi(transport = client), "fixture", memory())
        try {
            compose.setContent { LumoTheme { JournalPage(Screen.Home(Member(77,"测试"),null,null),reader,{}) {} } }
            fun waitFor(label: String) = compose.waitUntil(10000) {
                compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
            }
            openFixtureYear("12 月")
            waitFor("早晨的第一缕光")
            compose.onNode(hasText("照片") and isSelectable()).performClick()
            compose.onNodeWithText("  2 张").assertExists()
            compose.onNodeWithText("2026 年 12 月").assertExists()
            compose.onNodeWithText("1 条 · 2 张").assertExists()
            compose.onNodeWithText("1/2").assertExists()
            compose.onNodeWithText("2/2").assertExists()
            preview("wall")
            compose.onNodeWithText("2026 年 12 月").performClick()
            compose.onNodeWithText("1/2").assertDoesNotExist()
            compose.onNodeWithText("全部展开").performClick()
            compose.onNodeWithText("紧凑排列").performClick()
            compose.onNodeWithText("放大缩略图").assertExists()
            compose.onAllNodesWithContentDescription("2026-12-01 的照片").assertCountEquals(2)
            compose.onNodeWithText("足迹").performClick()
            compose.onNodeWithText("  1 条").assertExists()
            compose.onNodeWithText("全部年月 ▾").performClick()
            compose.onNodeWithText("2026 年").performClick()
            compose.onNodeWithText("12 月").performClick()
            compose.onNodeWithText("2026 年 12 月 ▾").assertExists()
            compose.onNodeWithText("省级地区", substring = true).performClick()
            compose.onNodeWithText("足迹统计").assertIsDisplayed()
            compose.onNodeWithText("关闭").performClick()
            compose.onNodeWithText("＋").performClick()
            compose.onNodeWithText("查看全部").performClick()
            preview("footprints")
            compose.onNodeWithContentDescription("湖边").performClick()
            waitFor("编辑")
            compose.onNodeWithText("编辑").performClick()
            compose.onNodeWithText("保存修改").assertIsNotEnabled()
            compose.onNodeWithText("早晨的第一缕光").performTextReplacement("早安")
            compose.onNodeWithText("保存修改").performClick()
            waitFor("已编辑 1 次")
            assertEquals("""{"content":"早安"}""", bodies.single())
            assertEquals("早安", runBlocking { reader.local().first().story.content })
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("查看全部").assertExists()
        } finally { reader.close() }
    }

    @Test fun memoryCalendarAndFootprintHistoryOpenCorrectDay() {
        val reader = JournalReader(context,-98910,LumoApi(),"fixture",memory())
        val state = MemoryState()
        val day = java.time.LocalDate.of(2024,12,1)
        val photo = parseEntry(JSONObject(item)).entry
        val earlier = photo.copy(story=photo.story.copy(id=12,happenedAt="2023-11-30T23:42:00",lat=30.1,lng=120.2,place="旧桥"))
        val newer = photo.copy(story=photo.story.copy(id=13,happenedAt="2024-11-30T23:42:00"))
        state.visit(day)
        try {
            compose.setContent { LumoTheme {
                MemoryPage(state,listOf(newer,earlier),reader,0,true) {}
            } }
            compose.onNodeWithText("上一记录日").performScrollTo().performClick()
            compose.onNodeWithText("2023-12-01 · 1 条").assertExists()
            compose.onNodeWithText("下一记录日").performScrollTo().performClick()
            compose.onNodeWithText("历年这天").performScrollTo().performClick()
            compose.onNodeWithText("2 个年份 · 2 条记录 · 4 张照片").assertExists()
            compose.onNodeWithText("拆开盲盒").performScrollTo().performClick()
            val first = compose.runOnIdle { requireNotNull(state.surprise) }
            compose.onNodeWithText("再抽一条").performScrollTo().performClick()
            compose.runOnIdle { assertNotEquals(first,requireNotNull(state.surprise)) }
            compose.onNodeWithText("时光中心").performClick()
            compose.onNodeWithText("足迹回顾").performScrollTo().performClick()
            compose.onNodeWithText("旧桥").assertExists()
            compose.onNodeWithText("在地图看").performClick()
            compose.onNodeWithText("按日回看").performClick()
            compose.onNodeWithText("看当天").performClick()
            compose.onNodeWithText("2023-12-01 · 1 条").assertExists()
        } finally { reader.close() }
    }

    @Test fun memoryHubSwitchAndDismiss() {
        val state=MemoryState()
        compose.setContent { LumoTheme { MemoryLinks(state) } }
        compose.onNodeWithText("时光中心").performClick()
        compose.onNodeWithText("关闭").performClick()
        compose.runOnIdle { assertEquals(-1,state.section) }
        for ((id,title) in memoryGroups.flatMap { it.second }.sortedByDescending { it.first }) {
            compose.onNodeWithText("时光中心").performClick()
            compose.onNodeWithText(title).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(id,state.section) }
        }
    }

    @Test fun calendarMemoryAndYearLinksOpenSameEntry() {
        val db = memory()
        val today = java.time.LocalDate.now()
        val last = today.minusYears(1)
        val source = parseEntry(JSONObject(text)).entry
        val past = source.copy(story = source.story.copy(happenedAt = "${last}T04:00:00",content = "去年散步"),
            photos = listOf(Photo(71,source.story.id,0,200,200)))
        val now = source.copy(story = source.story.copy(id = 42,happenedAt = "${today}T04:00:00",content = "今天散步"),
            photos = listOf(Photo(72,42,0,200,200)))
        val days = (1 until last.dayOfYear step 4).map { day ->
            source.copy(story = source.story.copy(id = day+100L, happenedAt = "${last.withDayOfYear(day)}T04:00:00"))
        }
        db.journal().replace(listOf(past,now) + days)
        val picture = ByteArrayOutputStream().apply {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                .compress(Bitmap.CompressFormat.PNG,100,this)
        }.toByteArray()
        for (id in listOf(71L,72L)) db.journal().put(Thumbnail(id,picture))
        val reader = JournalReader(context,-201,LumoApi(),"fixture",db)
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(-201,"测试"),null,null,true),reader,{}) {}
            } }
            compose.waitUntil(8000) { compose.onAllNodesWithText("今天散步").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("1 年前的今天").assertIsDisplayed()
            preview("home18")
            compose.onNodeWithText("1 年前的今天").performClick()
            compose.onNodeWithText("去年散步").assertExists()
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("日历").performClick()
            compose.onNodeWithText("$today · 1 条").assertExists()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription("$today 日历封面").fetchSemanticsNodes().isNotEmpty() }
            preview("calendar")
            compose.onNodeWithText("时光中心").performClick()
            compose.onNodeWithText("那年今日").performClick()
            compose.onNodeWithText("去年散步").assertExists()
            compose.onNodeWithText("时光中心").performClick()
            compose.onNodeWithText("年度统计").performClick()
            compose.onNodeWithText("${last.year} 年").performClick()
            compose.onNodeWithText("${days.size + 1} 天留下了记录").assertExists()
            compose.onNodeWithText("全年记录热力图").assertIsDisplayed()
            preview("review")
            compose.onNodeWithText("12 月").performScrollTo()
            compose.onNodeWithText("11 月").performScrollTo()
            assertTrue(compose.onNodeWithText("12 月").fetchSemanticsNode().boundsInRoot.top <
                compose.onNodeWithText("11 月").fetchSemanticsNode().boundsInRoot.top)
            compose.onNodeWithText("${last.monthValue} 月").performScrollTo().performClick()
            compose.onNodeWithText("$last · 1 条").assertExists()
            compose.onNodeWithText("去年散步").performScrollTo().performClick()
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("$last · 1 条").assertExists()
        } finally { reader.close() }
    }

    @Test fun dailyControlsAndWidgetRemainPrivateUntilConfirmed() {
        val prefs = context.daily()
        assertFalse(prefs.contains("widget"))
        compose.setContent { LumoTheme { DailySettings(-201L) {} } }
        compose.onAllNodes(isToggleable())[1].performScrollTo().performClick()
        compose.onNodeWithText("允许桌面显示照片？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertFalse(prefs.contains("widget"))
        compose.onNodeWithText("提醒时间", substring = true).performClick()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        assertFalse(prefs.getBoolean("remind",false))
    }

    @Test fun posterSharesAllPagesUsingReadOnlyUris() {
        val longText = "## 傍晚\n湖边的风。\n".repeat(100)
        val pages = runBlocking { renderSummary(context, Summary(1,"今年",longText,false,12)) }
        try {
            assertTrue(pages.size > 1)
            assertTrue(pages.all { it.file.length() > 0 && it.height <= 5000 })
            val send = posterShare(context,pages).getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
            assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE,send.action)
            val list = send.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!
            assertEquals(pages.size,list.size)
            assertTrue(list.all { it.scheme == "content" })
            assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,send.flags)
        } finally { pages.forEach { it.file.delete() } }
    }

    @Test fun mapRetryDoesNotPickLocation() {
        val attempts=java.util.concurrent.atomic.AtomicInteger()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            attempts.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503).message("offline")
                .body("".toResponseBody()).build()
        }.build()
        val reader=JournalReader(context,-68001L,LumoApi(transport=client),"fixture",memory())
        try {
            compose.setContent { LumoTheme { LocationPicker(reader,null,{}) {} } }
            val retry="部分底图加载失败 · 重试"
            compose.waitUntil(20000) {compose.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty()}
            val before=attempts.get()
            compose.onNodeWithText(retry).performClick()
            compose.waitUntil(10000) {attempts.get()>before}
            compose.onNodeWithText("使用此位置").assertIsNotEnabled()
        } finally {reader.close()}
    }

    @Test fun manualMapSelectionRequiresAction() {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("missing")
                .body("".toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,-187,LumoApi(transport=client),"fixture",memory())
        var selected: Point? = null
        try {
            compose.setContent { LumoTheme { LocationPicker(reader, null, {}) { selected = it } } }
            compose.onNodeWithText("使用此位置").assertIsNotEnabled()
            compose.onNodeWithTag("pick-map").performTouchInput { click(center) }
            compose.onNodeWithText("使用此位置").assertIsEnabled().performClick()
            assertEquals(35.0, requireNotNull(selected).lat, .1)
            assertEquals(105.0, requireNotNull(selected).lng, .1)
        } finally { reader.close() }
    }

    @Test fun lockNeedsVerificationOnReentryAndSharingRejectsUnsafeInputs() {
        val prefs = context.getSharedPreferences("test-privacy", 0)
        prefs.edit().clear().apply()
        try {
            val gate = Privacy(prefs)
            assertFalse(gate.enabled)
            gate.pending = Verification.ENABLE
            gate.success()
            assertTrue(gate.enabled)
            assertFalse(gate.locked)
            gate.background(100)
            assertTrue(Privacy(prefs).locked)
            gate.foreground(600099)
            assertFalse(gate.locked)
            gate.background(700000)
            gate.foreground(700001)
            assertFalse(gate.locked)
            gate.background(800000)
            gate.background(900000)
            gate.foreground(1400000)
            assertTrue(gate.locked && Privacy(prefs).locked)
            assertNull(gate.success())
            assertTrue(gate.locked)
            gate.pending = Verification.ENTER
            gate.success()
            assertFalse(gate.locked)
            gate.background(1500000)
            gate.exit()
            gate.foreground(1500001)
            assertTrue(gate.locked)
            gate.pending = Verification.ENTER
            gate.success()
            gate.pending = Verification.DISABLE
            gate.success()
            assertFalse(Privacy(prefs).locked)
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).setType("image/*")
            fun share(vararg values: String): Incoming? {
                intent.putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM,
                    ArrayList(values.map { android.net.Uri.parse(it) }))
                return incoming(intent, 7L)
            }
            assertEquals(2, share("content://media/1","content://media/1","content://media/2")!!.photos.size)
            assertTrue(runCatching { share("file:///tmp/image") }.isFailure)
            assertTrue(runCatching { share("content://cn.liuguang.nativeapp.camera/originals/private") }.isFailure)
            assertTrue(runCatching { share(*(1..21).map { "content://media/$it" }.toTypedArray()) }.isFailure)
            assertEquals(Incoming(emptyList(),7L), incoming(android.content.Intent(QUICK_NOTE),7L))
        } finally { prefs.edit().clear().apply() }
    }

    @Test fun storageClearsOnlyCurrentThumbnails() {
        val db = memory()
        val entry = parseEntry(JSONObject(item)).entry
        db.journal().replace(listOf(entry))
        db.journal().put(Thumbnail(8, byteArrayOf(1,2,3)))
        val reader = JournalReader(context, -175, LumoApi(), "fixture", db)
        val draft = DraftFiles(context, -175, true)
        val queue = context.noBackupFilesDir.resolve("$HOST--175-outbox").apply { mkdirs() }
        val sample = java.io.File.createTempFile("queued", ".jpg", queue).apply { writeText("pending") }
        val note = Draft(text = "草稿保留")
        draft.save(note)
        try {
            val usage = runBlocking { reader.storage() }
            assertEquals(3L, usage.thumbnails)
            assertTrue(usage.drafts > 0 && usage.queued >= 7)
            compose.setContent { LumoTheme { DataPage(reader, true, {}, {}) } }
            compose.waitUntil(8000) { compose.onAllNodesWithText("缩略图 · 1 张").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("JSON · 适合数据迁移").assertIsNotEnabled()
            preview("storage")
            compose.onNodeWithText("清除缩略图").performClick()
            compose.onNodeWithText("取消").performClick()
            assertEquals(1, db.journal().thumbnailCount())
            compose.onNodeWithText("清除缩略图").performClick()
            compose.onNodeWithText("确认清除").performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithText("缩略图 · 0 张").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(0L, db.journal().thumbnailBytes())
            assertEquals(entry, db.journal().entries().single())
            assertEquals(note, draft.load())
            assertEquals("pending", sample.readText())
        } finally { sample.delete(); draft.clear(note); reader.close() }
    }

    @Suppress("DEPRECATION")
    @Test fun signedUpgradeAcceptsTheNativeBuildOnly() {
        val pm = context.packageManager
        val flags = if (android.os.Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            else android.content.pm.PackageManager.GET_SIGNATURES
        val installed = pm.getPackageInfo(context.packageName, flags)
        val candidate = requireNotNull(pm.getPackageArchiveInfo(context.applicationInfo.sourceDir, flags))
        installed.versionName = "0.14.0"
        if (android.os.Build.VERSION.SDK_INT >= 28) installed.longVersionCode = 16L else installed.versionCode = 16
        checkUpgrade(installed, candidate, BuildConfig.VERSION_NAME)
        assertTrue(runCatching { checkUpgrade(installed, candidate, "1.0.0") }.isFailure)
        val unrelated = pm.getPackageInfo("android", flags)
        installed.packageName = unrelated.packageName
        assertTrue(runCatching { checkUpgrade(installed, candidate, BuildConfig.VERSION_NAME) }.isFailure)
        unrelated.packageName = candidate.packageName
        unrelated.versionName = "0.14.0"
        if (android.os.Build.VERSION.SDK_INT >= 28) unrelated.longVersionCode = 16L else unrelated.versionCode = 16
        assertTrue(runCatching { checkUpgrade(unrelated, candidate, BuildConfig.VERSION_NAME) }.isFailure)
    }

    @Test fun nativeUpdatesRejectInvalidPackagesAndDoNotSendAccount() {
        val log = CopyOnWriteArrayList<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.header("Authorization") == null && request.url.host == HOST)
            log.add(request.url.encodedPath)
            val reply = if (request.url.encodedPath.endsWith(".txt")) "1.2.3\n" else "not an APK"
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(reply.toResponseBody()).build()
        }.build()
        val updater = NativeUpdate(client)
        val dir = context.cacheDir.resolve("native-updates")
        val before = dir.listFiles().orEmpty().toSet()
        runBlocking {
            assertEquals("1.2.3", updater.latest())
            assertTrue(runCatching { updater.download(context, "1.2.3") {} }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(runCatching { updater.download(context, "0.1.0") {} }.isFailure)
        }
        assertEquals(before, dir.listFiles().orEmpty().toSet())
        assertEquals(listOf("/download/native-version.txt","/download/liuguang-native-1.2.3-debug.apk"), log)
        val same = java.io.File(context.applicationInfo.sourceDir)
        assertTrue(runCatching { verifyUpdate(context, same, BuildConfig.VERSION_NAME) }.isFailure)
        val sample = java.io.File.createTempFile("fixture", ".apk", dir)
        try {
            val intent = installer(context, sample)
            assertEquals("content", intent.data?.scheme)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        } finally { sample.delete() }
        compose.setContent { LumoTheme { AboutPage {} } }
        compose.onNodeWithText("当前版本  " + BuildConfig.VERSION_NAME).assertExists()
        preview("about")
        compose.onNodeWithText("查看往期版本").performScrollTo().performClick()
        compose.onNodeWithText("0.9.0").performScrollTo().assertIsDisplayed()
    }

    @Test fun coverSurvivesRefreshAndDeletionRequiresConfirmation() {
        val removed = CopyOnWriteArrayList<String>()
        val db = memory()
        val tasks = Room.inMemoryDatabaseBuilder(context, OutboxDb::class.java).build()
        val queue = Outbox(context, -116, tasks.pending()) { _,_,_ -> }
        val original = parseEntry(JSONObject(item)).entry
        PhotoOrders(context,-116).save(1,listOf(8,9))
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val json = when (path) {
                "/api/entries" -> """{"items":[$item],"total":1}"""
                "/api/entries/1" -> item
                "/api/entries/1/media/9" -> {
                    check(req.method == "DELETE" && req.header("Authorization") == "Bearer fixture")
                    removed.add(path)
                    ""
                }
                else -> { check(req.method == "GET"); "" }
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(if (req.method=="DELETE") 204 else 200)
                .message("fixture").body(json.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,-116,LumoApi(transport=client),"fixture",db)
        val attached = androidx.compose.runtime.mutableStateOf(true)
        fun waitFor(label: String) = compose.waitUntil(10000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(label: String) = compose.onNodeWithText(label).performClick()
        try {
            compose.setContent { if (attached.value) LumoTheme { JournalPage(Screen.Home(Member(-116,"测试"),null,null),reader,{},outbox=queue) {} } }
            waitFor("早晨的第一缕光")
            click("早晨的第一缕光")
            waitFor("管理照片 · 2 张")
            click("管理照片 · 2 张")
            val cards = compose.onNodeWithTag("photo-order")
            cards.performTouchInput { down(androidx.compose.ui.geometry.Offset(width * .20f, 62.dp.toPx())) }
            compose.mainClock.advanceTimeBy(850)
            compose.onNodeWithText("移至第 1 张").assertExists()
            cards.performTouchInput {
                repeat(12) { moveBy(androidx.compose.ui.geometry.Offset(0f, 15.dp.toPx()), 20) }
            }
            compose.onNodeWithText("移至第 2 张").assertExists()
            preview("reorder")
            cards.performTouchInput { up() }
            compose.waitUntil(8000) { runBlocking { reader.local().single().photos.first().id == 9L } }
            compose.onAllNodesWithText("下移")[0].performClick()
            compose.waitUntil(8000) { runBlocking { reader.local().single().photos.first().id == 8L } }
            click("设为封面")
            compose.waitUntil(8000) { runBlocking { reader.local().single().photos.first().id == 9L } }
            assertEquals(9L, PhotoOrders(context,-116).applyTo(original).photos.first().id)
            assertEquals(9L,runBlocking { reader.refresh().single().photos.first().id })
            assertEquals(8L,PhotoOrders(context,-117).applyTo(original).photos.first().id)
            compose.onAllNodesWithText("移除照片")[0].performClick()
            click("取消")
            assertTrue(removed.isEmpty())
            compose.onAllNodesWithText("移除照片")[0].performClick()
            click("永久删除")
            waitFor("管理照片 · 1 张")
            assertEquals(1,removed.size)
            assertEquals(8L,db.journal().entries().single().photos.single().id)
        } finally {
            compose.runOnIdle { attached.value = false }
            compose.waitForIdle()
            reader.close()
            tasks.close()
        }
    }

    private val accountJson = """{"id":77,"username":"lin","email":"lin@example.org","nickname":"初夏","role":"user","created_at":"2026-01-01T00:00:00","is_active":true}"""

    @Test fun profileNicknameResetAndPasswordConfirmation() {
        val calls = CopyOnWriteArrayList<String>()
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            check(req.header("Authorization") == "Bearer fixture")
            val path = req.url.encodedPath
            calls.add(req.method + " " + path)
            val code = when {
                path.endsWith("/password") && calls.count { it.endsWith("/password") } == 1 -> 400
                path.endsWith("/password") || req.method == "DELETE" -> 204
                else -> 200
            }
            val json = when {
                code != 200 -> ""
                path == "/api/entries" -> """{"items":[],"total":0}"""
                calls.contains("PATCH /api/auth/me") -> accountJson.replace("初夏","海风")
                else -> accountJson
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(json.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,77,LumoApi(transport=client),"fixture",memory())
        var signedOut = false
        fun waitFor(label: String) = compose.waitUntil(10000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(label: String) = compose.onNodeWithText(label).performScrollTo().performClick()
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(77,"初夏"),null,null),reader,{error("expired")},
                    passwordChanged = { signedOut = true }) {}
            } }
            compose.onNodeWithText("我的").performClick()
            compose.onNodeWithText("我的").assertIsSelected()
            preview("hub")
            compose.onNodeWithText("个人资料与安全").performClick()
            waitFor("初夏")
            click("修改昵称")
            compose.onNode(hasSetTextAction()).performTextReplacement("海风")
            compose.onNodeWithText("保存昵称").performClick()
            waitFor("昵称已保存")
            compose.onNodeWithText("海风").assertExists()
            click("恢复默认头像")
            compose.onNodeWithText("取消").performClick()
            assertFalse(calls.any { it.startsWith("DELETE") })
            click("恢复默认头像")
            compose.onNodeWithText("确认恢复").performClick()
            waitFor("头像已更新")
            click("修改密码")
            repeat(2) { pass ->
                listOf("oldpass","newpass","newpass").forEachIndexed { i, value ->
                    compose.onAllNodes(hasSetTextAction())[i].performScrollTo().performTextReplacement(value)
                }
                click("提交修改")
                compose.onNodeWithText("确认修改").performClick()
                if (pass == 0) {
                    waitFor("当前密码不正确，密码未修改")
                    assertFalse(signedOut)
                }
            }
            compose.waitUntil(8000) { signedOut }
        } finally { reader.close() }
    }

    @Test fun passwordDeletionAndIndependentAdminRecovery() {
        val deleted = java.util.concurrent.atomic.AtomicBoolean(false)
        val db = memory()
        val calls = CopyOnWriteArrayList<String>()
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            val path = req.url.encodedPath
            val auth = req.header("Authorization")
            calls.add(path)
            if (path.startsWith("/api/admin/")) check(auth == "Bearer admin")
            if (path.startsWith("/api/entries")) check(auth == "Bearer ordinary")
            var code = 200
            val json = when (path) {
                "/api/entries" -> if (deleted.get()) """{"items":[],"total":0}""" else """{"items":[$text],"total":1}"""
                "/api/entries/2" -> text
                "/api/entries/2/delete" -> {
                    check(req.method == "POST")
                    val body = okio.Buffer().apply { req.body!!.writeTo(this) }.readUtf8()
                    if (JSONObject(body).getString("password") == "pass") deleted.set(true) else code = 403
                    """{"id":2,"status":"deleted"}"""
                }
                "/api/auth/me" -> if (auth == "Bearer admin") """{"id":88,"role":"admin","is_active":true}"""
                    else accountJson
                "/api/auth/login" -> """{"access_token":"admin"}"""
                "/api/admin/entries" -> if (deleted.get()) {
                    val row = JSONObject(text).put("status","deleted").put("user_id",77).put("media_count",0)
                    """{"total":1,"items":[$row]}"""
                } else """{"total":0,"items":[]}"""
                "/api/admin/entries/2" -> {
                    check(req.method == "PATCH")
                    deleted.set(false)
                    """{"id":2,"user_id":77,"status":"normal"}"""
                }
                else -> error(path)
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(json.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,77,LumoApi(transport = client),"ordinary",db)
        fun waitFor(label: String) = compose.waitUntil(10000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(label: String) = compose.onNodeWithText(label).performClick()
        val content = "风小了，走路回家。"
        try {
            compose.setContent { LumoTheme { JournalPage(Screen.Home(Member(77,"测试"),null,null),reader,{error("unexpected logout")}) {} } }
            waitFor(content)
            click(content)
            waitFor("删除记录")
            click("删除记录")
            compose.onNodeWithText("确认删除").assertIsNotEnabled()
            click("取消")
            assertFalse(calls.any { it.endsWith("/delete") })
            click("删除记录")
            compose.onNode(hasSetTextAction()).performTextInput("bad")
            click("确认删除")
            waitFor("密码不正确，记录未删除")
            assertEquals(1, db.journal().entries().size)
            compose.onNode(hasSetTextAction()).performTextInput("pass")
            click("确认删除")
            waitFor("还没有记录")
            assertTrue(db.journal().entries().isEmpty())
            click("我的")
            click("回收站 · 管理员登录")
            assertFalse(calls.any { it.startsWith("/api/admin/") })
            compose.onAllNodes(hasSetTextAction())[0].performTextInput("fixture")
            compose.onAllNodes(hasSetTextAction())[1].performTextInput("fixture")
            click("登录管理")
            waitFor("恢复记录")
            click("恢复记录")
            click("取消")
            assertTrue(deleted.get())
            click("恢复记录")
            click("确认恢复")
            waitFor("回收站为空")
            click("退出管理")
            click("‹  返回时光")
            waitFor(content)
            assertFalse(deleted.get())
        } finally { reader.close() }
    }

    @Test fun hideAndRestoreOnlyOnConfirmation() {
        val hidden = java.util.concurrent.atomic.AtomicBoolean(false)
        val calls = CopyOnWriteArrayList<String>()
        val db = memory()
        val client = legacyServer().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            check(request.header("Authorization") == "Bearer fixture")
            calls.add(path)
            val json = when (path) {
                "/api/entries" -> if (hidden.get()) """{"items":[],"total":0}""" else """{"items":[$text],"total":1}"""
                "/api/entries/2" -> text
                "/api/entries/2/hide" -> {
                    check(request.method == "POST")
                    hidden.set(true)
                    """{"id":2,"status":"hidden"}"""
                }
                "/api/auth/me" -> accountJson.replace("77","-96")
                "/api/settings/stats" -> """{"hidden_count":${if (hidden.get()) 1 else 0}}"""
                "/api/settings/export" -> {
                    check(request.url.queryParameter("format") == "json")
                    val first = JSONObject(item).put("hidden",false)
                    val second = JSONObject(text).put("hidden",true)
                    """{"entries":[$first,$second]}"""
                }
                "/api/entries/2/restore" -> {
                    check(request.method == "POST")
                    hidden.set(false)
                    JSONObject(text).put("status","normal").toString()
                }
                else -> error(path)
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context,-96,LumoApi(transport = client),"fixture",db)
        fun waitFor(label: String) = compose.waitUntil(10000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun click(label: String) = compose.onNodeWithText(label).performClick()
        val content = "风小了，走路回家。"
        try {
            assertTrue(runBlocking { reader.hidden() }.isEmpty())
            compose.setContent { LumoTheme { JournalPage(Screen.Home(Member(-96,"示例"),null,null),reader,{}) {} } }
            waitFor(content)
            click(content)
            waitFor("隐藏")
            click("隐藏")
            click("取消")
            assertFalse(hidden.get())
            click("隐藏")
            click("确认隐藏")
            waitFor("还没有记录")
            assertTrue(db.journal().entries().isEmpty())
            assertFalse(calls.contains("/api/settings/export"))
            click("我的")
            click("已隐藏")
            waitFor(content)
            compose.onNodeWithText("早晨的第一缕光").assertDoesNotExist()
            compose.onNodeWithText("2026 年 11 月 25 日  18:20").assertExists()
            click("恢复")
            click("取消")
            assertTrue(hidden.get())
            click("恢复")
            click("确认恢复")
            waitFor("没有隐藏记录")
            assertEquals(2L,db.journal().entries().single().story.id)
            click("‹  返回我的")
            click("‹  返回时光")
            waitFor(content)
            assertEquals(1, calls.count { it.endsWith("/restore") })
            assertEquals(1, calls.count { it.endsWith("/hide") })
        } finally { reader.close() }
    }

    @Test fun summaryHistoryAndPreferencesStayOnAccount() {
        val calls = CopyOnWriteArrayList<String>()
        val client = legacyServer().addInterceptor { chain ->
            val req = chain.request()
            check(req.header("Authorization") == "Bearer fixture")
            calls.add(req.method + " " + req.url.encodedPath)
            val body = when (req.url.encodedPath) {
                "/api/entries" -> """{"items":[],"total":0}"""
                "/api/auth/me" -> accountJson.replace("77","-94")
                "/api/settings" -> """{"compose_draft":true}"""
                "/api/reports" -> if (req.url.queryParameter("before_id") == null)
                    """[{"id":9,"kind":"daily","period_start":"2026-06-02T16:00:00","status":"done","content_md":"湖边散步"}]"""
                    else """[{"id":8,"kind":"daily","period_start":"2026-06-01T16:00:00","status":"done","content_md":"春风吹过"}]"""
                else -> error("unexpected path")
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val reader = JournalReader(context, -94, LumoApi(transport = client), "fixture", memory())
        fun waitFor(label: String) = compose.waitUntil(8000) {
            compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        try {
            compose.setContent { LumoTheme { JournalPage(Screen.Home(Member(-94,"示例"),null,null),reader,{}) {} } }
            compose.onNodeWithText("总结").assertIsDisplayed().performClick()
            compose.onNodeWithText("总结").assertIsSelected()
            waitFor("湖边散步")
            assertEquals(1, calls.count { it == "GET /api/reports" })
            compose.onNodeWithText("查看往期").performClick()
            waitFor("2026 年 6 月 2 日")
            compose.onNodeWithText("春风吹过").assertDoesNotExist()
            compose.onNodeWithText("2026 年 6 月 2 日").performClick()
            compose.onNodeWithText("春风吹过").assertExists()
            compose.onAllNodesWithText("分享长图")[0].performClick()
            compose.waitUntil(8000) { compose.onAllNodesWithContentDescription("总结长图第 1 页").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithText("生成").performClick()
            compose.onNodeWithText("取消").performClick()
            compose.onNodeWithText("我的").performClick()
            compose.onNodeWithText("记录偏好").performClick()
            waitFor("保存偏好")
            compose.onNodeWithText("保存偏好").assertIsNotEnabled()
            assertTrue(calls.all { it.startsWith("GET ") })
        } finally { reader.close() }
    }

    @Test fun writingUndoRedoAndReturn() {
        val value = androidx.compose.runtime.mutableStateOf("湖边")
        assertEquals("3 字 · 2 段", writingStats(" 湖边\n\n🌙 "))
        compose.setContent { LumoTheme { WritingTools(value.value, true) { value.value = it } } }
        compose.onNodeWithText("专注书写").performClick()
        compose.onNodeWithContentDescription("专注正文").performTextReplacement("晚风")
        compose.onNodeWithText("撤销").performClick()
        compose.runOnIdle { assertEquals("湖边", value.value) }
        compose.onNodeWithText("重做").performClick()
        compose.onNodeWithText("完成").performClick()
        compose.runOnIdle { assertEquals("晚风", value.value) }
        compose.onNodeWithText("专注书写").assertExists()
    }

    @Test fun appearancePreviewFollowsManualModeAndRestoresDefaults() {
        val prefs = context.getSharedPreferences("reading",0)
        val previous = DisplayOptions.read(prefs)
        try {
            DisplayOptions().save(prefs)
            compose.setContent { LumoTheme {
                androidx.compose.material3.Surface(color=androidx.compose.material3.MaterialTheme.colorScheme.background) {
                    DisplayPage {}
                }
            } }
            compose.onNodeWithText("浅色").performClick()
            compose.onNodeWithText("玫瑰").performScrollTo().performClick()
            compose.onNodeWithText("浅色").assertIsSelected()
            preview("rose32")
            compose.onNodeWithText("深色").performClick()
            compose.onNodeWithText("暮紫").performScrollTo().performClick()
            compose.onNodeWithText("深色").assertIsSelected()
            preview("night32")
            val saved = DisplayOptions.read(prefs)
            assertEquals(3,saved.palette)
            assertEquals(2,saved.brightness)
            compose.onNodeWithText("茶棕").performScrollTo().performClick()
            compose.onNodeWithText("衬线").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(5, DisplayOptions.read(prefs).palette)
                assertEquals(1, DisplayOptions.read(prefs).face)
                assertEquals(0xff74502d.toInt(),context.widgetAccent())
            }
            compose.onNodeWithText("加粗").performScrollTo().performClick()
            compose.runOnIdle { assertEquals(2, DisplayOptions.read(prefs).face) }
            // Keep the chip clear of the system navigation inset on short screens.
            compose.onNodeWithText("时间轴与详情时间").performScrollTo()
            compose.onNodeWithText("舒展").assertIsDisplayed().performClick()
            compose.onNodeWithText("舒展").assertIsSelected()
            compose.runOnIdle { assertEquals(2,DisplayOptions.read(prefs).spacing) }
            compose.onNodeWithText("恢复默认外观与阅读设置").performScrollTo().performClick()
            assertEquals(DisplayOptions(),DisplayOptions.read(prefs))
        } finally { previous.save(prefs) }
    }

    @Test fun displayOptionsSurviveReopening() {
        val prefs = context.getSharedPreferences("reading", 0)
        val previous = DisplayOptions.read(prefs)
        try {
            val open = androidx.compose.runtime.mutableStateOf(true)
            compose.setContent { if (open.value) LumoTheme { DisplayPage {} } }
            for (label in listOf("海湾", "12 小时", "整月", "放大"))
                compose.onNodeWithText(label).performScrollTo().performClick()
            compose.runOnIdle { open.value = false }
            compose.runOnIdle { open.value = true }
            for (label in listOf("海湾", "12 小时", "整月", "放大"))
                compose.onNodeWithText(label).assertIsSelected()
            preview("reading")
        } finally { previous.save(prefs) }
    }

    @Test fun originalBytesAndShareGrant() {
        val bytes = ByteArrayOutputStream().apply {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                .compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val transport = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            check(request.header("Authorization") == null && request.url.queryParameter("v") == "original")
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(bytes.toResponseBody("image/png".toMediaType())).build()
        }.build()
        val data = parseEntry(JSONObject(item))
        val reader = JournalReader(context, -98, LumoApi(transport = transport), "fixture", memory())
        try {
            val source = runBlocking { reader.originalFile(data.entry.photos.first(), data.links.getValue(8L)) }
            try {
                assertArrayEquals(bytes, source.file.readBytes())
                val chooser = source.shareIntent(context)
                val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
                assertEquals(android.content.Intent.ACTION_SEND, send.action)
                assertTrue(send.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                val shared = send.getParcelableExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)!!
                assertEquals("content", shared.scheme)
                assertArrayEquals(bytes, context.contentResolver.openInputStream(shared)!!.use { it.readBytes() })
                if (android.os.Build.VERSION.SDK_INT >= 29) {
                    val saved = source.save(context)
                    try { assertArrayEquals(bytes, context.contentResolver.openInputStream(saved)!!.use { it.readBytes() }) }
                    finally { context.contentResolver.delete(saved, null, null) }
                }
            } finally { source.file.delete() }
        } finally { reader.close() }
    }

    @Test fun organizeSearchReturnAndReuse() {
        val uid = -36042L
        val prefs = context.getSharedPreferences("$HOST-$uid-organize",0)
        prefs.edit().clear().apply()
        val store = Organizer(context,uid)
        val entries = listOf(item,text).map { parseEntry(JSONObject(it)).entry }
        store.change(setOf(1L),"tags",true,"旅行")
        store.change(setOf(9L),"tags",true,"不可见")
        val state = OrganizeState()
        val detail = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            LumoTheme {
                if (!detail.value) OrganizePage(entries,store,{},state) { detail.value = true }
            }
        }
        val travel = hasText("#旅行") and isSelectable()
        compose.onNode(travel).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("旅行 早晨")
        compose.onNodeWithText("早晨的第一缕光").performClick()
        compose.runOnIdle { detail.value = false }
        compose.onNodeWithText("旅行 早晨").assertExists()
        compose.onNode(travel).assertIsSelected()
        compose.onNodeWithText("清除").performClick()
        compose.onNodeWithText("全部").performClick()
        compose.onNodeWithText("多选").performClick()
        compose.onNodeWithText("全选").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("走路")
        compose.onNodeWithText("整理 0 条").assertIsNotEnabled()
        compose.onNodeWithText("早晨的第一缕光").assertDoesNotExist()
        compose.onNodeWithText("全选").performClick()
        compose.onNodeWithText("整理 1 条").performClick()
        compose.onNodeWithText("+ 不可见").assertDoesNotExist()
        compose.onNodeWithText("+ 旅行").performClick()
        compose.runOnIdle { assertEquals(listOf("旅行"),store.rows[2L]?.tags) }
        prefs.edit().clear().apply()
    }

    @Test fun milestonePickerAndRemovalPreserveOtherMarks() {
        val uid = -40561L
        val prefs = context.getSharedPreferences("$HOST-$uid-organize",0)
        prefs.edit().clear().apply()
        val reader = JournalReader(context,uid,LumoApi(),"fixture",memory())
        val row = parseEntry(JSONObject(text)).entry
        val id = row.story.id
        val state = MemoryState().apply { show(4) }
        try {
            reader.organizer.change(setOf(id),"starred",true)
            reader.organizer.change(setOf(id),"tags",true,"毕业")
            compose.setContent { LumoTheme { MemoryPage(state,listOf(row),reader,0,true) {} } }
            fun tap(label: String) = compose.onNodeWithText(label).performClick()
            tap("添加时刻")
            tap("风小了，走路回家。")
            tap("加入 1 条")
            compose.onNodeWithText("#毕业").assertExists()
            compose.runOnIdle { assertTrue(Organizer(context,uid).rows.getValue(id).isMilestone) }
            tap("移出")
            tap("确认移出")
            compose.runOnIdle {
                assertEquals(Marks(starred=true,tags=listOf("毕业")),Organizer(context,uid).rows[id])
            }
            tap("添加时刻")
            compose.onNodeWithText("风小了，走路回家。").assertExists()
        } finally { reader.close(); prefs.edit().clear().apply() }
    }

    @Test fun organizeBatchAndRestore() {
        val uid = -35041L
        val prefs = context.getSharedPreferences("$HOST-$uid-organize",0)
        prefs.edit().clear().apply()
        val store = Organizer(context,uid)
        val entries = listOf(item,text).map { parseEntry(JSONObject(it)).entry }
        compose.setContent { LumoTheme { OrganizePage(entries,store,{}) {} } }
        for (action in listOf("多选","全选","整理 2 条","置顶记录"))
            compose.onNodeWithText(action).performClick()
        compose.runOnIdle {
            assertEquals(2,store.rows.values.count { it.pinned })
            assertTrue(store.change(setOf(1L,2L),"tags",true,"旅行"))
            assertTrue(store.change(setOf(2L),"tags",false,"旅行"))
            assertTrue(store.change(setOf(1L),"starred",true))
        }
        compose.onNodeWithText("#旅行").performClick()
        compose.onNodeWithText("风小了，走路回家。").assertDoesNotExist()
        compose.onNodeWithText("早晨的第一缕光").assertExists()
        val restored = Organizer(context,uid)
        assertEquals(store.rows,restored.rows)
        assertTrue(Organizer(context,uid-1).rows.isEmpty())
        runBlocking {
            restored.sync(setOf(2L)) { batch ->
                assertEquals(1,batch.length())
                assertFalse(batch.getJSONObject(0).has("starred"))
                org.json.JSONArray()
            }
        }
        assertEquals(setOf(1L),restored.rows.keys)
        prefs.edit().clear().apply()
    }

    @Test fun searchHistoryIsOptInBoundedAndLocalToMember() {
        val history = SearchHistory(context,-24811)
        history.enable(false)
        history.record("不应保存")
        assertTrue(history.recent.isEmpty())
        try {
            history.enable(true)
            repeat(12) { history.record("晚风 $it") }
            history.record(" 晚风   4 ")
            assertEquals(10,history.recent.size)
            assertEquals("晚风 4",SearchHistory(context,-24811).recent.first())
            assertTrue(SearchHistory(context,-24812).recent.isEmpty())
            history.remove("晚风 4")
            assertEquals(9,history.recent.size)
            history.clear()
            assertTrue(history.recent.isEmpty())
            history.record("湖边")
        } finally { history.enable(false) }
        assertTrue(SearchHistory(context,-24811).recent.isEmpty())
    }

    @Test fun searchCombinesPlaceMoodAndHistory() {
        val uid = -24813L
        val db = memory()
        val history = SearchHistory(context,uid)
        history.enable(false)
        db.journal().replace(listOf(parseEntry(JSONObject(item)).entry,parseEntry(JSONObject(text)).entry))
        val reader = JournalReader(context,uid,LumoApi(),"fixture",db)
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(uid,"测试"),null,null,true),reader,{}) {}
            } }
            compose.onNodeWithText("搜索").performClick()
            compose.onNode(isToggleable()).performClick()
            compose.onNode(hasSetTextAction()).performTextInput("早晨")
            assertTrue(SearchHistory(context,uid).recent.isEmpty())
            compose.onNode(hasSetTextAction()).performImeAction()
            compose.onNodeWithText("地点").performClick()
            compose.onNode(hasText("湖边") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("心情").performClick()
            compose.onNode(hasText("😌 平静") and hasAnyAncestor(isDialog())).performClick()
            compose.onNodeWithText("有照片").performClick()
            compose.onNodeWithText("早晨的第一缕光").assertExists()
            preview("search34")
            compose.onNodeWithText("时间范围").performClick()
            compose.onNodeWithText("近 7 天").performClick()
            compose.onNodeWithText("重置筛选").performClick()
            compose.onNodeWithText("清空").performClick()
            compose.onNodeWithText("早晨").performClick()
            compose.onNodeWithText("早晨的第一缕光").assertExists()
        } finally {
            history.enable(false)
            reader.close()
        }
    }

    @Test fun olderYearStartsClosedAndSearchFindsIt() {
        val year = java.time.LocalDate.now().year - 1
        val db = memory()
        db.journal().replace(listOf(parseEntry(JSONObject(text.replace("2026-", "$year-"))).entry))
        val reader = JournalReader(context, -93, LumoApi(), "fixture", db)
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(-93, "示例"), null, null, true), reader, {}) {}
            } }
            compose.waitUntil(8000) { compose.onAllNodesWithText("$year 年").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("11 月").assertDoesNotExist()
            compose.onNodeWithText("$year 年").performClick()
            compose.onNodeWithText("11 月").assertExists()
            compose.onNodeWithText("$year 年").performClick()
            compose.onNodeWithText("搜索").assertIsDisplayed().performClick()
            compose.onNodeWithText("有照片").performClick()
            compose.onNodeWithText("没有匹配的记录").assertExists()
            compose.onNodeWithText("纯文字").performClick()
            compose.onNodeWithText("风小了，走路回家。").assertExists()
            compose.onNodeWithText("重置筛选").performClick()
            compose.onNode(hasSetTextAction()).performTextInput("走路 $year")
            compose.onNodeWithText("风小了，走路回家。").assertExists()
            compose.onNodeWithText("时间轴").assertIsDisplayed().performClick()
            compose.onNodeWithText("时间轴").assertIsSelected()
            compose.onNodeWithText("11 月").assertDoesNotExist()
        } finally { reader.close() }
    }

    @Test fun newestMonthPreviewsThreeAndOlderMonthsOpenIndependently() {
        val db = memory()
        val base = parseEntry(JSONObject(text)).entry.story
        val entries = (1..4).map {
            Entry(base.copy(id = it.toLong(), content = "十二月第${it}条", happenedAt = "2026-12-0${it}T02:00:00"), emptyList())
        } + Entry(base.copy(id = 5), emptyList())
        db.journal().replace(entries)
        val reader = JournalReader(context, -87, LumoApi(), "fixture", db)
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(-87, "示例"), null, null, true), reader, {}) {}
            } }
            openFixtureYear("12 月")
            fun reveal(title:String) {
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(title))
            }
            compose.waitUntil(8000) { compose.onAllNodesWithText("十二月第4条").fetchSemanticsNodes().isNotEmpty() }
            for (i in 2..4) compose.onNodeWithText("十二月第${i}条").assertExists()
            compose.onNodeWithText("十二月第1条").assertDoesNotExist()
            reveal("展开本月其余 1 条")
            compose.onNodeWithText("展开本月其余 1 条").performScrollTo().performClick()
            reveal("十二月第1条")
            compose.onNodeWithText("十二月第1条").performScrollTo().assertIsDisplayed()
            reveal("收起至最近三条")
            compose.onNodeWithText("收起至最近三条").performScrollTo().performClick()
            compose.onNodeWithText("十二月第1条").assertDoesNotExist()
            reveal("11 月")
            compose.onNodeWithText("11 月").performScrollTo().performClick()
            reveal("风小了，走路回家。")
            compose.onNodeWithText("风小了，走路回家。").performScrollTo().assertIsDisplayed()
            reveal("展开本月其余 1 条")
            compose.onNodeWithText("展开本月其余 1 条").assertExists()
        } finally { reader.close() }
    }

    @Test fun pullRefreshKeepsCollapsedMonthAndActiveWall() {
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val client = legacyServer().addInterceptor { chain ->
            val request = chain.request()
            val body = if (request.url.encodedPath == "/api/entries") {
                requests.incrementAndGet()
                """{"items":[$item,$text],"total":2}""".toResponseBody()
            } else ByteArray(0).toResponseBody("image/png".toMediaType())
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val reader = JournalReader(context, 77, LumoApi(transport = client), "fixture", memory())
        fun pull() {
            val previous = requests.get()
            compose.onNodeWithTag("journal-refresh").performTouchInput {
                swipeDown(startY = height * .50f, endY = height * .96f)
            }
            compose.waitUntil(8000) { requests.get() > previous }
            compose.waitUntil(8000) { compose.onAllNodesWithText("刷新").fetchSemanticsNodes().isNotEmpty() }
            assertEquals(previous + 1, requests.get())
        }
        try {
            compose.setContent { LumoTheme {
                JournalPage(Screen.Home(Member(77, "示例"), null, null), reader, {}) {}
            } }
            openFixtureYear("12 月")
            compose.waitUntil(8000) { compose.onAllNodesWithText("12 月").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("12 月").performClick()
            pull()
            compose.onNodeWithText("早晨的第一缕光").assertDoesNotExist()
            compose.onNode(hasText("照片") and isSelectable()).performClick()
            pull()
            compose.onNode(hasText("照片") and isSelectable()).assertIsSelected()
            compose.onNodeWithText("1/2").assertIsDisplayed()
        } finally { reader.close() }
    }

    @Test fun readBrowseZoomAndReturn() {
        val calls = CopyOnWriteArrayList<String>()
        val sample = ByteArrayOutputStream().apply {
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                .compress(Bitmap.CompressFormat.PNG, 100, this)
        }.toByteArray()
        val client = legacyServer().addInterceptor { chain ->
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
            compose.onNodeWithText("风小了，走路回家。").assertDoesNotExist()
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
            compose.onNodeWithText("分享照片").performClick()
            compose.onNodeWithText("1600 像素",substring=true).assertExists()
            compose.onNodeWithText("取消").performClick()
            assertFalse(calls.contains("original"))
            compose.onNodeWithContentDescription("照片 1").performTouchInput { click() }
            compose.mainClock.advanceTimeBy(550)
            compose.onNodeWithText("关闭").assertDoesNotExist()
            compose.onNodeWithContentDescription("照片 1").performTouchInput { click() }
            compose.mainClock.advanceTimeBy(550)
            compose.onNodeWithText("保存原图").assertExists()
            compose.onNodeWithText("查看原图").performClick()
            compose.waitUntil(8000) { calls.contains("original") }
            compose.onNodeWithContentDescription("照片 1").performTouchInput { swipeLeft() }
            compose.onNodeWithText("2 / 2").assertExists()
            compose.onNodeWithContentDescription("照片 2").performTouchInput { swipeRight() }
            compose.onNodeWithText("1 / 2").assertExists()
            compose.onNodeWithContentDescription("照片 1").performTouchInput { doubleClick() }
            compose.onNodeWithText("恢复大小").performClick()
            compose.onNodeWithContentDescription("照片 1").performTouchInput { swipeDown() }
            compose.onNodeWithText("关闭").assertDoesNotExist()
            compose.onNodeWithText("‹  返回时光").performClick()
            compose.onNodeWithText("11 月").performScrollTo().performClick()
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
