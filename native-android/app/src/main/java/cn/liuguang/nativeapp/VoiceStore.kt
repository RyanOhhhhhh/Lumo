package cn.liuguang.nativeapp

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.*
import android.os.*
import android.speech.*
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONObject

internal const val RATE=16000
private const val LIMIT=RATE*2*60

internal data class Voice(val id:String=UUID.randomUUID().toString(),val time:Long=System.currentTimeMillis(),
    val text:String="",val sound:ByteArray=byteArrayOf()) {
    init {
        require(UUID.fromString(id).toString()==id && time>0 && text.length<=6000)
        require(sound.size<=LIMIT && sound.size%2==0)
    }
    fun encode(owner:Long)=JSONObject().put("voice",1).put("owner",owner).put("id",id)
        .put("time",time).put("text",text).put("pcm",Base64.getEncoder().encodeToString(sound)).toString()
    companion object {
        fun decode(data:String,owner:Long):Voice {
            val json=JSONObject(data)
            require(json.getInt("voice")==1 && json.getLong("owner")==owner)
            return Voice(json.getString("id"),json.getLong("time"),json.getString("text"),
                Base64.getDecoder().decode(json.getString("pcm")))
        }
    }
}

internal class VoiceShelf(private val ctx:Context,private val owner:Long) {
    private val prefix="voice-$owner-"
    private fun store(id:String):TokenStore {
        require(UUID.fromString(id).toString()==id)
        return TokenStore(ctx,prefix+id)
    }
    fun save(note:Voice) {
        require(note.sound.isNotEmpty() || note.text.isNotBlank())
        store(note.id).save(note.encode(owner))
    }
    fun delete(id:String)=store(id).clear()
    fun load(id:String)=Voice.decode(requireNotNull(store(id).read()),owner).also { require(it.id==id) }
    fun list()=ctx.noBackupFilesDir.listFiles().orEmpty().filter {
        it.name.startsWith(prefix) && it.name.length==prefix.length+36
    }.sortedByDescending { it.lastModified() }.map { it.name.removePrefix(prefix) }
    fun backup(note:Voice,pass:String)=LetterArchive.pack(note.encode(owner).toByteArray(),pass)
    fun restore(bytes:ByteArray,pass:String):Voice {
        val note=Voice.decode(LetterArchive.unpack(bytes,pass).decodeToString(),owner)
        return note.copy(id=UUID.randomUUID().toString()).also(::save)
    }
}

@SuppressLint("MissingPermission")
internal suspend fun recordSound(stop:()->Boolean,tick:(Int)->Unit):ByteArray=withContext(Dispatchers.IO) {
    val min=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
    require(min>0)
    val mic=AudioRecord(MediaRecorder.AudioSource.MIC,RATE,AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,maxOf(min*2,8192))
    val data=ByteArray(LIMIT)
    var n=0
    try {
        mic.startRecording()
        check(mic.recordingState==AudioRecord.RECORDSTATE_RECORDING)
        while(n<LIMIT && !stop()) {
            ensureActive()
            val size=mic.read(data,n,minOf(3200,LIMIT-n))
            check(size>0)
            n+=size
            tick(n/(RATE*2))
        }
        require(n>0)
        data.copyOf(n)
    } finally { mic.release() }
}

internal suspend fun playSound(bytes:ByteArray)=withContext(Dispatchers.IO) {
    val track=AudioTrack.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
        .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(bytes.size).build()
    try {
        check(track.write(bytes,0,bytes.size)==bytes.size)
        track.play()
        delay(bytes.size*500L/RATE+150)
    } finally { track.release() }
}

@SuppressLint("NewApi")
internal suspend fun transcribe(ctx:Context,bytes:ByteArray):String {
    require(Build.VERSION.SDK_INT>=33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx))
    val result=CompletableDeferred<String>()
    val speech=SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
    val tmp=File.createTempFile("voice-", ".pcm",ctx.cacheDir)
    try {
        withContext(Dispatchers.IO) { tmp.writeBytes(bytes) }
        ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            tmp.delete()
            speech.setRecognitionListener(object:RecognitionListener {
                override fun onReadyForSpeech(params:Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB:Float) {}
                override fun onBufferReceived(buffer:ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error:Int) { result.complete("") }
                override fun onResults(results:Bundle?) {
                    result.complete(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
                }
                override fun onPartialResults(partialResults:Bundle?) {}
                override fun onEvent(eventType:Int,params:Bundle?) {}
            })
            speech.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE,"zh-CN")
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,fd)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,RATE))
            return withTimeoutOrNull(90000) { result.await() }?.takeIf { it.isNotBlank() } ?: error("speech")
        }
    } finally { speech.destroy(); tmp.delete() }
}
