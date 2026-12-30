package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ReplayTest {
    private fun stop(id: Int, hour: Int=8, offset: Int=480): Pin {
        val time="2026-12-01T${hour.toString().padStart(2,'0')}:00:00"
        val key=id.toLong()
        return requireNotNull(Entry(Story(key,"",time,offset,null,null,0,30.0,120.0),
            listOf(Photo(key,key,0,10,10))).pin())
    }

    @Test fun timeOrderIgnoresTimeZoneAndTiesAreStable() {
        val rows=ReplayCursor(listOf(stop(4,10,-360),stop(3,9,480),stop(2,9,480)))
        assertEquals(listOf(2L,3L,4L),rows.stops.map { it.entry.story.id })
        assertEquals(15.0,rows.targetFrame().zoom,0.0)
    }

    @Test fun nearbyVisitOrderAndRange() {
        val anchor=stop(1)
        fun other(id: Int, lat: Double): Pin {
            val e=stop(id,7).entry
            return requireNotNull(e.copy(story=e.story.copy(lat=lat)).pin())
        }
        assertEquals(listOf(2L,1L),nearbyVisits(anchor,listOf(anchor,other(2,30.001),other(3,30.002))).map { it.photo.id })
    }

    @Test fun controlsAndRestart() {
        val cursor=ReplayCursor(listOf(stop(1),stop(2),stop(3)))
        cursor.advance()
        assertTrue(cursor.automatic)
        cursor.manual()
        assertFalse(cursor.following)
        cursor.advance()
        assertEquals(1,cursor.index)
        cursor.toggle()
        assertTrue(cursor.following)
        cursor.advance()
        assertTrue(cursor.last)
        assertFalse(cursor.playing)
        cursor.toggle()
        assertEquals(0,cursor.index)
        assertTrue(cursor.playing)
        assertEquals(listOf(2,4,1),List(3) { cursor.faster(); cursor.speed })
    }

    @Test fun seekBoundsAndTrail() {
        val cursor=ReplayCursor((1..100).map { stop(it) })
        cursor.seek(102)
        assertEquals(99,cursor.index)
        assertFalse(cursor.automatic)
        assertEquals(24,cursor.trail().size)
        assertEquals(77L,cursor.trail().first().entry.story.id)
        cursor.seek(-2)
        assertEquals(listOf(cursor.current),cursor.trail())
        assertFalse(cursor.playing)
    }
}
