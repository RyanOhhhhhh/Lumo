package cn.liuguang.nativeapp

import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PhotoGroupsTest {
    private val now = LocalDateTime.of(2026,12,1,10,0)
    private fun photo(day: Long, lat: Double?) = Attachment(UUID.randomUUID().toString(),"image/jpeg",
        lat?.let { Point(it,120.0) },now.plusDays(day))
    private val a = photo(0,30.0)
    private val b = photo(1,30.0)
    private val c = photo(0,30.01).copy(taken=now.minusHours(1))
    private val d = photo(0,null)
    private val e = photo(0,31.0)
    private val f = photo(0,null).copy(taken=null)
    private val photos = listOf(a,b,c,d,e,f)

    @Test fun dateAndDistance() {
        assertEquals(listOf(listOf(a,c,d,e),listOf(b),listOf(f)),groupPhotos(photos,false))
        assertEquals(listOf(listOf(a,c),listOf(b),listOf(d),listOf(e),listOf(f)),groupPhotos(photos,true))
    }
    @Test fun manualGroupsAndOwnership() {
        val groups = groupPhotos(photos,false).movePhoto(b,0,photos)
        assertEquals(listOf(a,b,c,d,e),groups.first())
        val original = Draft(text="旅行",mood="happy",photos=photos)
        val split = original.divided(groups.movePhoto(a,2,photos),true)
        assertEquals(original.key,split.first().key)
        assertEquals("旅行",split.first().text)
        assertTrue(split.drop(1).all { it.text.isEmpty() && it.mood == null })
        assertEquals(now.minusHours(1),split.first().time)
        assertEquals(b.key,split.first().place?.photoKey)
        assertNull(split[1].time)
        assertEquals(photos.toSet(),split.flatMap { it.photos }.toSet())
        assertEquals(split.size,split.map { it.key }.distinct().size)
        assertEquals(split,split.map { Draft.decode(it.encode()) })
    }
    @Test fun privacyAndManualOverrides() {
        val groups = groupPhotos(photos,false)
        val draft = Draft(time=now.plusYears(1),photos=photos,skipPhotoLocation=true)
        val parts = draft.divided(groups,false)
        assertEquals(draft.time,parts.first().time)
        assertTrue(parts.drop(1).all { it.time == null })
        assertTrue(parts.all { it.place == null && it.skipPhotoLocation })
        val pin = Place(requireNotNull(b.gps),b.key,manual=true)
        val picked = draft.copy(place=pin,skipPhotoLocation=false).divided(groups,true)
        assertEquals(pin,picked[1].place)
        assertEquals(a.key,picked[0].place?.photoKey)
    }
    @Test fun invalidSplitsRejected() {
        val draft = Draft(photos=listOf(a,b))
        assertTrue(runCatching { draft.divided(listOf(listOf(a),listOf(a)),true) }.isFailure)
        assertTrue(runCatching { draft.start().divided(listOf(listOf(a),listOf(b)),true) }.isFailure)
    }
    @Test fun duplicatesIncludeLiveTail() = runBlocking {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            a.file(dir).writeText("imageClipA")
            b.file(dir).writeText("imageClipB")
            c.file(dir).writeText("imageClipA")
            assertEquals(setOf(a.key,c.key),duplicatePhotos(listOf(a,b,c),dir))
        } finally { listOf(a,b,c).forEach { it.file(dir).delete() }; dir.delete() }
    }
}
