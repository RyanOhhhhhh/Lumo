"""图片读取：只认 HMAC 签名，不认登录态。

好处：<img src> 直接能用、可以安全地交给浏览器缓存；
坏处：URL 里有签名，转发出去的人 1 小时内能看到这张图。个人 App 可接受。

另外提供图库用的列表接口：把「所有图片」按上传顺序倒序分页给出，
每条带上它属于哪条记录，前端点图能直接跳回去。
"""

from __future__ import annotations

import base64

from fastapi import APIRouter, Depends, HTTPException, Query, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field, StrictBool
from sqlalchemy import func, select
from sqlalchemy.orm import Session, load_only

from ..db import SessionLocal, get_db
from ..deps import get_current_user
from ..models import Entry, Media, User
from ..schemas import GalleryPage
from ..serializers import gallery_item_to_out
from ..services import storage

router = APIRouter(prefix="/api/media", tags=["media"])

_KEY_FIELD = {"original": "original_key", "display": "display_key", "thumb": "thumb_key"}

# 用户能看见的图 = 记录没隐藏、没删除
_VISIBLE = (Entry.hidden_at.is_(None), Entry.deleted_at.is_(None))


def _encode_cursor(media_id: int) -> str:
    return base64.urlsafe_b64encode(str(media_id).encode()).decode().rstrip("=")


def _decode_cursor(cursor: str) -> int:
    try:
        padded = cursor + "=" * (-len(cursor) % 4)
        return int(base64.urlsafe_b64decode(padded.encode()).decode())
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "分页参数不对") from exc


class FavoriteChange(BaseModel):
    entry: int = Field(gt=0, le=2**63 - 1)
    photo: int = Field(gt=0, le=2**63 - 1)
    saved: StrictBool


class FavoriteBatch(BaseModel):
    changes: list[FavoriteChange] = Field(max_length=200)


@router.post("/favorites")
def sync_favorites(
    body: FavoriteBatch,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    visible = (Media.user_id == user.id, Entry.user_id == user.id, *_VISIBLE)
    changes = {(item.entry, item.photo): item.saved for item in body.changes}
    if changes:
        query = select(Media).join(Entry, Media.entry_id == Entry.id).where(
            *visible, Media.id.in_([item.photo for item in body.changes])
        )
        for photo in db.scalars(query):
            key = (photo.entry_id, photo.id)
            if key in changes:
                photo.favorite = changes[key]
        db.commit()
    favorites = select(Media.entry_id, Media.id).join(Entry, Media.entry_id == Entry.id).where(
        *visible, Media.favorite.is_(True)
    )
    return {"favorites": [f"{entry}-{photo}" for entry, photo in db.execute(favorites)]}


@router.get("", response_model=GalleryPage)
def list_gallery(
    limit: int = Query(60, ge=1, le=200),
    cursor: str | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> GalleryPage:
    """图库：按图片 id 倒序（≈ 上传/拍摄顺序倒序），游标分页。"""
    query = (
        select(Media, Entry)
        .options(
            load_only(Media.id, Media.width, Media.height, Media.mime, Media.sort, Media.captured_at),
            load_only(Entry.id, Entry.content, Entry.happened_at, Entry.happened_tz_offset, Entry.place_name),
        )
        .join(Entry, Media.entry_id == Entry.id)
        .where(Media.user_id == user.id, Entry.user_id == user.id, *_VISIBLE)
    )
    if cursor:
        query = query.where(Media.id < _decode_cursor(cursor))
    rows = db.execute(query.order_by(Media.id.desc()).limit(limit + 1)).all()
    has_more = len(rows) > limit
    items = rows[:limit]
    total = db.scalar(
        select(func.count(Media.id))
        .join(Entry, Media.entry_id == Entry.id)
        .where(Media.user_id == user.id, Entry.user_id == user.id, *_VISIBLE)
    )
    return GalleryPage(
        items=[gallery_item_to_out(media, entry) for media, entry in items],
        next_cursor=_encode_cursor(items[-1][0].id) if has_more and items else None,
        total=int(total or 0),
    )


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
