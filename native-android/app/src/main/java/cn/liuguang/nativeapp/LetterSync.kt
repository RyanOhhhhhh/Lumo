package cn.liuguang.nativeapp

import android.content.Context
import androidx.compose.runtime.*
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class LetterSync(context:Context, user:Long,
    private val fetch:(String)->JSONObject, private val write:(JSONObject)->String) {
    val box=LetterBox(context,user)
    private val secret=TokenStore(context,"letter-sync-$user")
    private val mutex=Mutex()
    private var known=""
    private var synced:List<Letter>?=null
    var status by mutableStateOf("")
        private set
    var enabled by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var version by mutableIntStateOf(0)
        private set
    var request by mutableIntStateOf(0)
        private set
    fun schedule() { request++ }

    suspend fun disconnect()=mutex.withLock {
        withContext(Dispatchers.IO) { secret.clear() }
        enabled=false
        known=""
        synced=null
        status="已关闭本机同步，服务器仍保留加密信箱"
    }

    suspend fun sync(password:String?=null):Boolean=mutex.withLock {
        busy=true
        try {
            val pass=password ?: withContext(Dispatchers.IO) { secret.read() } ?: return@withLock false
            if (password==null) enabled=true
            status="正在合并加密信箱…"
            val result=withContext(Dispatchers.IO) {
                exchange(pass,password==null).also { if(password!=null) secret.save(pass) }
            }
            enabled=true
            known=result.first
            synced=result.second
            version++
            status="已同步 · ${result.second.size} 封"
            true
        } catch(e:CancellationException) { throw e }
        catch(e:Exception) {
            status=when(e) {
                is ApiFailure -> when(e.status) {
                    409 -> "其他设备正在更新，请稍后重试"
                    401,403 -> "请重新登录后同步"
                    else -> "信箱服务暂不可用，请稍后重试"
                }
                is java.io.IOException -> "同步未完成，请检查网络后重试"
                else -> "请检查同步密码、账号和信箱文件，本机信件仍保留"
            }
            false
        } finally { busy=false }
    }

    private fun exchange(pass:String,useCache:Boolean):Pair<String,List<Letter>> {
        var cursor=if(useCache) known else ""
        repeat(3) { attempt ->
            val response=fetch(cursor)
            val revision=response.getString("revision")
            val remote=when {
                revision.isEmpty() -> emptyList()
                revision==cursor -> requireNotNull(synced)
                else -> box.unpack(Base64.getDecoder().decode(response.getString("archive")),pass)
            }
            val local=if (remote.isEmpty() || remote==box.load()) box.load() else box.update(remote)
            if (local==remote && revision.isNotEmpty()) return revision to local
            val archive=Base64.getEncoder().encodeToString(box.pack(local,pass))
            try {
                return write(JSONObject().put("revision",revision).put("archive",archive)) to local
            } catch(e:ApiFailure) {
                if (e.status!=409 || attempt==2) throw e
                cursor=""
            }
        }
        error("retry")
    }
}
