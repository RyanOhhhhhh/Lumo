package cn.liuguang.nativeapp

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class LocalEditTest {
    private val local = LocalEdit("old","茶","家",LocalDateTime.parse("2026-12-01T16:30"),null)
    private val latest = LocalEdit("new","咖啡","街角",local.time.plusDays(1),"calm")

    @Test fun reviewKeepsChosenFieldsAndBindsToCurrentVersion() {
        val choices = EditField.values().associateWith { it == EditField.BODY || it == EditField.MOOD }
        assertEquals(latest.copy(text="茶",mood=null),local.resolve(latest,choices))
        assertEquals(latest,local.resolve(latest,choices.mapValues { false }))
    }

    @Test(expected = IllegalArgumentException::class)
    fun missingChoiceCannotOverwrite() {
        local.resolve(latest,mapOf(EditField.TIME to true))
    }

    @Test fun unchangedValuesNeedNoChoice() {
        val current = local.copy(base="new")
        assertEquals(current,local.resolve(current,emptyMap()))
        assertEquals(listOf(EditField.PLACE),local.differences(current.copy(place="")))
    }
}
