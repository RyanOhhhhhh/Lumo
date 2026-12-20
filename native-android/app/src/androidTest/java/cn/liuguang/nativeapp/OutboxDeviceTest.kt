package cn.liuguang.nativeapp

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class OutboxDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun persistedQueueIsIsolatedAndWrongUserCannotPost() {
        val name = "test-queue-" + java.util.UUID.randomUUID()
        fun open() = Room.databaseBuilder(context, OutboxDb::class.java, name).build()
        val draft = Draft(text = "出门散步")
        var db = open()
        try {
            val queue = Outbox(context, -101, db.pending()) { _, _, _ -> }
            runBlocking {
                queue.enqueue(draft, context.cacheDir)
                queue.enqueue(draft, context.cacheDir)
                queue.enqueue(Draft(text = "喝了杯茶"), context.cacheDir)
            }
            db.close()
            db = open()
            val dao = db.pending()
            assertEquals(2, dao.all(-101).size)
            assertTrue(dao.all(-102).isEmpty())
            val original = requireNotNull(dao.find(-101, draft.key))
            val scheduled = mutableListOf<String>()
            val batch = Outbox(context,-101,dao) { _, id, replace ->
                assertTrue(replace)
                scheduled.add(id)
            }
            dao.update(original.copy(phase=Phase.RETRY))
            runBlocking { batch.retryInterrupted(); batch.retryInterrupted() }
            assertEquals(listOf(draft.key),scheduled)
            assertEquals(Phase.WAITING,dao.find(-101,draft.key)?.phase)
            val saved = requireNotNull(dao.find(-101, draft.key)).draft()
            assertNotNull(saved.time)
            assertTrue(saved.started)
            val requests = mutableListOf<String>()
            val api = LumoApi(transport = OkHttpClient.Builder().addInterceptor {
                requests.add(it.request().url.encodedPath)
                Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"id":-102,"nickname":"另一位","is_active":true}""".toResponseBody()).build()
            }.build())
            val resumed = Outbox(context, -101, dao) { _, _, _ -> }
            runBlocking {
                assertEquals(Phase.SIGN_IN, resumed.deliver(draft.key, api, "test", { false }) {})
                assertTrue(requests.isEmpty())
                resumed.resume()
                assertEquals(Phase.WAITING, dao.find(-101, draft.key)?.phase)
                assertEquals(Phase.SIGN_IN, resumed.deliver(draft.key, api, "test", { true }) {})
                assertEquals(listOf("/api/auth/me"), requests)
                assertEquals(1, dao.claim(-101, draft.key))
                resumed.retry(draft.key)
                resumed.discard(draft.key)
                assertEquals(Phase.SENDING, dao.find(-101, draft.key)?.phase)
            }
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }

    @Test fun realWorkerPausesWhenSignedOut() {
        assumeTrue(TokenStore(context).read() == null)
        val owner = Long.MAX_VALUE
        val draft = Draft(text = "后台调度测试")
        val queue = Outbox(context, owner)
        val dao = OutboxDb.get(context).pending()
        val work = WorkManager.getInstance(context)
        val name = "lumo-$owner-${draft.key}"
        runBlocking {
            try {
                queue.enqueue(draft, context.cacheDir)
                // Run this optional check only on an isolated emulator started without a network.
                if (InstrumentationRegistry.getArguments().getString("reconnect") == "yes") {
                    delay(3000)
                    assertEquals(Phase.WAITING, dao.find(owner, draft.key)?.phase)
                    assertEquals(androidx.work.WorkInfo.State.ENQUEUED, work.getWorkInfosForUniqueWork(name).get().single().state)
                    android.util.Log.i("LumoReconnect", "Waiting for network")
                }
                withTimeout(30000) {
                    while (dao.find(owner, draft.key)?.phase != Phase.SIGN_IN) delay(100)
                }
                assertEquals(draft.text, dao.find(owner, draft.key)?.draft()?.text)
            } finally {
                work.cancelUniqueWork(name).result.get()
                queue.discard(draft.key)
            }
        }
    }
}
