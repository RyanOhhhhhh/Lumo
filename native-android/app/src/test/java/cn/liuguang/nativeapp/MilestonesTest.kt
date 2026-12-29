package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class MilestonesTest {
    private fun row(id: Long, date: String, place: String? = null) = Entry(
        Story(id,"日子$id",date,480,place,null,0,null,null),emptyList())
    private val old = row(1,"2024-01-01T10:00:00")
    private val next = row(2,"2024-12-31T19:00:00","杭州")
    private val last = row(3,"2024-12-31T20:00:00")
    private val items = listOf(old,next,last)
    private val marks = mapOf(1L to Marks(tags=listOf(MILESTONE,"旅行")),2L to Marks(starred=true),
        3L to Marks(tags=listOf(MILESTONE)),4L to Marks(tags=listOf(MILESTONE)))

    @Test fun visibleOnlyAndLocalYears() {
        val years = milestoneYears(items,marks)
        assertEquals(listOf(2025,2024),years.keys.toList())
        assertEquals(listOf(last,old),years.values.flatten())
        assertEquals(listOf(old),milestoneYears(items,marks,"旅行").values.flatten())
        assertTrue(milestoneYears(emptyList(),marks).isEmpty())
    }

    @Test fun searchExcludesExistingAndMatchesDateTitlePlaceAndTags() {
        assertEquals(listOf(next),milestoneCandidates(items,marks,"杭州"))
        assertEquals(listOf(next),milestoneCandidates(items,marks,"日子2"))
        assertEquals(listOf(next),milestoneCandidates(items,marks,"2025-01-01"))
        assertEquals(listOf(old),milestoneCandidates(items,mapOf(1L to Marks(tags=listOf("毕业"))),"毕业"))
        assertTrue(milestoneCandidates(items,marks,"日子1").isEmpty())
    }

    @Test fun chronologicalAndNoImplicitFavorites() {
        assertTrue(milestoneYears(listOf(next),marks).isEmpty())
        val all = marks + (2L to Marks(tags=listOf(MILESTONE)))
        assertEquals(listOf(last,next),milestoneYears(items,all)[2025])
    }
}
