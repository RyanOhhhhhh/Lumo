package cn.liuguang.nativeapp

import android.content.Context
import android.graphics.*
import android.media.*
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal data class Scene(val photo:Photo,val caption:String)
private const val W=640
private const val H=480
private const val FPS=10
internal const val SCENE_SECONDS=3

private fun convert(frame:Bitmap,pixels:IntArray,yuv:ByteArray) {
    frame.getPixels(pixels,0,W,0,0,W,H)
    var uv=W*H
    for(i in pixels.indices) {
        val p=pixels[i]
        val r=p shr 16 and 255
        val g=p shr 8 and 255
        val b=p and 255
        yuv[i]=(((66*r+129*g+25*b+128) shr 8)+16).toByte()
        if(i%2==0 && (i/W)%2==0) {
            yuv[uv]=(((-38*r-74*g+112*b+128) shr 8)+128).toByte()
            yuv[uv+W*H/4]=(((112*r-94*g-18*b+128) shr 8)+128).toByte()
            uv++
        }
    }
}

private fun writeFrame(image:Image,data:ByteArray) {
    var start=0
    for((index,plane) in image.planes.withIndex()) {
        val width=if(index==0) W else W/2
        val height=if(index==0) H else H/2
        val buf=plane.buffer
        for(y in 0 until height) {
            val row=y*plane.rowStride
            if(plane.pixelStride==1) {
                buf.position(row)
                buf.put(data,start,width)
            } else for(x in 0 until width) buf.put(row+x*plane.pixelStride,data[start+x])
            start+=width
        }
    }
}

private class Encoder(file:File,private val audio:MediaExtractor?) {
    val mux=MediaMuxer(file.path,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val codec=MediaCodec.createEncoderByType("video/avc")
    val info=MediaCodec.BufferInfo()
    var track=-1
    var music=-1
    var frames=0
    var ended=false
    fun start() {
        if(audio!=null) {
            val id=(0 until audio.trackCount).firstOrNull {
                audio.getTrackFormat(it).getString(MediaFormat.KEY_MIME)=="audio/mp4a-latm"
            } ?: throw IllegalArgumentException("AAC")
            audio.selectTrack(id)
            music=mux.addTrack(audio.getTrackFormat(id))
        }
        val format=MediaFormat.createVideoFormat("video/avc",W,H).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE,1800000)
            setInteger(MediaFormat.KEY_FRAME_RATE,FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1)
        }
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }
    fun drain(wait:Long) {
        val i=codec.dequeueOutputBuffer(info,wait)
        if(i==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            track=mux.addTrack(codec.outputFormat)
            mux.start()
        } else if(i>=0) {
            if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0)
                mux.writeSampleData(track,requireNotNull(codec.getOutputBuffer(i)),info)
            ended=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
            codec.releaseOutputBuffer(i,false)
        }
    }
    suspend fun send(frame:ByteArray?) {
        val deadline=android.os.SystemClock.elapsedRealtime()+15000
        while(android.os.SystemClock.elapsedRealtime()<deadline) {
            currentCoroutineContext().ensureActive()
            drain(0)
            val i=codec.dequeueInputBuffer(10000)
            if(i<0) continue
            if(frame!=null) writeFrame(requireNotNull(codec.getInputImage(i)),frame)
            codec.queueInputBuffer(i,0,frame?.size ?: 0,frames*1000000L/FPS,
                if(frame==null) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
            if(frame!=null) frames++
            return
        }
        error("encoder timeout")
    }
    suspend fun finish() {
        send(null)
        val deadline=android.os.SystemClock.elapsedRealtime()+15000
        while(!ended) {
            currentCoroutineContext().ensureActive()
            check(android.os.SystemClock.elapsedRealtime()<deadline)
            drain(10000)
        }
        if(audio!=null) {
            val buf=ByteBuffer.allocate(256*1024)
            // AAC priming samples can precede time zero. Track index signals EOF.
            require(audio.sampleTrackIndex>=0)
            val first=audio.sampleTime
            while(audio.sampleTrackIndex>=0 && audio.sampleTime-first<frames*1000000L/FPS) {
                currentCoroutineContext().ensureActive()
                buf.clear()
                val n=audio.readSampleData(buf,0)
                if(n<=0) break
                info.set(0,n,audio.sampleTime-first,MediaCodec.BUFFER_FLAG_KEY_FRAME)
                mux.writeSampleData(music,buf,info)
                if(!audio.advance()) break
            }
        }
        mux.stop()
    }
}

private suspend fun clipFor(ctx:Context,reader:JournalReader,p:Photo,offline:Boolean):File {
    val clip=File.createTempFile("scene-", ".mp4",ctx.cacheDir)
    try {
        if(!reader.motion.copyForPlayback(p,clip)) {
            check(!offline)
            val source=reader.originalFile(p,requireNotNull(reader.photoLinks(p.id))).file
            try {
                val offset=requireNotNull(motionOffset(source))
                source.inputStream().use { input ->
                    input.channel.position(offset)
                    clip.outputStream().use { input.copyTo(it) }
                }
            } finally { source.delete() }
        }
        return clip
    } catch(t:Throwable) { clip.delete(); throw t }
}

internal suspend fun makeFilm(ctx:Context,target:File,scenes:List<Scene>,music:Uri?,
    clip:suspend (Photo)->File?,still:suspend (Photo)->ByteArray,progress:(Int)->Unit)=withContext(Dispatchers.IO) {
    require(scenes.size in 1..30)
    val frame=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888)
    val canvas=Canvas(frame)
    val paint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textSize=24f }
    val pixels=IntArray(W*H)
    val data=ByteArray(W*H*3/2)
    val audio=music?.let { MediaExtractor() }
    try {
        if(music!=null) requireNotNull(audio).setDataSource(ctx,music,null)
        val encoder=Encoder(target,audio)
        try {
            encoder.start()
            for((i,scene) in scenes.withIndex()) {
                ensureActive()
                val source=clip(scene.photo)
                var video:MediaMetadataRetriever?=null
                var photo:Bitmap?=null
                try {
                    if(source!=null) {
                        video=MediaMetadataRetriever()
                        video.setDataSource(source.path)
                    } else {
                        val bytes=still(scene.photo)
                        photo=requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
                    }
                    val duration=video?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 3000L
                    repeat(FPS*SCENE_SECONDS) { n ->
                        if(n==0 || video!=null) {
                            val time=n*1000000L/FPS%(duration.coerceAtLeast(1)*1000)
                            val image=photo ?: requireNotNull(if(android.os.Build.VERSION.SDK_INT>=27)
                                video?.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST,W,H)
                            else video?.getFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST))
                            canvas.drawColor(Color.rgb(18,22,26))
                            val scale=minOf(W.toFloat()/image.width,H.toFloat()/image.height)
                            val x=(W-image.width*scale)/2
                            val y=(H-image.height*scale)/2
                            canvas.drawBitmap(image,null,RectF(x,y,W-x,H-y),paint)
                            if(photo==null) image.recycle()
                            if(scene.caption.isNotBlank()) {
                                paint.color=0x99000000.toInt()
                                canvas.drawRect(0f,H-60f,W.toFloat(),H.toFloat(),paint)
                                paint.color=Color.WHITE
                                val length=paint.breakText(scene.caption,true,W-44f,null)
                                canvas.drawText(scene.caption,0,length,22f,H-22f,paint)
                            }
                            convert(frame,pixels,data)
                        }
                        encoder.send(data)
                    }
                } finally { photo?.recycle(); video?.release(); source?.delete() }
                progress(i+1)
            }
            encoder.finish()
        } finally { encoder.codec.release(); encoder.mux.release() }
    } finally { frame.recycle(); audio?.release() }
}

internal suspend fun renderFilm(ctx:Context,reader:JournalReader,file:File,scenes:List<Scene>,
    music:Uri?,live:Boolean,offline:Boolean,progress:(Int)->Unit) =
    makeFilm(ctx,file,scenes,music,{ p ->
        if(live && (reader.motion.checked(p)==true || reader.motion.cached(p))) clipFor(ctx,reader,p,offline) else null
    },{ p -> requireNotNull(if(offline) reader.cachedThumbnail(p.id) else reader.thumbnail(p.id)) },progress)
