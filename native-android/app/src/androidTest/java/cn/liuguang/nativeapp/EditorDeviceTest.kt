package cn.liuguang.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class EditorDeviceTest {
    @Test fun privateJpegBakesRotationAndDropsGpsDeviceTimeAndClip() {
        val file = java.io.File.createTempFile("private-test",".jpg",context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(2000,1000,Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.RED)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG,95,it) }
            bitmap.recycle()
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE,"vivo")
                setAttribute(ExifInterface.TAG_MODEL,"X200 Pro mini")
                setAttribute(ExifInterface.TAG_ORIENTATION,"6")
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2025:02:03 04:05:06")
                setLatLong(30.0,120.0)
                saveAttributes()
            }
            file.appendBytes(InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { it.readBytes() })
            val before = file.readBytes()
            assertNotNull(ExifInterface(file).latLong)
            assertNotNull(motionOffset(file))
            val source = OriginalFile(file,"image/jpeg")
            assertSame(source,source.forSharing(ShareMode.ORIGINAL))
            for (mode in listOf(ShareMode.SMALL,ShareMode.CLEAR)) {
                val copy = source.forSharing(mode)
                try {
                    val exif = ExifInterface(copy.file)
                    assertNull(exif.latLong)
                    assertNull(exif.getAttribute(ExifInterface.TAG_MODEL))
                    assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
                    assertNull(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                    assertNull(motionOffset(copy.file))
                    val decoded = BitmapFactory.decodeFile(copy.file.path)
                    assertEquals(if (mode == ShareMode.SMALL) 1600 else 2000,decoded.height)
                    assertEquals(decoded.height/2,decoded.width)
                    assertTrue(android.graphics.Color.red(decoded.getPixel(10,10)) > 240)
                    decoded.recycle()
                } finally { copy.file.delete() }
            }
            assertArrayEquals(before,file.readBytes())
        } finally { file.delete() }
    }

    @Test fun unreadableImageNeverFallsBackToOriginal() {
        val file = java.io.File.createTempFile("broken",".jpg",context.cacheDir)
        try {
            file.writeText("invalid")
            assertTrue(runCatching { OriginalFile(file,"image/jpeg").forSharing(ShareMode.SMALL) }.isFailure)
        } finally { file.delete() }
    }

    @Test fun originalCaptureTimeAndCameraAreReadFromPhoto() {
        val file = java.io.File.createTempFile("capture-test",".jpg",context.cacheDir)
        try {
            file.outputStream().use { Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,90,it) }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE,"vivo")
                setAttribute(ExifInterface.TAG_MODEL,"vivo X200 Pro mini")
                setAttribute(ExifInterface.TAG_EXPOSURE_TIME,"0.008")
                setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,"23")
                setLatLong(30.123456,120.654321)
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,"2025:02:03 04:05:06")
                saveAttributes()
            }
            var gps = ""
            val lines = captureInfo(file) { gps = it }
            assertTrue(gps.contains("30.12345"))
            assertTrue(lines.none { it.contains("30.12345") })
            assertTrue(lines.contains("快门  1/125 秒"))
            assertTrue(lines.contains("等效焦距  23 mm"))
            assertTrue(lines.contains("设备  vivo X200 Pro mini"))
            assertTrue(lines.any { it.contains("2025:02:03 04:05:06") })
        } finally { file.delete() }
    }

    @Test fun holdPreviewStopsOnRelease() {
        compose.setContent {
            LumoTheme {
                PhotoPager(1,0,{},action={},canHold={true},
                    preview={ androidx.compose.material3.Text("预览中") }) {
                    androidx.compose.material3.Text("测试静态图")
                }
            }
        }
        val still = compose.onNodeWithText("测试静态图")
        still.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithText("预览中").assertExists()
        still.performTouchInput { up() }
        compose.onNodeWithText("预览中").assertDoesNotExist()
    }

    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val database = androidx.room.Room.inMemoryDatabaseBuilder(context, OutboxDb::class.java).build()
    private val dao = database.pending()
    private val queue = Outbox(context, -91, dao) { _, _, _ -> }
    @org.junit.After fun release() = database.close()
    private val calls = CopyOnWriteArrayList<String>()
    private var body = ""
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        calls.add(path)
        val json = when (path) {
            "/api/auth/me" -> """{"id":-91,"nickname":"测试","is_active":true}"""
            "/api/entries/42" -> """{"id":42,"content":"新记录","happened_at":"2026-12-16T08:00:00","happened_tz_offset":480,"media":[]}"""
            "/api/settings" -> """{"compose_draft":true,"compose_use_photo_exif":true}"""
            "/api/geo/reverse" -> """{"place_name":"湖边公园"}"""
            "/api/entries" -> {
                body = Buffer().apply { req.body!!.writeTo(this) }.readUtf8()
                """{"id":42}"""
            }
            "/api/entries/42/media" -> """{"id":43}"""
            else -> error(path)
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(json.toResponseBody()).build()
    }.build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val files = DraftFiles(context, -91, true)

    @Test fun cameraAlbumPicksOneTilePerPair() {
        val dir = context.cacheDir.resolve("camera").apply { mkdirs() }
        val files = listOf("IMG_1.jpg","IMG_1.mp4","IMG_2.jpg").map { dir.resolve(it) }
        try {
            sample().copyTo(files[0],true)
            sample().copyTo(files[2],true)
            InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { input ->
                files[1].outputStream().use { input.copyTo(it) }
            }
            val rows = cameraTiles(files.mapIndexed { i,f -> AlbumFile(i.toString(),f.name,i.toLong()) })
            var batch = AlbumBatch(emptyList())
            compose.setContent { LumoTheme {
                AlbumGrid(rows, { id -> androidx.core.content.FileProvider.getUriForFile(
                    context, context.packageName + ".camera", files[id.toInt()]) }) { batch = it }
            } }
            compose.onNodeWithText("实况").assertExists()
            compose.onNodeWithContentDescription("IMG_1.jpg").performClick()
            compose.onNodeWithContentDescription("IMG_2.jpg").performClick()
            compose.onNodeWithText("已选 2 张 · 实况 1 张").assertExists()
            compose.onNodeWithText("完成").performClick()
            compose.waitForIdle()
            val drafts = DraftFiles(context, -780, false)
            val selected = batch.uris
            val pairs = requireNotNull(batch.pairs)
            assertEquals(listOf(PhotoPair(0,1),PhotoPair(2)), pairs)
            for (pair in pairs) {
                val result = drafts.importUri(selected[pair.image],pair.clip?.let { selected[it] }).file(drafts.dir)
                try { assertEquals(pair.clip != null, motionOffset(result) != null) } finally { result.delete() }
            }
        } finally { files.forEach { it.delete() } }
    }

    @Test fun offlinePlaybackNeverDownloadsOriginal() {
        val library = MotionLibrary(context,-622)
        val photo = Photo(55,2,0,320,240)
        val clip = java.io.File.createTempFile("offline", ".mp4",context.cacheDir)
        var requests = 0
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { src ->
                clip.outputStream().use { src.copyTo(it) }
            }
            library.store(photo,clip)
            compose.setContent { LumoTheme {
                PhotoPager(1,0,{},action={
                    MotionButton(photo, library=library, offline=true) { requests++; clip }
                },preview={
                    MotionButton(photo,library=library,offline=true,held=true) { requests++; clip }
                }) { androidx.compose.material3.Text("原位静态图") }
            } }
            compose.waitUntil(10000) { compose.onAllNodesWithText("播放实况").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("播放实况").performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithText("开启声音").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("关闭").performClick()
            compose.waitForIdle()
            assertEquals(0, requests)
        } finally { library.clear(); clip.delete() }
    }

    @org.junit.Test fun pairedMotionRoundTrip() {
        val dir = context.cacheDir.resolve("camera").apply { mkdirs() }
        val media = dir.resolve("IMG_test.mp4")
        InstrumentationRegistry.getInstrumentation().context.assets.open("motion-fixture.mp4").use { src ->
            media.outputStream().use { src.copyTo(it) }
        }
        val image = sample().copyTo(dir.resolve("IMG_test.jpg"), overwrite = true)
        image.appendBytes("camera-extra-data".toByteArray())
        val length = image.length()
        val files = DraftFiles(context, -780, false)
        val uris = listOf(media, image).map {
            androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", it)
        }
        val pair = files.pairs(uris).single()
        val photo = files.importUri(uris[pair.image], uris[requireNotNull(pair.clip)]).file(files.dir)
        try {
            assertArrayEquals(image.readBytes() + media.readBytes(), photo.readBytes())
            org.junit.Assert.assertEquals(length, motionOffset(photo))
            org.junit.Assert.assertEquals(length + media.length(), photo.length())
            compose.setContent { LumoTheme {
                PhotoPager(1,0,{},action={ MotionButton(photo) { photo } },
                    preview={ MotionButton(photo,held=true) { photo } }) { androidx.compose.material3.Text("原位静态图") }
            } }
            compose.onNodeWithText("播放").performClick()
            compose.waitUntil(20000) { compose.onAllNodesWithText("开启声音").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("开启声音").performClick()
            compose.onNodeWithText("静音").assertExists()
            compose.onNodeWithText("原位静态图").assertExists()
            compose.onNodeWithText("停止").performClick()
            compose.onNodeWithText("播放").assertExists()
            compose.waitForIdle()
            org.junit.Assert.assertTrue(photo.exists())
        } finally { photo.delete(); image.delete(); media.delete() }
    }

    private fun sample() = context.cacheDir.resolve("sample.jpg").apply {
        outputStream().use { output ->
            BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher_foreground)
                .compress(Bitmap.CompressFormat.JPEG, 90, output)
        }
        ExifInterface(this).apply {
            setLatLong(30.2, 120.1)
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:20 16:30:00")
            saveAttributes()
        }
    }

    private fun preview(name: String) {
        if (InstrumentationRegistry.getArguments().getString("preview") != "yes") return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        context.cacheDir.resolve("$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @Test fun dragUpdatesPhotoLocationAndDraftShelfKeepsOtherPhotos() {
        val editor = Editor(context,-91,LumoApi(transport=transport),"test",scope,queue) { error("auth") }
        val photos = List(2) { i -> files.importStream(sample().inputStream()).copy(gps=Point(30.0+i,120.0)) }
        val draft = Draft(text="河边的晚风",photos=photos)
        try {
            files.save(draft)
            compose.runOnIdle { editor.open() }
            compose.setContent { LumoTheme { EditorPage(editor,MediaActions({}, {}, {})) } }
            compose.waitUntil(8000) { editor.loaded && editor.draft.place?.photoKey == photos.first().key }
            val strip = compose.onNodeWithTag("draft-order")
            strip.performTouchInput { down(androidx.compose.ui.geometry.Offset(48.dp.toPx(),center.y)) }
            compose.mainClock.advanceTimeBy(850)
            compose.onNodeWithText("移至第 1 张").assertExists()
            strip.performTouchInput { repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(11.dp.toPx(),0f),20) } }
            compose.onNodeWithText("移至第 2 张").assertExists()
            strip.performTouchInput { up() }
            compose.waitForIdle()
            assertEquals(photos.reversed(),editor.draft.photos)
            assertEquals(photos.last().key,editor.draft.place?.photoKey)
            compose.onNodeWithText("😌 平静").performClick()
            compose.onNodeWithText("草稿箱").performClick()
            compose.onNodeWithText("保存并新建").performClick()
            compose.waitUntil(8000) { editor.draft.key != draft.key }
            assertEquals("calm",files.loadBook().second.single().mood)
            compose.onNodeWithContentDescription("记录正文").performTextInput("早晨的茶")
            compose.onNodeWithText("草稿箱 · 1").performClick()
            compose.onNodeWithText("河边的晚风").performClick()
            compose.waitUntil(8000) { editor.draft.key == draft.key }
            assertEquals("早晨的茶",files.loadBook().second.single().text)
            assertEquals(photos.reversed(),files.load().photos)
            compose.onNodeWithText("草稿箱 · 1").performClick()
            compose.onNodeWithText("删除").performClick()
            compose.onNodeWithText("确认删除").performClick()
            compose.waitUntil(8000) { editor.shelf.isEmpty() }
            assertTrue(photos.all { it.file(files.dir).isFile })
            assertEquals(draft.key,files.load().key)
            preview("draft33")
        } finally {
            compose.runOnIdle { editor.close() }
            scope.cancel()
            files.clear(draft)
        }
    }

    @Test fun groupPreviewKeepsShelfAndFiles() {
        val editor = Editor(context,-91,LumoApi(transport=transport),"test",scope,queue) { error("auth") }
        val photos = List(2) { i -> files.importStream(sample().inputStream()).copy(
            taken=java.time.LocalDateTime.of(2026,12,i+1,12,0)) }
        val original = Draft(text="旅行",photos=photos)
        val parked = Draft(text="已有的草稿")
        try {
            files.save(original,listOf(parked))
            compose.runOnIdle { editor.open() }
            compose.setContent { LumoTheme { EditorPage(editor,MediaActions({}, {}, {})) } }
            compose.waitUntil(8000) { editor.loaded }
            compose.onNodeWithText("智能整理 · 分成多份草稿").performScrollTo().performClick()
            compose.onNodeWithText("分为 2 份草稿").performClick()
            compose.waitUntil(8000) { editor.shelf.size == 2 && !editor.switching }
            val reopened = DraftFiles(context,-91,true).loadBook()
            assertEquals(original.key,reopened.first.key)
            assertEquals("旅行",reopened.first.text)
            assertEquals(parked,reopened.second.last())
            assertEquals(photos,reopened.first.photos + reopened.second.first().photos)
            assertTrue(photos.all { it.file(files.dir).exists() })
        } finally { compose.runOnIdle { editor.close() }; files.clear(original) }
    }

    @Test fun clearingActiveDraftPreservesOtherDraftOnDisk() {
        val active = Draft(text="当前")
        val parked = Draft(text="稍后继续",photos=listOf(files.importStream(sample().inputStream())))
        try {
            files.save(active,listOf(parked))
            files.clear(active,listOf(parked))
            val reopened = DraftFiles(context,-91,true).loadBook()
            assertFalse(reopened.first.hasChanges)
            assertEquals(parked,reopened.second.single())
            assertTrue(parked.photos.single().file(files.dir).exists())
        } finally { files.clear(parked) }
    }

    @Test fun draftPreviewKeepsOrderUntilConfirmed() {
        val editor = Editor(context, -91, LumoApi(transport = transport), "test", scope, queue) { error("auth") }
        val photos = List(2) { files.importStream(sample().inputStream()) }
        val draft = Draft(text = "晚风", photos = photos)
        try {
            files.save(draft)
            compose.runOnIdle { editor.open() }
            compose.setContent { LumoTheme { EditorPage(editor, MediaActions({}, {}, {})) } }
            compose.waitUntil(6000) { editor.loaded }
            compose.onNodeWithContentDescription("已选照片 1").performClick()
            compose.onNodeWithContentDescription("草稿大图 1").performTouchInput { doubleClick() }
            compose.onNodeWithText("恢复大小").performClick()
            compose.onNodeWithContentDescription("草稿大图 1").performTouchInput { swipeLeft() }
            compose.onNodeWithText("2 / 2").assertIsDisplayed()
            compose.onNodeWithText("关闭").performClick()
            assertEquals(photos, editor.draft.photos)
            compose.onNodeWithContentDescription("已选照片 2").performClick()
            compose.onNodeWithText("设为首图").performClick()
            assertEquals(photos.reversed(), editor.draft.photos)
            compose.onNodeWithContentDescription("移除第 1 张").performClick()
            compose.onNodeWithText("取消").performClick()
            assertEquals(photos.reversed(), editor.draft.photos)
            compose.onNodeWithContentDescription("移除第 1 张").performClick()
            compose.onNodeWithText("确认移除").performClick()
            assertEquals(photos.take(1), editor.draft.photos)
            assertEquals("晚风", editor.draft.text)
        } finally {
            compose.runOnIdle { editor.close() }
            scope.cancel()
            files.clear(draft)
        }
    }

    @Test fun sharingRequiresConfirmationAndPreservesExistingDraft() {
        val editor = Editor(context, -91, LumoApi(transport = transport), "test", scope, queue) { error("auth") }
        val image = sample().copyTo(context.cacheDir.resolve("camera").apply { mkdirs() }.resolve("shared.jpg"), overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", image)
        val note = Draft(text = "原有文字")
        files.save(note)
        val incoming = androidx.compose.runtime.mutableStateOf<Incoming?>(Incoming(listOf(uri),-91L))
        try {
            compose.setContent { LumoTheme {
                incoming.value?.let { IncomingPrompt(it, "测试", editor) { incoming.value = null } }
            } }
            compose.onNodeWithText("取消").performClick()
            assertEquals(note, files.load())
            assertFalse(editor.visible)
            compose.runOnIdle { incoming.value = Incoming(listOf(uri), -91L) }
            compose.onNodeWithText("添加到草稿").performClick()
            compose.waitUntil(8000) { editor.loaded && !editor.importing && editor.draft.photos.size == 1 }
            assertEquals(note.text, editor.draft.text)
            assertFalse(calls.contains("/api/entries"))
        } finally {
            compose.runOnIdle { editor.close() }
            scope.cancel()
            files.clear(editor.draft)
            image.delete()
        }
    }

    @Test fun photoDraftIsPrivateAndRestorable() {
        val draft = Draft(text = "只在本机", photos = listOf(files.importStream(sample().inputStream())))
        try {
            files.save(draft)
            assertEquals(draft, DraftFiles(context, -91, true).load())
            assertTrue(DraftFiles(context, -92, true).load().text.isEmpty())
            assertTrue(draft.photos[0].file(files.dir).exists())
        } finally { files.clear(draft) }
        assertFalse(draft.photos[0].file(files.dir).exists())
    }

    @Test fun externalInputs() {
        val editor = Editor(context, -92, LumoApi(transport = transport), "test", scope) { error("auth") }
        val staging = context.cacheDir.resolve("camera").apply { mkdirs() }
        val image = staging.resolve("test-file.jpg")
        try {
            compose.runOnIdle { editor.open() }
            compose.setContent {
                val actions = rememberMediaActions(editor) {
                    check(it.owner == editor.user)
                    if (it.location == true) editor.locate()
                    else editor.importPhotos(it.selected, it.camera)
                }
                LumoTheme { EditorPage(editor, actions) }
            }
            compose.waitUntil(8000) { editor.loaded }
            compose.onNodeWithContentDescription("记录正文").performTextInput("保留文字")
            if (InstrumentationRegistry.getArguments().getString("external") == "yes") {
                compose.onNodeWithText("拍照").performClick()
                compose.waitUntil(180000) { editor.draft.photos.isNotEmpty() }
                compose.onNodeWithText("选照片").performClick()
                compose.onNodeWithText("系统相册").performClick()
                compose.waitUntil(180000) { editor.draft.photos.size >= 2 }
                compose.onNodeWithText("用当前位置").performScrollTo().performClick()
                compose.waitUntil(60000) { editor.draft.place?.photoKey == null && editor.draft.place != null }
            } else {
                sample().copyTo(image, overwrite = true)
                val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", image)
                compose.runOnIdle { editor.importPhotos(listOf(uri, uri)) }
                compose.waitUntil(10000) { editor.draft.photos.size == 2 && !editor.importing }
            }
            assertEquals("保留文字", editor.draft.text)
            assertEquals(2, editor.draft.photos.map { it.key }.toSet().size)
            compose.runOnIdle { editor.discard() }
            compose.waitUntil(8000) { !editor.visible }
        } finally {
            image.delete()
            compose.runOnIdle { editor.close() }
            scope.cancel()
        }
    }

    @Test fun interruptRestoreAndRetryOnlySecondPhoto() {
        val attempts = CopyOnWriteArrayList<String>()
        val flaky = transport.newBuilder().apply {
            interceptors().add(0, Interceptor { chain ->
                val request = chain.request()
                if (request.url.encodedPath.endsWith("/media")) {
                    attempts.add(requireNotNull(request.header("Idempotency-Key")))
                    if (attempts.size == 2) throw java.io.IOException("simulated disconnect")
                }
                chain.proceed(request)
            })
        }.build()
        val api = LumoApi(transport = flaky)
        val first = Editor(context, -91, api, "test", scope, queue) { error("auth") }
        val staging = context.cacheDir.resolve("camera").apply { mkdirs() }
        val image = sample().copyTo(staging.resolve("resume.jpg"), overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", image)
        try {
            compose.runOnIdle { first.open() }
            compose.waitUntil(5000) { first.loaded }
            compose.runOnIdle { first.importPhotos(listOf(uri, uri)) }
            compose.waitUntil(8000) { first.draft.photos.size == 2 && !first.importing }
            compose.runOnIdle { first.send(); first.send() }
            compose.waitUntil(8000) { !first.sending && first.published == 1 }
            val row = dao.all(-91).single()
            assertEquals(Phase.RETRY, runBlocking { queue.deliver(row.id, api, "test", { true }) {} })
            assertEquals(1, dao.all(-91).single().draft().uploaded)
            compose.runOnIdle { first.close() }
            val reopened = Outbox(context, -91, dao) { _, _, _ -> }
            assertNull(runBlocking { reopened.deliver(row.id, api, "test", { true }) {} })
            assertTrue(dao.all(-91).isEmpty())
            assertTrue(row.draft().photos.none { it.file(queue.directory).exists() })
            assertEquals(1, calls.count { it == "/api/entries" })
            assertEquals(3, attempts.size)
            assertNotEquals(attempts[0], attempts[1])
            assertEquals(attempts[1], attempts[2])
        } finally {
            image.delete()
            compose.runOnIdle { first.close() }
            scope.cancel()
        }
    }

    @Test fun appendPhotosNeverCreatesAnEntry() {
        val image = sample().copyTo(context.cacheDir.resolve("camera").apply { mkdirs() }.resolve("append.jpg"), overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", image)
        val entry = parseEntry(JSONObject("""{"id":42,"content":"已有记录","happened_at":"2026-12-16T08:00:00","happened_tz_offset":480,"media":[]}""")).entry
        try {
            runBlocking {
                queue.append(entry, listOf(uri,uri))
                val pending = dao.all(-91).single()
                assertEquals(42L,pending.draft().entryId)
                assertEquals(1,pending.draft().photos.size)
                assertNull(queue.deliver(pending.id,LumoApi(transport=transport),"fixture",{true}) {})
            }
            assertEquals(listOf("/api/auth/me","/api/entries/42/media","/api/entries/42"),calls)
        } finally { image.delete() }
    }

    @Test fun writeWithPhotoAndMood() {
        val api = LumoApi(transport = transport)
        val editor = Editor(context, -91, api, "test", scope, queue) { error("auth") }
        val photo = sample()
        try {
            compose.runOnIdle { editor.open() }
            compose.setContent {
                LumoTheme {
                    EditorPage(editor, MediaActions(
                        { editor.importPhotos(emptyList(), photo) }, {}, { editor.select(Place(Point(1.0, 2.0))) }
                    ))
                }
            }
            compose.waitUntil(5000) { editor.loaded }
            compose.onNodeWithText("发布").assertIsNotEnabled()
            compose.onNodeWithContentDescription("记录正文").performTextInput("傍晚在湖边散步。")
            compose.onNodeWithText("选心情").performClick()
            compose.onNodeWithText("🌿 放松").performClick()
            compose.onNodeWithText("拍照").performClick()
            compose.waitUntil(6000) { editor.draft.place?.label == "湖边公园" }
            assertNull(editor.draft.time)
            assertEquals("relaxed", editor.draft.mood)
            compose.onNodeWithText("用拍摄时间", substring = true).performScrollTo().performClick()
            compose.onNodeWithText("照片 1 的位置 · 湖边公园").performScrollTo().assertIsDisplayed()
            preview("editor")
            compose.onNodeWithText("发布").performClick()
            compose.waitUntil(8000) { editor.published == 1 }
            val pending = dao.all(-91).single()
            assertNull(runBlocking { queue.deliver(pending.id, api, "test", { true }) {} })
            val posted = JSONObject(body)
            assertEquals("傍晚在湖边散步。", posted.getString("content"))
            assertEquals(30.2, posted.getDouble("lat"), 0.00001)
            assertEquals("2026-11-20T16:30", posted.getString("happened_at"))
            assertEquals(listOf("/api/settings","/api/geo/reverse","/api/auth/me","/api/entries","/api/entries/42/media","/api/entries/42"), calls)
            assertFalse(files.load().hasChanges)
        } finally {
            compose.runOnIdle { editor.close() }
            scope.cancel()
        }
    }
}
