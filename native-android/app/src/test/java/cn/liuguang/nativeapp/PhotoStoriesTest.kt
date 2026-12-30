package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PhotoStoriesTest {
    @Test fun conflictingEditsKeepBothWithUniqueIds() {
        val line=StoryLine("本机")
        val shared=StoryLine("共同")
        val merged=combineStories(PhotoStory(line,listOf(shared)),
            PhotoStory(line.copy(text="远端"),listOf(shared)))
        assertEquals(line,merged.caption)
        assertEquals(setOf("共同","远端"),merged.notes.map { it.text }.toSet())
        assertEquals(3,(listOf(line)+merged.notes).map { it.id }.distinct().size)
    }

    @Test fun editsKeepOriginalDatesAndRemoveOnlyOneLine() {
        val first = StoryLine("西湖",LocalDate.of(2020,1,2))
        val old = StoryLine("旧日",LocalDate.of(2021,3,4))
        val story = PhotoStory(first,listOf(old)).replace(null,"重游",false).replace(old,"又想起那天",false)
        assertEquals(story,PhotoStory.read(story.encode()))
        assertEquals(old.date,story.notes.last().date)
        assertTrue(story.export().contains("补记 · 2021-03-04"))
        assertTrue(story.export().indexOf("又想起那天") < story.export().indexOf("重游"))
        assertEquals(1,story.remove(old).notes.size)
        assertEquals(story.notes,story.remove(first).notes)
        assertTrue(PhotoStory(null,listOf(old)).remove(old).empty)
    }
    @Test fun idReuseAndOrdering() {
        val photo=Photo(1,2,3,100,120)
        val bytes=byteArrayOf(1,2,3)
        assertEquals(storyKey(photo,bytes),storyKey(photo.copy(position=7),bytes))
        assertNotEquals(storyKey(photo,bytes),storyKey(photo.copy(id=4),bytes))
        assertNotEquals(storyKey(photo,bytes),storyKey(photo,byteArrayOf(4)))
    }
    @Test fun invalidTextRejected() {
        assertTrue(runCatching { StoryLine("   ") }.isFailure)
        assertTrue(runCatching { StoryLine("字".repeat(3001)) }.isFailure)
        assertEquals("旅行",PhotoStory().replace(null," 旅行 ",true).caption?.text)
    }
}
