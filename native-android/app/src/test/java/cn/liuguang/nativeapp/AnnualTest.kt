package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test

class AnnualTest {
    private fun day(id:Long,date:String)=Entry(Story(id,"私密正文",date+"T10:00:00",480,"家门口","happy",0,null,null),emptyList())
    private val review=YearReview(listOf(day(1,"2026-12-31"),day(2,"2026-01-01"),day(3,"2025-12-31")),2026)
    @Test fun privateDefaults() {
        val report=review.annualSummary()
        assertEquals(2,report.count)
        assertFalse(listOf("家门口","2026","私密正文","心情").any { it in report.text+report.title })
    }
    @Test fun selectiveDisclosure() {
        val dated=review.annualSummary(dates=true).text
        assertTrue("2026-01-01" in dated && "1月、12月" in dated && "家门口" !in dated)
        val named=review.annualSummary(places=true,feelings=true).text
        assertTrue("家门口" in named && "2026" !in named && "私密正文" !in named && "心情" in named)
    }
}
