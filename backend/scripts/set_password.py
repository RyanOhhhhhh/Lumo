"""手动改密码：注册不开放、管理员也可能忘了自己的密码时用这个。

用法（在 backend 目录下）：
    .venv\\Scripts\\python.exe -m scripts.set_password ryan 393939
"""

from __future__ import annotations

import sys

from sqlalchemy import func, select

from app.bootstrap import ensure_admin
from app.db import SessionLocal, init_db
from app.models import User
from app.security import hash_password


def main(argv: list[str]) -> int:
    if len(argv) != 3:
        print("用法：python -m scripts.set_password <账号或邮箱> <新密码>")
        return 2
    account, password = argv[1].strip(), argv[2]
    if len(password) < 6:
        print("密码至少 6 位")
        return 2

    init_db()
    ensure_admin()  # 顺带补老账号的 username，并保证管理员存在
    with SessionLocal() as db:
        user = db.scalar(select(User).where(func.lower(User.username) == account.lower()))
        if user is None:
            user = db.scalar(select(User).where(func.lower(User.email) == account.lower()))
        if user is None:
            print(f"找不到账号：{account}")
            return 1
        user.password_hash = hash_password(password)
        db.commit()
        print(f"已重置 {user.username or user.email} 的密码")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
