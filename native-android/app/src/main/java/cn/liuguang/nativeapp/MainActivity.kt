package cn.liuguang.nativeapp

import android.app.Application
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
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
                val editor = model.editor
                val actions = rememberMediaActions(editor) { model.pending = it }
                val home = model.screen as? Screen.Home
                val reader = model.reader
                if (home != null && reader != null && editor != null) {
                    LaunchedEffect(editor, editor.published) {
                        if (editor.published > 0) {
                            editor.acknowledge()
                            if (!editor.prefs.stay) Toast.makeText(applicationContext, "已发布", Toast.LENGTH_SHORT).show()
                            model.refreshTotals(editor.user)
                        }
                    }
                    val result = model.pending
                    LaunchedEffect(editor, result, editor.loaded) {
                        if (result == null) return@LaunchedEffect
                        if (result.owner != home.member.id) {
                            result.camera?.delete()
                        } else {
                            if (!editor.loaded) {
                                editor.open()
                                return@LaunchedEffect
                            }
                            when (result.location) {
                                true -> editor.locate()
                                false -> editor.notice = "没有定位权限，仍可发布"
                                null -> editor.importPhotos(result.selected, result.camera)
                            }
                        }
                        model.pending = null
                    }
                    if (editor.visible) EditorPage(editor, actions)
                    else JournalPage(home, reader, model::expired, editor::open) {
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
    var editor by mutableStateOf<Editor?>(null)
        private set
    var pending by mutableStateOf<MediaResult?>(null)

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

    fun refreshTotals(user: Long) {
        val current = screen as? Screen.Home ?: return
        if (current.member.id != user) return
        viewModelScope.launch {
            try {
                val totals = withContext(Dispatchers.IO) { api.stats(requireNotNull(tokens.read())) }
                if (screen === current) screen = current.copy(totals = totals, warning = null)
            } catch (e: Exception) {
                if (screen === current && e.needsLogin()) expired()
            }
        }
    }

    override fun onCleared() {
        editor?.close()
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
            if (result is Screen.SignIn || (result is Screen.Home && editor?.user != result.member.id)) {
                editor?.close()
                editor = null
                if (result is Screen.SignIn) {
                    pending?.camera?.delete()
                    pending = null
                }
            }
            screen = if (result is Screen.Home) {
                try {
                    val token = withContext(Dispatchers.IO) { requireNotNull(tokens.read()) }
                    if (editor == null) {
                        editor = Editor(getApplication(), result.member.id, api, token, viewModelScope, ::expired)
                    }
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
