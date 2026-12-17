package cn.liuguang.nativeapp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun LumoPage(
    screen: Screen, busy: Boolean, version: String?, check: () -> Unit,
    login: (String, String) -> Unit, refresh: () -> Unit, logout: () -> Unit,
    unlock: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.background) {
        Column(
            Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(24.dp, 12.dp, 16.dp, 0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(androidx.compose.ui.graphics.Color(0xFFDD7349))) {
                    Image(painterResource(R.mipmap.ic_launcher_foreground), null, Modifier.fillMaxSize())
                }
                Text("留光", Modifier.padding(start = 10.dp).weight(1f), fontSize = 22.sp,
                    fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                TextButton(onClick = check, enabled = version != null) {
                    val connected = !version.isNullOrEmpty()
                    Box(Modifier.size(7.dp).background(if (connected) colors.tertiary else colors.primary, CircleShape))
                    Spacer(Modifier.width(7.dp))
                    Text(when (version) {
                        null -> "正在连接"
                        "" -> "重新连接"
                        else -> "N100 已连接"
                    }, color = if (connected) colors.tertiary else colors.primary)
                }
            }
            Lake(Modifier.widthIn(max = 560.dp).fillMaxWidth().aspectRatio(400f / 184))
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 28.dp)) {
                when (screen) {
                    Screen.Checking -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    is Screen.SignIn -> SignInForm(screen.error, busy, login)
                    is Screen.Locked -> {
                        Heading("连接暂时中断", screen.reason)
                        Action("重新验证", refresh)
                        if (screen.canUnlock && unlock != null) {
                            OutlinedButton(unlock, Modifier.fillMaxWidth().padding(top = 12.dp)) {
                                Text("解锁本机记录")
                            }
                        }
                        TextButton(onClick = logout) { Text("退出登录") }
                    }
                    is Screen.Home -> Overview(screen, refresh, logout)
                }
            }
            Spacer(Modifier.height(28.dp))
            Text("留光原生版  ${BuildConfig.VERSION_NAME}", color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Heading(title: String, subtitle: String) {
    Text(title, fontSize = 28.sp, lineHeight = 38.sp, fontWeight = FontWeight.Bold)
    Text(subtitle, Modifier.padding(top = 6.dp, bottom = 24.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Action(text: String, action: () -> Unit, enabled: Boolean = true) {
    Button(action, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.primary.copy(alpha = .14f),
            disabledContentColor = MaterialTheme.colorScheme.primary.copy(alpha = .8f)
        ),
        shape = RoundedCornerShape(18.dp)) {
        Text(text, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun SignInForm(error: String?, busy: Boolean, login: (String, String) -> Unit) {
    var account by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val ready = !busy && account.isNotBlank() && password.isNotEmpty()
    val submit = {
        if (ready) {
            focus.clearFocus()
            show = false
            login(account, password)
            password = ""
        }
    }
    val palette = MaterialTheme.colorScheme
    val fields = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = palette.surface, unfocusedContainerColor = palette.surface,
        unfocusedBorderColor = palette.outlineVariant
    )
    Heading("欢迎回来", "用已有的留光账号登录")
    OutlinedTextField(account, { account = it }, Modifier.fillMaxWidth(),
        enabled = !busy, singleLine = true, label = { Text("用户名或邮箱") },
        colors = fields, shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        keyboardActions = KeyboardActions(onNext = { focus.moveFocus(FocusDirection.Down) }))
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(),
        enabled = !busy, singleLine = true, label = { Text("密码") },
        colors = fields, shape = RoundedCornerShape(16.dp),
        trailingIcon = {
            TextButton({ show = !show }, enabled = !busy) { Text(if (show) "隐藏" else "显示") }
        },
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { submit() }))
    if (error != null) {
        Text(error, Modifier.padding(top = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
            color = palette.error)
    }
    Spacer(Modifier.height(24.dp))
    Action(if (busy) "正在登录…" else "登录", submit, ready)
}

@Composable
private fun Overview(home: Screen.Home, refresh: () -> Unit, logout: () -> Unit) {
    Heading("你好，${home.member.name}", "我的留光")
    JournalStats(home)
    ProfileActions(refresh, logout)
}

@Composable
internal fun JournalStats(home: Screen.Home) {
    val colors = MaterialTheme.colorScheme
    home.totals?.let { stats ->
        Row(Modifier.fillMaxWidth().background(colors.surface, RoundedCornerShape(22.dp))
            .padding(vertical = 24.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("记录" to stats.entries, "照片" to stats.photos, "总结" to stats.reports)
                .forEach { (label, number) ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(number.toString(), color = colors.primary, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text(label, color = colors.onSurfaceVariant)
                    }
                }
        }
    }
    home.warning?.let { Text(it, color = colors.error) }
}

@Composable
internal fun ProfileActions(refresh: () -> Unit, logout: () -> Unit) {
    Spacer(Modifier.height(24.dp))
    Action("刷新概览", refresh)
    TextButton(logout, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("退出登录") }
}
