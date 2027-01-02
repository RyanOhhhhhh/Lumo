package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class StudioTest {
    @Test fun labels() {
        assertEquals("猫",subjectOf(listOf("Cat","Pet")))
        assertEquals("狗",subjectOf(listOf("Puppy")))
        assertEquals("人物",subjectOf(listOf("Smile")))
        assertEquals("其他",subjectOf(emptyList()))
    }
    @Test fun dateRange() {
        fun row(i:Int):Entry {
            val id=i.toLong()
            return Entry(Story(id,"","2026-01-0${i}T12:00:00",480,null,null,0,null,null),listOf(Photo(id,id,0,100,100)))
        }
        val start=LocalDate.of(2026,1,2)
        assertEquals(listOf(2L,3L),filmPhotos(listOf(row(3),row(1),row(2)),start,start.plusDays(1)).map {it.id})
    }
    @Test fun soundBounds() {
        assertTrue(runCatching {Voice(sound=ByteArray(3))}.isFailure)
        assertTrue(runCatching {Voice(sound=ByteArray(1920002))}.isFailure)
        assertTrue(runCatching {Voice(id="../invalid")}.isFailure)
    }
}
