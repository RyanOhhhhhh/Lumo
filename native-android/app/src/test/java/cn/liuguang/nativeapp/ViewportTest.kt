package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ViewportTest {
    @Test fun panRetainsOverlappingTileKeys() {
        val start = Frame(.5,.5,10.0)
        val before = start.tiles(400.0,800.0,2f)
        val after = start.copy(x=.5+128/start.world).tiles(400.0,800.0,2f)
        assertEquals(before.size, after.size)
        assertEquals(before.size * 3 / 4, before.intersect(after.toSet()).size)
        assertTrue(before.all { it.z == 11 })
    }

    @Test fun zoomAndWorldEdgesKeepKeysValid() {
        for (z in listOf(1.0, 12.5, 18.0)) {
            val tiles = Frame(0.0,1.0,z).tiles(390.0,844.0,3f)
            assertTrue(tiles.isNotEmpty())
            assertEquals(tiles.size,tiles.distinct().size)
            assertTrue(tiles.all { it.z <= 18 && it.x in 0 until it.count && it.y in 0 until it.count })
        }
    }
}
