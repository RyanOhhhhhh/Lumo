"""头像取图。公开（但带签名），这样 `<img src>` 能直接引用。"""

from __future__ import annotations

from fastapi import APIRouter, Depends, HTTPException, Response, status
from sqlalchemy.orm import Session

from ..db import get_db
from ..models import User
from ..services import avatars

router = APIRouter(prefix="/api/avatars", tags=["avatars"])


@router.get("/{user_id}")
def get_avatar(
    user_id: int,
    v: str = "",
    e: int = 0,
    s: str = "",
    db: Session = Depends(get_db),
) -> Response:
    if not avatars.verify(user_id, v, e, s):
        raise HTTPException(status.HTTP_403_FORBIDDEN, "链接已过期，刷新页面重新获取")

    user = db.get(User, user_id)
    if user is None or not user.is_active:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "用户不存在")

    data, mime = avatars.read(user)
    return Response(
        content=data,
        media_type=mime,
        headers={
            # 内容变化会换 URL（带 v 参数），所以这里可以放心缓存
            "Cache-Control": "private, max-age=3600",
        },
    )
