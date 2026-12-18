package cn.liuguang.nativeapp

import java.io.IOException
import javax.net.ssl.SSLException

internal sealed interface Screen {
    data class SignIn(val error: String? = null) : Screen
    data object Checking : Screen
    data class Locked(val reason: String, val canUnlock: Boolean = false) : Screen
    data class Home(val member: Member, val totals: Totals?, val warning: String?, val offline: Boolean = false) : Screen
}

internal fun explain(error: Exception): String = when (error) {
    is ApiFailure -> when (error.status) {
        401 -> "账号或密码不正确"
        403 -> "账号已停用，请联系管理员"
        429 -> error.seconds?.let { "尝试次数过多，请在 ${it} 秒后重试" } ?: "请稍后再试"
        else -> "服务暂时不可用，请稍后重试"
    }
    is SSLException -> "安全连接失败，请检查证书和手机时间"
    is IOException -> "连不上 N100，请检查网络后重试"
    else -> "无法读取服务响应，请稍后重试"
}

// Called serially on the IO dispatcher. A transport failure never discards a saved session.
internal class Session(private val api: LumoApi, private val tokens: Tokens, private val identity: OfflineIdentity? = null) {
    fun offline(): Screen {
        val token = runCatching { tokens.read() }.getOrNull()
        val user = token?.let { identity?.member(it) } ?: return Screen.Locked("请联网重新验证账号")
        return Screen.Home(user, null, "离线中，联网后更新概览", offline = true)
    }

    fun restore(): Screen {
        val token = try {
            tokens.read()
        } catch (_: Exception) {
            return logout("登录信息无法读取，请重新登录")
        }
        return token?.let { verify(it, false) } ?: Screen.SignIn()
    }

    fun signIn(account: String, password: String): Screen {
        if (account.isBlank() || password.isEmpty()) return Screen.SignIn("请输入账号和密码")
        val token = try {
            api.login(account, password)
        } catch (e: Exception) {
            return Screen.SignIn(explain(e))
        }
        return verify(token, true)
    }

    private fun verify(token: String, fresh: Boolean): Screen {
        val member = try {
            api.me(token)
        } catch (e: Exception) {
            if (e.revoked()) return logout("登录已失效，请重新登录")
            val unavailable = e is IOException && (e !is ApiFailure || e.status >= 500) && e !is SSLException
            return if (fresh) Screen.SignIn(explain(e)) else Screen.Locked(
                explain(e), unavailable && identity?.member(token) != null
            )
        }
        if (fresh) {
            try {
                tokens.save(token)
            } catch (_: Exception) {
                return logout("无法安全保存登录信息，请重试")
            }
        }
        return try {
            identity?.bind(token, member)
            // A returning user can read the local journal as soon as /auth/me succeeds.
            Screen.Home(member, if (fresh) api.stats(token) else null, null)
        } catch (e: Exception) {
            if (e.revoked()) logout("登录已失效，请重新登录")
            else Screen.Home(member, null, explain(e))
        }
    }

    private fun Exception.revoked() = this is ApiFailure && status in listOf(401, 403)

    fun logout(message: String? = null): Screen = try {
        tokens.clear()
        identity?.clear()
        Screen.SignIn(message)
    } catch (_: Exception) {
        Screen.Locked("清除登录信息失败，请再试一次")
    }
}
