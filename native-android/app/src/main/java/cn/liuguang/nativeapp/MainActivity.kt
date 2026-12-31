package cn.liuguang.nativeapp

import android.app.Application
import android.os.Bundle
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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

class MainActivity : FragmentActivity() {
    private val model by viewModels<LumoModel>()
    private lateinit var prompt: BiometricPrompt

    private fun unlock() = verify(Verification.OFFLINE)

    private fun verify(action: Verification) {
        if (model.unlockPending) return
        val methods = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (BiometricManager.from(this).canAuthenticate(methods) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, "请先在系统设置中启用锁屏密码或生物识别", Toast.LENGTH_LONG).show()
            return
        }
        model.privacy.pending = action
        model.unlockPending = true
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder()
            .setTitle(when (action) {
                Verification.ENABLE -> "开启留光隐私锁"
                Verification.DISABLE -> "关闭留光隐私锁"
                else -> "解锁留光"
            }).setSubtitle("使用本机锁屏验证或生物识别")
            .setAllowedAuthenticators(methods).build())
    }

    private fun secure() {
        val flag = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (model.privacy.enabled) window.addFlags(flag) else window.clearFlags(flag)
    }

    private fun receive(source: android.content.Intent) {
        if ((source.action == "letters" || source.action == MEMORIES || source.action == CALENDAR) && source.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            model.memoryRequested = source.action
            return
        }
        try {
            incoming(source, model.editor?.user)?.let { model.incomingRequest = it }
        } catch (_: Exception) {
            Toast.makeText(this, "无法读取分享内容，请一次分享 1 至 20 张图片", Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secure()
        if (savedInstanceState == null) receive(intent)
        val shareDir = java.io.File(cacheDir, "shared-images")
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
            shareDir.listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
            cacheDir.resolve("native-updates").listFiles()?.filter {
                it.isFile && it.name.endsWith(".apk") && it.lastModified() < cutoff
            }?.forEach { it.delete() }
        }
        prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    model.unlockPending = false
                    when (model.privacy.success()) {
                        Verification.OFFLINE -> model.unlockOffline()
                        Verification.ENTER -> model.resume()
                        Verification.ENABLE, Verification.DISABLE -> {
                            secure()
                            if (model.privacy.enabled) {
                                MemoryWidget.hide(applicationContext)
                                CalendarWidget.hide(applicationContext)
                            }
                        }
                        null -> Unit
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    model.unlockPending = false
                    model.privacy.pending = null
                }
            })
        enableEdgeToEdge()
        setContent {
            LumoTheme {
                val editor = model.editor
                val actions = rememberMediaActions(editor) { model.pending = it }
                val privacy = model.privacy
                // Registered before nested screens so their own Back handlers take precedence.
                androidx.activity.compose.BackHandler(enabled = privacy.enabled && !privacy.locked) {
                    privacy.exit()
                    moveTaskToBack(true)
                }
                val state = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
                if (privacy.locked) PrivacyGate { verify(Verification.ENTER) }
                else state.SaveableStateProvider("unlocked") {
                    val toggle: () -> Unit = { verify(if (privacy.enabled) Verification.DISABLE else Verification.ENABLE) }
                    androidx.compose.runtime.CompositionLocalProvider(LocalPrivacy provides (privacy.enabled to toggle)) {
                        Unlocked(editor, actions)
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Unlocked(editor: Editor?, actions: MediaActions) {
        val home = model.screen as? Screen.Home
        val reader = model.reader
        if (home != null && reader != null && editor != null) {
            LaunchedEffect(home.offline, editor) {
                if (home.offline) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (isActive) {
                        delay(15000)
                        model.checkOffline(home)
                    }
                }
            }
            LaunchedEffect(editor, editor.published) {
                if (editor.published > 0) {
                    editor.acknowledge()
                    if (!editor.prefs.stay) Toast.makeText(applicationContext, "已保存，等待同步", Toast.LENGTH_SHORT).show()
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
            model.incomingRequest?.let { request ->
                IncomingPrompt(request, home.member.name, editor, actions.take) {
                    if (model.incomingRequest === request) model.incomingRequest = null
                }
            }
            if (editor.visible) EditorPage(editor, actions, reader)
            else JournalPage(home, reader, model::expired, editor::open, editor.outbox,
                reconnect = model::refresh, synced = { model.refreshTotals(editor.user) }, editor = editor,
                renamed = model::renamed, passwordChanged = model::passwordChanged,
                memoryRequested = model.memoryRequested, consumed = { model.memoryRequested = null }) {
                ProfileActions(model::refresh, model::logout)
            }
        } else {
            LumoPage(model.screen, model.busy, model.connection,
                model::check, model::login, model::refresh, model::logout, ::unlock)
        }
    }

    override fun onStart() {
        model.privacy.foreground()
        super.onStart()
        if (!model.privacy.locked && !model.unlockPending) model.resume()
    }

    override fun onStop() {
        if (isFinishing) model.privacy.exit()
        else if (!isChangingConfigurations) model.privacy.background()
        super.onStop()
    }
}

internal class LumoModel(app: Application) : AndroidViewModel(app) {
    var memoryRequested by mutableStateOf<String?>(null)
    val privacy = Privacy(app.getSharedPreferences("privacy", 0))
    var incomingRequest by mutableStateOf<Incoming?>(null)
    private val api = LumoApi()
    private val tokens = TokenStore(app)
    private val identity = OfflineIdentity(app)
    private val session = Session(api, tokens, identity)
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
    private var verifying: kotlinx.coroutines.Job? = null
    private var loadingTotals: kotlinx.coroutines.Job? = null
    var unlockPending = false

    fun resume() {
        // A system credential activity may return through onStart before the prompt callback.
        if (unlockPending && screen is Screen.Locked) return
        val home = screen as? Screen.Home
        if (home != null && !home.offline) {
            // Keep the current composition and reader during same-session verification.
            if (verifying?.isActive == true) return
            val active = reader
            verifying = viewModelScope.launch {
                val verified = withContext(Dispatchers.IO) {
                    val token = runCatching { tokens.read() }.getOrNull()
                    if (token == null || identity.member(token)?.id != home.member.id) false
                    else try { api.me(token).id == home.member.id } catch (_: Exception) { false }
                }
                if (!verified && reader === active && (screen as? Screen.Home)?.member?.id == home.member.id && !busy) refresh()
            }
            return
        }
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
    fun unlockOffline() {
        if ((screen as? Screen.Locked)?.canUnlock == true) run(lock = true) { session.offline() }
    }

    suspend fun checkOffline(home: Screen.Home) {
        if (busy || screen !== home || !home.offline) return
        val reconnect = withContext(Dispatchers.IO) {
            val token = runCatching { tokens.read() }.getOrNull()
            if (token == null || identity.member(token)?.id != home.member.id) return@withContext true
            try {
                api.me(token)
                true
            } catch (e: Exception) { e.needsLogin() }
        }
        if (reconnect && screen === home) refresh()
    }
    fun passwordChanged() = run(lock = true) { session.logout("密码已修改，请使用新密码重新登录") }

    fun renamed(member: Member) {
        val current = screen as? Screen.Home ?: return
        if (current.member.id != member.id || current.offline || current.member == member) return
        screen = current.copy(member = member)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val token = tokens.read() ?: return@runCatching
                if (identity.member(token)?.id == member.id) identity.bind(token, member)
            }
        }
    }

    fun logout() = run(lock = true) { session.logout() }
    fun expired() = run(lock = true) { session.logout("登录已失效，请重新登录") }

    fun refreshTotals(user: Long) {
        val current = screen as? Screen.Home ?: return
        val active = reader ?: return
        if (current.member.id != user || current.offline) return
        loadingTotals?.cancel()
        loadingTotals = viewModelScope.launch {
            try {
                val totals = active.totals()
                val visible = screen as? Screen.Home ?: return@launch
                if (reader === active) screen = visible.copy(totals = totals, warning = null)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val visible = screen as? Screen.Home ?: return@launch
                if (reader !== active) return@launch
                if (e.needsLogin()) expired()
                else screen = visible.copy(warning = "概览暂时无法更新，请稍后刷新")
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
            loadingTotals?.cancel()
            verifying?.cancel()
            reader = null
            val result = withContext(Dispatchers.IO) {
                old?.close()
                action()
            }
            if (result is Screen.SignIn || (result is Screen.Home && editor?.user != result.member.id)) {
                if (result is Screen.SignIn || editor != null) {
                    MemoryWidget.hide(getApplication<Application>())
                    CalendarWidget.hide(getApplication<Application>())
                }
                editor?.close()
                editor = null
                if (result is Screen.SignIn) {
                    memoryRequested = null
                    incomingRequest = null
                    pending?.camera?.delete()
                    pending = null
                }
            }
            screen = if (result is Screen.Home) {
                try {
                    val token = withContext(Dispatchers.IO) { requireNotNull(tokens.read()) }
                    if (editor == null) {
                        editor = Editor(getApplication(), result.member.id, api, token, viewModelScope, expired = ::expired)
                    }
                    editor?.offline = result.offline
                    val queue = requireNotNull(editor).outbox
                    if (!result.offline) viewModelScope.launch {
                        try {
                            queue.resume()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            Toast.makeText(getApplication(), "未能恢复后台同步，请在队列中重试", Toast.LENGTH_LONG).show()
                        }
                    }
                    reader = JournalReader(getApplication(), result.member.id, api, token)
                    result
                } catch (_: Exception) {
                    Screen.Locked("本机记录无法打开，请重试")
                }
            } else result
            busy = false
            if (result is Screen.Home && !result.offline && result.totals == null && result.warning == null)
                refreshTotals(result.member.id)
        }
    }
}
