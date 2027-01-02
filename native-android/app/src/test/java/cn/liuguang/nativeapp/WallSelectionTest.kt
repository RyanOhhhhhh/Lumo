package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class WallSelectionTest {
    private fun photo(id:Int,story:Long=1L)=Photo(id.toLong(),story,0,20,20)
    @Test fun preserveOrderAndFilter() {
        val selected=listOf(photo(6,2),photo(3))
        val visible=listOf(photo(1),photo(3),photo(4),photo(5,2))
        val result=completeWallSelection(selected,visible)
        assertEquals(selected+listOf(photo(1),photo(4)),result)
        assertEquals(result,completeWallSelection(requireNotNull(result),visible))
        assertEquals(emptyList<Photo>(),completeWallSelection(emptyList(),visible))
    }
    @Test fun limitIsAtomic() {
        val existing=(1..19).map { photo(it) }
        assertEquals(20,completeWallSelection(existing,listOf(photo(20)))?.size)
        assertNull(completeWallSelection(existing,listOf(photo(20),photo(21))))
        assertEquals(19,existing.size)
    }
}
