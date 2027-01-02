package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ViewportTest {
    private fun pin(i:Int,x:Double,y:Double):Pin {
        val id=i.toLong()
        return Pin(Entry(Story(id,"","2026-12-01T10:00:00",480,null,null,0,30.0,120.0),
            listOf(Photo(id,id,0,10,10))),x,y)
    }

    @Test fun tenThousandPinsKeepOriginalOrderAndCoverage() {
        val random=kotlin.random.Random(68)
        val pins=List(10000) { i -> pin(i,random.nextDouble(),random.nextDouble()) }
        val index=PinIndex(pins)
        val w=390.0
        val h=844.0
        for(z in listOf(1.0,4.5,7.0,10.0,17.5)) {
            val frame=Frame(pins[321].x,pins[321].y,z)
            val window=frame.markerWindow()
            val expected=groups(pins,window,w+128,h+128)
            val actual=index.clusters(window,w,h)
            assertEquals(expected,actual)
            val ids=actual.flatten().map { it.entry.story.id }.toSet()
            assertTrue(groups(pins,frame,w,h).flatten().all { it.entry.story.id in ids })
            if(z>=10) assertTrue(index.candidates(window,w+128,h+128).size<100)
        }
    }

    @Test fun smallPansReuseGroupAndDoNotMoveCover() {
        val start=Frame(.5,.5,11.0).markerWindow()
        val pins=listOf(pin(1,start.x,start.y),pin(2,start.x+35/start.world,start.y))
        val shifted=start.copy(x=start.x+32/start.world)
        assertEquals(start,shifted.markerWindow())
        assertEquals(listOf(pins),groups(pins,shifted,400.0,600.0))
    }

    @Test fun tileHysteresisAvoidsBounce() {
        var level=11
        for(zoom in listOf(10.49,10.51,10.48,10.55,10.31)) {
            level=stableTileLevel(zoom,2f,level)
            assertEquals(12,level)
        }
        assertEquals(11,stableTileLevel(10.1,2f,level))
        assertEquals(18,stableTileLevel(18.0,3f,level))
    }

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
