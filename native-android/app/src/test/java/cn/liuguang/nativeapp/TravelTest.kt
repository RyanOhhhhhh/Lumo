package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class TravelTest {
    private fun row(id:Long,date:String,lat:Double?) = Entry(
        Story(id,"",date+"T01:00:00",480,"湖边",null,0,lat,120.0),
        listOf(Photo(id,id,0,10,10),Photo(id+100,id,1,10,10)))
    private val a=row(1,"2025-12-31",30.0)
    private val b=row(2,"2026-01-01",30.1)
    private val c=row(3,"2026-01-05",30.2)
    private val d=row(4,"2026-01-06",42.0)
    private val e=row(5,"2026-01-07",42.1)
    private val missing=row(6,"2026-01-01",null)
    @Test fun recommendationsUseOnlyPhotoStopsAndBreakAtGapsAndJumps() {
        assertEquals(listOf(listOf(d,e),listOf(a,b)),suggestedTrips(listOf(e,a,d,missing,b,c)))
        assertTrue(suggestedTrips(listOf(a,b.copy(photos=emptyList()))).isEmpty())
        assertTrue(suggestedTrips(listOf(a,b.copy(story=b.story.copy(lat=30.001)))).isEmpty())
    }
    @Test fun manualSelectionAndSplitPreserveIndividualPhotos() {
        val keys=setOf("1-101","2-2","6-6","4-999")
        val rows=travelEntries(listOf(missing,b,a,d),keys)
        assertEquals(listOf(1L,2L,6L),rows.map { it.story.id })
        assertEquals(listOf(101L,2L,6L),rows.flatMap { it.photos }.map { it.id })
        assertEquals(listOf(1,2),tripSections(rows,setOf(2L)).map { it.size })
        assertEquals(rows,tripSections(rows,emptySet()).single())
        assertTrue(tripSections(emptyList(),emptySet()).isEmpty())
    }
    @Test fun storyCrossesYearsAndRespectsVisiblePhotosAndFavorites() {
        val book=Book(2025,photosOnly=true,travel=setOf("1-101","2-2","3-3"))
        fun leaves()=memoryLeaves(listOf(a,b),book,emptyMap(),setOf("2-2")).map { it.photo?.id }
        assertEquals(listOf(101L,2L),leaves())
        book.favoritesOnly=true
        assertEquals(listOf(2L),leaves())
    }
}
