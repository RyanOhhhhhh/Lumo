"""启动时的账号初始化：注册不开放，第一个管理员来自 .env。

老库（第一版只有邮箱）在启动时顺手补上 username，保证以后能只用账号名登录。
"""

from __future__ import annotations

from sqlalchemy import select
from sqlalchemy.orm import Session

from .config import get_settings
from .db import SessionLocal
from .models import User
from .security import hash_password


def _backfill_usernames(db: Session) -> None:
    """把没有用户名的老账号补成邮箱前缀，重名就加数字后缀。"""
    users = db.scalars(select(User).where(User.username.is_(None))).all()
    if not users:
        return
    taken = {
        name
        for name in db.scalars(select(User.username).where(User.username.is_not(None))).all()
        if name
    }
    for user in users:
        base = (user.email or "").split("@")[0].strip().lower() or f"user{user.id}"
        candidate = base
        suffix = 1
        while candidate in taken:
            suffix += 1
            candidate = f"{base}{suffix}"
        user.username = candidate
        taken.add(candidate)
    db.commit()


def ensure_admin() -> None:
    settings = get_settings()
    with SessionLocal() as db:
        _backfill_usernames(db)
        exists = db.scalar(select(User).where(User.role == "admin"))
        if exists:
            return
        username = (settings.admin_username or settings.admin_email.split("@")[0]).strip().lower()
        admin = User(
            username=username,
            email=settings.admin_email.strip().lower(),
            password_hash=hash_password(settings.admin_password),
            nickname=settings.admin_nickname,
            role="admin",
            is_active=True,
        )
        db.add(admin)
        db.commit()
