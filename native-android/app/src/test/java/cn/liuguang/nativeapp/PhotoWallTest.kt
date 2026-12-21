package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.time.YearMonth

class PhotoWallTest {
    private val story = Story(1,"晚风","2026-11-30T23:59:00",480,null,null,0,null,null)
    private val first = Entry(story,listOf(Photo(3,1,0,1,1),Photo(4,1,1,1,1)))
    private val other = Entry(story.copy(id=2,happenedAt="2025-11-10T10:00:00"),listOf(Photo(7,2,0,1,1)))
    private val dec = YearMonth.of(2026,12)
    private val nov = YearMonth.of(2025,11)

    @Test fun jumpAccountsForCollapsedMonthsAndRecordTimezone() {
        val all = wallMonths(listOf(first,other),null,null)
        assertEquals(listOf(dec,nov),all.keys.toList())
        assertEquals(4,monthIndex(all,emptyList(),nov))
        assertEquals(2,monthIndex(all,listOf(dec.toString()),nov))
    }

    @Test fun intersectionOnlyShowsMatchingVisiblePhotos() {
        val stars = setOf("1-4","2-7","3-9")
        val filtered = wallMonths(listOf(first,other),stars,setOf("1-3","1-4","3-9"))
        assertEquals(listOf(first.photos.last()),filtered.getValue(dec).single().photos)
        assertEquals(1,filtered.size)
        assertEquals(2,first.photos.size)
        assertTrue(wallMonths(listOf(first),emptySet(),null).isEmpty())
    }
}
