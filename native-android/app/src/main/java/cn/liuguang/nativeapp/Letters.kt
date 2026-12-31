package cn.liuguang.nativeapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.*

internal data class Letter(val written:LocalDate, val due:LocalDate, val body:String,
    val photos:List<String>, val id:String=UUID.randomUUID().toString(), val read:Boolean=false) {
    init {
        require(due>written && body.isNotBlank() && body.length<=6000 && photos.size<=6)
        require(photos.distinct()==photos && photos.all { it.matches(Regex("[0-9]{1,19}-[0-9]{1,19}")) })
        require(UUID.fromString(id).toString()==id)
    }
    fun ready(today:LocalDate)=today>=due
}

internal fun mergeLetters(local:List<Letter>, incoming:List<Letter>):List<Letter> {
    val rows=local.associateByTo(linkedMapOf()) { it.id }
    for (letter in incoming) {
        val old=rows[letter.id]
        if (old!=null) require(old.copy(read=letter.read)==letter)
        rows[letter.id]=letter.copy(read=letter.read || old?.read==true)
    }
    return rows.values.sortedBy { it.due }
}

internal class LetterBox(context:Context,val owner:Long) {
    private val store=TokenStore(context,"letters-$owner")
    private fun encode(rows:List<Letter>):String {
        require(rows.size<=500)
        val array=JSONArray()
        rows.forEach { l -> array.put(JSONObject().put("id",l.id).put("written",l.written.toString())
            .put("due",l.due.toString()).put("body",l.body).put("photos",JSONArray(l.photos)).put("read",l.read)) }
        return JSONObject().put("version",1).put("owner",owner).put("letters",array).toString()
            .also { require(it.toByteArray().size<=4000000) }
    }
    private fun decode(data:String):List<Letter> {
        val obj=JSONObject(data)
        require(obj.getLong("owner")==owner && obj.getInt("version")==1)
        val rows=obj.getJSONArray("letters")
        require(rows.length()<=500)
        return List(rows.length()) { i ->
            val l=rows.getJSONObject(i)
            val photos=l.getJSONArray("photos")
            require(photos.length()<=6)
            Letter(LocalDate.parse(l.getString("written")),LocalDate.parse(l.getString("due")),
                l.getString("body"),List(photos.length()) { photos.getString(it) },l.getString("id"),l.getBoolean("read"))
        }
    }
    fun load()=synchronized(lock) { store.read()?.let(::decode).orEmpty() }
    fun update(incoming:List<Letter>)=synchronized(lock) {
        mergeLetters(load(),incoming).also { store.save(encode(it)) }
    }
    fun pack(rows:List<Letter>,password:String)=LetterArchive.pack(encode(rows).toByteArray(),password)
    fun export(password:String)=pack(load(),password)
    fun unpack(bytes:ByteArray,password:String)=decode(LetterArchive.unpack(bytes,password).decodeToString())
    fun restore(bytes:ByteArray,password:String)=update(unpack(bytes,password))
    companion object { val lock=Any() }
}

internal object LetterArchive {
    private val header="LUMOLTR1".toByteArray()
    private fun cipher(mode:Int,password:String,salt:ByteArray,iv:ByteArray):Cipher {
        require(password.length in 10..128)
        val spec=PBEKeySpec(password.toCharArray(),salt,600000,256)
        val key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode,SecretKeySpec(key,"AES"),GCMParameterSpec(128,iv))
            updateAAD(header)
        }
    }
    fun pack(data:ByteArray,password:String):ByteArray {
        val random=SecureRandom()
        val salt=ByteArray(16).also(random::nextBytes)
        val iv=ByteArray(12).also(random::nextBytes)
        return header+salt+iv+cipher(Cipher.ENCRYPT_MODE,password,salt,iv).doFinal(data)
    }
    fun unpack(bytes:ByteArray,password:String):ByteArray {
        require(bytes.size in 52..4000052 && bytes.copyOf(8).contentEquals(header))
        return cipher(Cipher.DECRYPT_MODE,password,bytes.copyOfRange(8,24),bytes.copyOfRange(24,36))
            .doFinal(bytes,36,bytes.size-36)
    }
}
