package cn.liuguang.nativeapp

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val model by viewModels<LumoModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LumoTheme {
                val home = model.screen as? Screen.Home
                val reader = model.reader
                if (home != null && reader != null) {
                    JournalPage(home, reader, model::expired) {
                        LumoPage(home, model.busy, model.connection,
                            model::check, model::login, model::refresh, model::logout)
                    }
                } else {
                    LumoPage(model.screen, model.busy, model.connection,
                        model::check, model::login, model::refresh, model::logout)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        model.resume()
    }
}

internal class LumoModel(app: Application) : AndroidViewModel(app) {
    private val api = LumoApi()
    private val tokens = TokenStore(app)
    private val session = Session(api, tokens)
    var reader: JournalReader? = null
        private set

    var screen by mutableStateOf<Screen>(Screen.Checking)
        private set
    var busy by mutableStateOf(false)
        private set
    var connection by mutableStateOf<String?>(null)
        private set
    private var checking = false

    fun resume() {
        if (screen !is Screen.SignIn) refresh()
        check()
    }

    fun check() {
        if (checking) return
        checking = true
        connection = null
        viewModelScope.launch {
            connection = withContext(Dispatchers.IO) {
                try { api.health() } catch (_: Exception) { "" }
            }
            checking = false
        }
    }

    fun login(account: String, password: String) = run { session.signIn(account, password) }
    fun refresh() = run(lock = true) { session.restore() }
    fun logout() = run(lock = true) { session.logout() }
    fun expired() = run(lock = true) { session.logout("登录已失效，请重新登录") }

    override fun onCleared() {
        reader?.close()
    }

    private fun run(lock: Boolean = false, action: () -> Screen) {
        if (busy) return
        busy = true
        if (lock) screen = Screen.Checking
        viewModelScope.launch {
            val old = reader
            reader = null
            val result = withContext(Dispatchers.IO) {
                old?.close()
                action()
            }
            screen = if (result is Screen.Home) {
                try {
                    val token = withContext(Dispatchers.IO) { requireNotNull(tokens.read()) }
                    reader = JournalReader(getApplication(), result.member.id, api, token)
                    result
                } catch (_: Exception) {
                    Screen.Locked("本机记录无法打开，请重试")
                }
            } else result
            busy = false
        }
    }
}
