"""图片读取：只认 HMAC 签名，不认登录态。

好处：<img src> 直接能用、可以安全地交给浏览器缓存；
坏处：URL 里有签名，转发出去的人 1 小时内能看到这张图。个人 App 可接受。
"""

from __future__ import annotations

from fastapi import APIRouter, HTTPException, Query, status
from fastapi.responses import FileResponse
from sqlalchemy.orm import Session

from ..db import SessionLocal
from ..models import Media
from ..services import storage

router = APIRouter(prefix="/api/media", tags=["media"])

_KEY_FIELD = {"original": "original_key", "display": "display_key", "thumb": "thumb_key"}


@router.get("/{media_id}/file")
def get_file(
    media_id: int,
    v: str = Query("display", pattern="^(original|display|thumb)$"),
    e: int = Query(...),
    s: str = Query(...),
) -> FileResponse:
    if not storage.verify_signature(media_id, v, e, s):
        raise HTTPException(status.HTTP_403_FORBIDDEN, "链接无效或已过期")

    db: Session = SessionLocal()
    try:
        media = db.get(Media, media_id)
        if media is None:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "图片不存在")
        key = getattr(media, _KEY_FIELD[v])
        mime = media.mime
        path = storage.path_for(key)
    finally:
        db.close()

    if not path.exists():
        raise HTTPException(status.HTTP_404_NOT_FOUND, "文件丢了")

    return FileResponse(
        path,
        media_type="image/jpeg" if v != "original" else mime,
        headers={"Cache-Control": "private, max-age=604800, immutable"},
    )
