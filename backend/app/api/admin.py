"""管理员：建号、停用、重置密码。注册不开放，所以这是唯一入口。"""

from __future__ import annotations

from fastapi import APIRouter, Depends, HTTPException, status
from sqlalchemy import func, select
from sqlalchemy.orm import Session

from ..db import get_db
from ..deps import require_admin
from ..models import User
from ..schemas import AdminPasswordReset, UserCreate, UserOut, UserPatch
from ..serializers import user_to_out
from ..security import hash_password

router = APIRouter(prefix="/api/admin", tags=["admin"])


@router.get("/users", response_model=list[UserOut])
def list_users(
    _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> list[UserOut]:
    users = db.scalars(select(User).order_by(User.id)).all()
    return [user_to_out(u) for u in users]


@router.post("/users", response_model=UserOut, status_code=status.HTTP_201_CREATED)
def create_user(
    payload: UserCreate,
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> UserOut:
    if db.scalar(select(User).where(User.email == payload.email)) is not None:
        raise HTTPException(status.HTTP_409_CONFLICT, "这个邮箱已经有人用了")
    if payload.role not in {"user", "admin"}:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "role 只能是 user 或 admin")
    username = (payload.username or payload.email.split("@")[0]).strip().lower()
    if db.scalar(select(User).where(func.lower(User.username) == username)) is not None:
        raise HTTPException(status.HTTP_409_CONFLICT, "这个账号名已经有人用了")
    user = User(
        username=username,
        email=payload.email,
        password_hash=hash_password(payload.password),
        nickname=payload.nickname or username,
        role=payload.role,
    )
    db.add(user)
    db.commit()
    db.refresh(user)
    return user_to_out(user)


@router.patch("/users/{user_id}", response_model=UserOut)
def patch_user(
    user_id: int,
    payload: UserPatch,
    admin: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> UserOut:
    user = db.get(User, user_id)
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "用户不存在")
    if payload.is_active is False and user.id == admin.id:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "不能停用自己")
    if payload.nickname is not None:
        user.nickname = payload.nickname
    if payload.is_active is not None:
        user.is_active = payload.is_active
    if payload.role is not None:
        if payload.role not in {"user", "admin"}:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "role 只能是 user 或 admin")
        if payload.role != "admin" and user.id == admin.id:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "不能取消自己的管理员身份")
        user.role = payload.role
    db.commit()
    db.refresh(user)
    return user_to_out(user)


@router.post("/users/{user_id}/password", status_code=status.HTTP_204_NO_CONTENT)
def reset_password(
    user_id: int,
    payload: AdminPasswordReset,
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> None:
    user = db.get(User, user_id)
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "用户不存在")
    user.password_hash = hash_password(payload.new_password)
    db.commit()
