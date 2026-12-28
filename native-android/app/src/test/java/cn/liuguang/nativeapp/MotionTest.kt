package cn.liuguang.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class MotionTest {
    @Test fun extendedSizeAndTruncatedMovie() {
        val source = File.createTempFile("extended", ".jpg")
        val movie = File("src/androidTest/assets/motion-fixture.mp4").readBytes()
        val jpeg = byteArrayOf(-1, -40, -1, -39)
        val size = java.nio.ByteBuffer.wrap(movie).int
        val extended = java.nio.ByteBuffer.allocate(16).putInt(1).putInt(0x66747970)
            .putLong(size + 8L).array() + movie.copyOfRange(8, movie.size)
        try {
            source.writeBytes(movie)
            assertTrue(playableContainer(source))
            source.writeBytes(jpeg + extended)
            assertEquals(4L, motionOffset(source))
            source.writeBytes(jpeg + extended.copyOf(24))
            assertNull(motionOffset(source))
            source.writeBytes(movie.copyOf(32))
            assertFalse(playableContainer(source))
        } finally { source.delete() }
    }

    @Test fun vendorTrailerBeforeRealMp4() {
        val photo = File.createTempFile("camera", ".jpg")
        try {
            val jpeg = byteArrayOf(-1,-40,-1,-39) + "camera-extra-data".toByteArray()
            photo.writeBytes(jpeg)
            photo.appendBytes(File("src/androidTest/assets/motion-fixture.mp4").readBytes())
            assertEquals(jpeg.size.toLong(), motionOffset(photo))
        } finally { photo.delete() }
    }
    @Test fun albumHidesStandaloneMoviesAndNeverGuessesDuplicates() {
        val tiles = cameraTiles(listOf("A.jpg","a.MP4","B.png","C.mp4","D.JPG","d.mp4","D.MP4",".hidden.jpg")
            .mapIndexed { i,name -> AlbumFile(i.toString(),name,i.toLong()) })
        assertEquals(listOf("D.JPG","B.png","A.jpg"),tiles.map { it.photo.name })
        assertEquals(listOf(null,null,"a.MP4"),tiles.map { it.clip?.name })
    }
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
