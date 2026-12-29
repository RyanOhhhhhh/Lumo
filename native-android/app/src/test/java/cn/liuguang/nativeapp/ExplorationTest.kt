package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class ExplorationTest {
    private fun pin(id: Long, date: String, name: String?, lon: Double) = requireNotNull(Entry(
        Story(id,"",date+"T04:00:00",480,name,null,0,0.0,lon),listOf(Photo(id,id,0,10,10))
    ).pin())

    @Test fun periodAndFirstVisitAreIndependentOfInputOrder() {
        val old = pin(1,"2025-11-01","浙江省杭州市西湖区",120.0)
        val second = pin(2,"2026-12-02","杭州市 浙江省",120.0)
        val third = pin(3,"2026-12-02","浙江省 杭州市",120.5)
        val fourth = pin(4,"2026-12-03","上海市浦东新区",121.0)
        val shown = listOf(fourth,third,second)
        val stats = ExplorationStats(shown+old,shown)
        assertEquals(setOf("浙江省","上海市"),stats.lit)
        assertEquals(setOf("上海市"),stats.fresh)
        assertEquals(1,stats.days.getValue("杭州市").size)
        assertEquals(second,stats.start)
        assertEquals(fourth,stats.farthest?.first)
        assertEquals(111.2,stats.farthest!!.second,0.1)
        assertEquals(listOf(third,second),tripPins(shown,TripFilter(city="杭州市")))
        assertEquals(listOf(fourth),tripPins(shown,TripFilter(province="上海市")))
    }

    @Test fun unnamedPointsAreNotGuessedAndDatelineIsShort() {
        val a = pin(1,"2025-12-01",null,179.9)
        val b = pin(2,"2025-12-02","湖边超市",-179.9)
        val stats = ExplorationStats(listOf(a,b),listOf(a,b))
        assertTrue(stats.days.isEmpty())
        assertTrue(stats.lit.isEmpty())
        assertEquals(22.24,distanceKm(a,b),0.02)
        assertNull(ExplorationStats(listOf(a),emptyList()).farthest)
        assertEquals(0.0,distanceKm(b,b),0.0)
    }
}
