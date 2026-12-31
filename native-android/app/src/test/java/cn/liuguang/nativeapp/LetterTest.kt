package cn.liuguang.nativeapp

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class LetterTest {
    val today=LocalDate.of(2028,2,28)
    private val letter=Letter(today,today.plusDays(1),"你好",listOf("1-2"))
    @Test fun openingDay() {
        assertFalse(letter.ready(today))
        assertTrue(letter.ready(LocalDate.of(2028,2,29)))
        assertTrue(letter.ready(today.plusDays(2)))
        assertTrue(runCatching { letter.copy(due=today) }.isFailure)
    }
    @Test fun restoreIsIdempotent() {
        val read=letter.copy(read=true)
        assertEquals(listOf(read),mergeLetters(listOf(read),listOf(letter,letter)))
        assertTrue(runCatching { mergeLetters(listOf(letter),listOf(letter.copy(body="变更"))) }.isFailure)
    }
    @Test fun portableArchive() {
        val data="你好，未来".toByteArray()
        val pass="test-letters-123"
        val bytes=LetterArchive.pack(data,pass)
        assertArrayEquals(data,LetterArchive.unpack(bytes,pass))
        assertTrue(runCatching { LetterArchive.unpack(bytes,pass+"1") }.isFailure)
        assertTrue(runCatching { LetterArchive.unpack(bytes.dropLast(1).toByteArray(),pass) }.isFailure)
    }
}
