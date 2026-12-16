package cn.liuguang.nativeapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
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
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = CopyOnWriteArrayList<String>()
    private var body = ""
    private val transport = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        calls.add(path)
        val json = when (path) {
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
        fun create() = Editor(context, -94, LumoApi(transport = flaky), "test", scope) { error("auth") }
        val first = create()
        val second = create()
        val staging = context.cacheDir.resolve("camera").apply { mkdirs() }
        val image = sample().copyTo(staging.resolve("resume.jpg"), overwrite = true)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".camera", image)
        try {
            compose.runOnIdle { first.open() }
            compose.waitUntil(5000) { first.loaded }
            compose.runOnIdle { first.importPhotos(listOf(uri, uri)) }
            compose.waitUntil(8000) { first.draft.photos.size == 2 && !first.importing }
            compose.runOnIdle { first.send(); first.send() }
            compose.waitUntil(8000) { !first.sending && first.draft.uploaded == 1 }
            compose.runOnIdle { first.close(); second.open() }
            compose.waitUntil(5000) { second.loaded }
            assertEquals(first.draft, second.draft)
            compose.runOnIdle { second.send() }
            compose.waitUntil(8000) { second.published == 1 }
            assertEquals(1, calls.count { it == "/api/entries" })
            assertEquals(3, attempts.size)
            assertNotEquals(attempts[0], attempts[1])
            assertEquals(attempts[1], attempts[2])
        } finally {
            image.delete()
            compose.runOnIdle { first.close(); second.close() }
            scope.cancel()
        }
    }

    @Test fun writeWithPhotoAndMood() {
        val editor = Editor(context, -91, LumoApi(transport = transport), "test", scope) { error("auth") }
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
            compose.onNodeWithText("照片位置 · 湖边公园").performScrollTo().assertIsDisplayed()
            preview("editor")
            compose.onNodeWithText("发布").performClick()
            compose.waitUntil(8000) { editor.published == 1 }
            val posted = JSONObject(body)
            assertEquals("傍晚在湖边散步。", posted.getString("content"))
            assertEquals(30.2, posted.getDouble("lat"), 0.00001)
            assertEquals("2026-11-20T16:30", posted.getString("happened_at"))
            assertEquals(listOf("/api/settings","/api/geo/reverse","/api/entries","/api/entries/42/media"), calls)
            assertFalse(files.load().hasChanges)
        } finally {
            compose.runOnIdle { editor.close() }
            scope.cancel()
        }
    }
}
