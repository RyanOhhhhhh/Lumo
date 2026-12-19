package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MotionTest {
    private fun pick(i: Int, name: String) = Picked(i,name,name.endsWith(".mp4",true))

    @Test fun mixedSelectionPreservesPhotoOrder() {
        val batch = listOf(pick(0,"IMG_12.MP4"),pick(1,"Lake.jpg"),pick(2,"img_12.jpg"),pick(3,"Sky.png"))
        assertEquals(listOf(PhotoPair(1),PhotoPair(2,0),PhotoPair(3)),pairPhotos(batch))
    }

    @Test fun noGuessingWhenNamesConflict() {
        val photo = pick(0,"lake.jpg")
        val video = pick(1,"lake.mp4")
        for (list in listOf(listOf(video),listOf(photo,video,pick(2,"lake.jpg")),
            listOf(photo,video,pick(2,"lake.mp4")),listOf(photo,pick(1,"other.mp4"))))
            assertThrows(PhotoIssue::class.java) { pairPhotos(list) }
    }

    @Test fun detectAcrossBlockBoundary() {
        val tmp = File.createTempFile("motion", ".jpg")
        try {
            val image = byteArrayOf(-1,-40) + ByteArray(65529) + byteArrayOf(-1,-39)
            tmp.writeBytes(image)
            assertNull(motionOffset(tmp))
            tmp.appendBytes(byteArrayOf(0,0,0,20) + "ftypisom".toByteArray() + ByteArray(36))
            assertEquals(image.size.toLong(), motionOffset(tmp))
            val video = tmp.readBytes().copyOfRange(image.size, tmp.length().toInt())
            tmp.writeBytes(image + ByteArray(256) + video)
            assertEquals(image.size + 256L, motionOffset(tmp))
            tmp.writeBytes(image + byteArrayOf(1,2,3) + video)
            assertNull(motionOffset(tmp))
        } finally { tmp.delete() }
    }
}
