package cn.liuguang.nativeapp

internal data class AccountProfile(
    val username: String, val email: String, val nickname: String,
    val role: String, val created: String, val avatar: String?
) {
    val name get() = nickname.ifBlank { username.ifBlank { email } }
}

internal fun String.codePointsCount() = codePointCount(0, length)

internal fun passwordIssue(old: String, next: String, again: String): String? = when {
    old.isEmpty() -> "请输入当前密码"
    next.codePointsCount() !in 6..128 -> "新密码需为 6 至 128 个字符"
    old == next -> "新密码不能与当前密码相同"
    next != again -> "两次输入的新密码不一致"
    else -> null
}
