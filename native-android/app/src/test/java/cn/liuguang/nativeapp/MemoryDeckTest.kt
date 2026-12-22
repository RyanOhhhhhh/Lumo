package cn.liuguang.nativeapp

import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class MemoryDeckTest {
    @Test fun roundsOnlyRepeatWhenEveryRecordWasSeen() {
        val deck = MemoryDeck()
        val ids = (1L..16L).toList()
        var current: Long? = null
        repeat(5) {
            val picks = List(ids.size) {
                val next = deck.next(ids,current)
                assertNotEquals(current,next)
                current = next
                next
            }
            assertEquals(ids.toSet(),picks.toSet())
        }
        assertEquals(20L,deck.next(listOf(20L),current))
        assertNull(deck.next(emptyList(),20L))
    }

    private fun entry(id: Long,time: String) = Entry(
        Story(id,"",time,480,"桥边",null,0,30.0,120.0),listOf(Photo(id,id,0,20,20))
    )

    @Test fun leapDayUsesLocalDateAndExcludesFutureRecords() {
        val old = entry(1,"2020-02-28T18:30:00")
        val recent = entry(2,"2024-02-29T04:00:00")
        val rows = listOf(old,recent,entry(3,"2028-02-29T00:00:00"),entry(4,"2024-02-29T18:00:00"))
        assertEquals(listOf(recent,old),rows.sameDayHistory(LocalDate.of(2020,2,29),LocalDate.of(2026,1,1)))
    }

    @Test fun photoFootprintsGroupByLocalDayAndExcludeTextOnlyEntries() {
        val morning = entry(1,"2025-12-31T20:00:00")
        val evening = entry(2,"2026-01-01T12:00:00")
        val hidden = entry(3,"2025-12-31T01:00:00").copy(photos=emptyList())
        val days = listOf(morning,hidden,evening).mapNotNull { it.pin() }.reviewDays()
        assertEquals(setOf(LocalDate.of(2026,1,1)),days.keys)
        assertEquals(listOf(evening,morning),days.values.single().map { it.entry })
    }
}
