"""登录 / 注册 / 当前用户 / 改密码 / 头像。"""

from __future__ import annotations

import re

from fastapi import APIRouter, Depends, File, HTTPException, Request, UploadFile, status
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from ..config import get_settings
from ..db import get_db
from ..deps import get_current_user
from ..models import User
from ..schemas import (
    LoginRequest,
    NicknamePatch,
    PasswordChange,
    RegisterRequest,
    TokenOut,
    UserOut,
)
from ..security import create_access_token, hash_password, verify_password
from ..serializers import user_to_out
from ..services import auth_limits, avatars, checks, usernames

router = APIRouter(prefix="/api/auth", tags=["auth"])

PASSWORD_MIN, PASSWORD_MAX = 6, 20


def _check_registration(username: str, password: str) -> None:
    """注册规则集中在一处（`services/usernames.py`），前端那份只是提前提示。"""
    problem = usernames.check(username)
    if problem:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, problem)
    if len(password) < PASSWORD_MIN:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, f"密码至少 {PASSWORD_MIN} 位")
    if len(password) > PASSWORD_MAX:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, f"密码最多 {PASSWORD_MAX} 位")


_RATE_LIMIT = {429: {"description": "操作太频繁，Retry-After 表示需要等待的秒数"}}


@router.post("/login", response_model=TokenOut, responses=_RATE_LIMIT)
def login(payload: LoginRequest, request: Request, db: Session = Depends(get_db)) -> TokenOut:
    auth_limits.login_sources.reserve(auth_limits.source(request))
    account = payload.account
    user = None
    if account:
        # 先按用户名找（不分大小写），找不到再当邮箱
        user = db.scalar(select(User).where(func.lower(User.username) == account.lower()))
        if user is None:
            user = db.scalar(select(User).where(func.lower(User.email) == account.lower()))
    label = f"user:{user.id}" if user else f"unknown:{account.casefold()}"
    attempt = auth_limits.login_accounts.reserve(label)
    if user is None or not verify_password(payload.password, user.password_hash):
        raise HTTPException(status.HTTP_401_UNAUTHORIZED, "账号或密码不对")
    if not user.is_active:
        raise HTTPException(status.HTTP_403_FORBIDDEN, "账号已停用，请联系管理员")
    auth_limits.login_accounts.clear(attempt)
    return TokenOut(
        access_token=create_access_token(user.id, user.session_version),
        user=user_to_out(user),
    )


@router.get("/registration")
def registration(db: Session = Depends(get_db)) -> dict[str, bool]:
    return {"enabled": checks.registration_open(db)}


@router.post("/register", response_model=TokenOut, status_code=status.HTTP_201_CREATED, responses=_RATE_LIMIT)
def register(payload: RegisterRequest, request: Request, db: Session = Depends(get_db)) -> TokenOut:
    """自助注册：账号 + 密码，注册完直接登录。"""
    if not checks.registration_open(db):
        raise HTTPException(status.HTTP_403_FORBIDDEN, "现在不开放注册")

    auth_limits.registrations.reserve(auth_limits.source(request))
    _check_registration(payload.username, payload.password)

    # 统一小写存（登录用 func.lower 比较，大小写不敏感），展示时也用这个
    username = usernames.normalize(payload.username) or payload.username
    taken = db.scalar(select(User.id).where(func.lower(User.username) == username))
    if taken is not None:
        raise HTTPException(status.HTTP_409_CONFLICT, "这个账号已经有人用了")

    # 老表结构里 email 非空且唯一，这里用「账号@liuguang.local」占位；
    # 用户之后想绑真实邮箱再单独加接口。
    email = f"{username}@liuguang.local"
    if db.scalar(select(User.id).where(func.lower(User.email) == email.lower())) is not None:
        raise HTTPException(status.HTTP_409_CONFLICT, "这个账号已经有人用了")

    user = User(
        username=username,
        email=email,
        nickname=payload.username,
        password_hash=hash_password(payload.password),
        role="user",
        is_active=True,
    )
    db.add(user)
    db.commit()
    db.refresh(user)

    return TokenOut(
        access_token=create_access_token(user.id, user.session_version),
        user=user_to_out(user),
    )


@router.get("/me", response_model=UserOut)
def me(user: User = Depends(get_current_user)) -> UserOut:
    return user_to_out(user)


@router.patch("/me", response_model=UserOut)
def update_me(
    payload: NicknamePatch,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> UserOut:
    """改昵称。账号名（username）不改：它参与登录，改了容易把自己锁在门外。"""
    user.nickname = payload.nickname
    db.commit()
    db.refresh(user)
    return user_to_out(user)


@router.post("/me/password", status_code=status.HTTP_204_NO_CONTENT)
def change_password(
    payload: PasswordChange,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> None:
    if not verify_password(payload.old_password, user.password_hash):
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "原密码不对")
    user.password_hash = hash_password(payload.new_password)
    user.revoke_sessions()
    db.commit()


@router.post("/me/avatar", response_model=UserOut)
def upload_avatar(
    file: UploadFile = File(...),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> UserOut:
    """换头像：服务端统一裁成正方形 512px JPEG，原图不保留。"""
    limit = get_settings().max_upload_mb * 1024 * 1024
    data = file.file.read(limit + 1)
    if not data:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "文件是空的")
    if len(data) > limit:
        raise HTTPException(
            status.HTTP_413_REQUEST_ENTITY_TOO_LARGE,
            f"图片太大了，最多 {get_settings().max_upload_mb} MB",
        )
    try:
        avatars.save(user, data)
    except ValueError as exc:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, str(exc)) from exc
    db.commit()
    db.refresh(user)
    return user_to_out(user)


@router.delete("/me/avatar", status_code=status.HTTP_204_NO_CONTENT)
def reset_avatar(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> None:
    """删掉自己的头像，回到默认头像。"""
    avatars.clear(user)
    db.commit()
