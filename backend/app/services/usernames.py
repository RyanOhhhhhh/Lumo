"""账号名的规则，只有这一份实现。

账号名既用于登录（`POST /api/auth/login` 的 identifier），也出现在 URL 与展示里，
所以规则必须两端一致：前端 `LoginView.vue` 只是提前给提示，最终以后端这里为准。

规则（2026-11 定，参考 GitHub / X / Instagram 这类系统）：
- 长度 4–18 个字符；
- 只允许字母、数字，以及 `.` `_` `-` 三种符号（GitHub 用 `-`，X 用 `_`，Instagram 用 `.` 和下划线，取并集）；
- 不许空格与换行（换行是最常见的粘贴事故），不许中文；
- 至少要有一个字母或数字，且不能以符号开头或结尾（避免 `.` `-` 这种看着像空值的账号）。

有意**不**允许的：`@`（会和邮箱/用户名混）、`+`（邮箱别名语法）、`/` 与反斜杠（路径分隔符）、
以及所有非 ASCII 字符——账号会进 URL 和日志，越窄越安全。
"""

from __future__ import annotations

import re

USERNAME_MIN = 4
USERNAME_MAX = 18
USERNAME_ALLOWED_HINT = "字母、数字，以及 . _ - 三种符号"
USERNAME_RULE_HINT = f"{USERNAME_MIN}-{USERNAME_MAX} 位，字母或数字，可用 . _ -，不能空格"

_ALLOWED = re.compile(r"^[A-Za-z0-9._-]+$")
_CJK = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff]")
_EDGE = "._-"


def normalize(value: str | None) -> str | None:
    """去掉首尾空白并转小写；空串当作没填。"""
    if value is None:
        return None
    cleaned = value.strip().lower()
    return cleaned or None


def check(value: str | None) -> str | None:
    """返回错误文案；合规时返回 None。"""
    if not value:
        return "请填账号"
    if len(value) < USERNAME_MIN or len(value) > USERNAME_MAX:
        return f"账号长度要在 {USERNAME_MIN} 到 {USERNAME_MAX} 个字符之间"
    if any(ch.isspace() for ch in value):
        return "账号不能包含空格或换行"
    if _CJK.search(value):
        return "账号不能包含中文"
    if not _ALLOWED.match(value):
        return f"账号只能用{USERNAME_ALLOWED_HINT}"
    if not any(ch.isalnum() for ch in value):
        return "账号里至少要有一个字母或数字"
    if value[0] in _EDGE or value[-1] in _EDGE:
        return "账号不能以 . _ - 开头或结尾"
    return None
