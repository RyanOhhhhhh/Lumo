"""图片读取：只认 HMAC 签名，不认登录态。

好处：<img src> 直接能用、可以安全地交给浏览器缓存；
坏处：URL 里有签名，转发出去的人 1 小时内能看到这张图。个人 App 可接受。

另外提供图库用的列表接口：把「所有图片」按上传顺序倒序分页给出，
每条带上它属于哪条记录，前端点图能直接跳回去。
"""

from __future__ import annotations

import base64
import hashlib
import json
from uuid import uuid4

from sqlalchemy import update
import stat
from typing import Literal

from fastapi import APIRouter, Depends, HTTPException, Query, status
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field, StrictBool
from sqlalchemy import func, select
from sqlalchemy.orm import Session, load_only

from ..db import SessionLocal, get_db
from ..deps import get_current_user
from ..models import AlbumMember, Entry, Media, User
from ..schemas import GalleryPage
from ..serializers import gallery_item_to_out
from ..services.page_totals import page_total
from ..services import storage
from ..services.story_schema import PhotoStory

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


class AlbumChange(BaseModel):
    action: Literal["add", "remove", "cover", "rename", "delete"]
    name: str = Field(min_length=1, max_length=24)
    key: str = Field(default="", max_length=41)
    target: str = Field(default="", max_length=24)


class AlbumBatch(BaseModel):
    changes: list[AlbumChange] = Field(max_length=200)


@router.post("/albums")
def sync_albums(
    body: AlbumBatch, user: User = Depends(get_current_user), db: Session = Depends(get_db)
) -> dict:
    visible = select(Media.entry_id, Media.id).join(Entry, Media.entry_id == Entry.id).where(
        Media.user_id == user.id, Entry.user_id == user.id, *_VISIBLE
    )
    photos = {f"{entry}-{photo}": photo for entry, photo in db.execute(visible)}
    query = select(AlbumMember).where(AlbumMember.user_id == user.id)
    original = {(row.name, row.media_id): row for row in db.scalars(query)}
    members = {pair: row.cover for pair, row in original.items()}
    for change in body.changes:
        name = change.name.strip()
        target = change.target.strip()
        if not name or (change.action == "rename" and not target):
            raise HTTPException(422, "相册名称不能为空")
        if change.action in ("rename", "delete"):
            if change.action == "rename" and name == target:
                continue
            if not any(n == name and pid in photos.values() for n, pid in members):
                continue
            covered = any(n == target and cover for (n, _), cover in members.items())
            for pair in list(members):
                if pair[0] == name:
                    was_cover = members.pop(pair)
                    if change.action == "rename":
                        dest = (target, pair[1])
                        members[dest] = members.get(dest, False) or (was_cover and not covered)
            continue
        photo = photos.get(change.key)
        if photo is None:
            continue
        pair = (name, photo)
        if change.action == "add":
            members.setdefault(pair, False)
        elif change.action == "remove":
            members.pop(pair, None)
        elif pair in members:
            for key in members:
                if key[0] == name:
                    members[key] = key == pair
    for pair, row in original.items():
        if pair not in members:
            db.delete(row)
        elif row.cover != members[pair]:
            row.cover = members[pair]
    for name, pid in members.keys() - original.keys():
        db.add(AlbumMember(user_id=user.id, name=name, media_id=pid, cover=members[name, pid]))
    if body.changes:
        db.commit()
    keys = {pid: key for key, pid in photos.items()}
    return {"items": [
        {"name": n, "key": keys[pid], "cover": cover}
        for (n, pid), cover in members.items() if pid in keys
    ]}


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


class StoryChange(BaseModel):
    key: str = Field(pattern=r"^[0-9]{1,19}-[0-9]{1,19}-[a-f0-9]{64}$")
    revision: str = Field(pattern=r"^([0-9a-f]{32})?$")
    story: PhotoStory


def _accessible(owner: int):
    return (Media.user_id == owner, Media.entry_id.in_(
        select(Entry.id).where(Entry.user_id == owner, *_VISIBLE)
    ))


@router.get("/stories")
def story_index(user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> dict:
    rows = db.execute(select(Media.id, Media.entry_id, Media.story_revision).where(
        *_accessible(user.id), Media.story_revision.is_not(None)
    ))
    return {"items": [{"photo": p, "entry": e, "revision": rev} for p, e, rev in rows]}


def _story_row(db: Session, owner: int, media_id: int):
    row = db.execute(select(Media.entry_id, Media.thumb_key, Media.story_revision, Media.story_json)
                     .where(Media.id == media_id, *_accessible(owner))).one_or_none()
    if row is None:
        raise HTTPException(404, "照片不存在")
    return row


def _story_key(media_id: int, row) -> str:
    try:
        digest = hashlib.sha256(storage.read_bytes(row.thumb_key)).hexdigest()
    except OSError as exc:
        raise HTTPException(503, "照片缩略图暂不可用") from exc
    return f"{row.entry_id}-{media_id}-{digest}"


@router.get("/{media_id}/story")
def get_story(media_id: int, user: User = Depends(get_current_user), db: Session = Depends(get_db)) -> dict:
    row = _story_row(db, user.id, media_id)
    return {"key": _story_key(media_id, row), "revision": row.story_revision or "",
            "story": json.loads(row.story_json) if row.story_json else {"notes": []}}


@router.post("/{media_id}/story")
def put_story(media_id: int, body: StoryChange, user: User = Depends(get_current_user),
              db: Session = Depends(get_db)) -> dict:
    owner = user.id
    row = _story_row(db, owner, media_id)
    if body.key != _story_key(media_id, row):
        raise HTTPException(409, "照片已变化")
    data = body.story.model_dump_json(exclude_none=True) if body.story.caption or body.story.notes else None
    if data == row.story_json:
        return {"revision": row.story_revision or ""}
    token = uuid4().hex
    # Keep a revision after clearing the text so a stale phone cannot resurrect it.
    result = db.execute(update(Media).where(
        Media.id == media_id, Media.entry_id == row.entry_id, Media.thumb_key == row.thumb_key,
        Media.story_revision == (body.revision or None), *_accessible(owner)
    ).values(story_json=data, story_revision=token).execution_options(synchronize_session=False))
    if result.rowcount != 1:
        db.rollback()
        raise HTTPException(409, "故事已变化，请先同步")
    db.commit()
    return {"revision": token}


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
    total = len(items) if not cursor and not has_more else page_total(
        db, user.id, ("gallery",),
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
        key_column = getattr(Media, _KEY_FIELD[v])
        row = db.execute(select(key_column, Media.mime).where(Media.id == media_id)).one_or_none()
        if row is None:
            raise HTTPException(status.HTTP_404_NOT_FOUND, "图片不存在")
        key, mime = row
        path = storage.path_for(key)
    finally:
        db.close()

    try:
        info = path.stat()
    except (FileNotFoundError, NotADirectoryError):
        raise HTTPException(status.HTTP_404_NOT_FOUND, "文件丢了") from None
    if not stat.S_ISREG(info.st_mode):
        raise HTTPException(status.HTTP_404_NOT_FOUND, "文件丢了")

    return FileResponse(
        path,
        stat_result=info,
        media_type="image/jpeg" if v != "original" else mime,
        headers={"Cache-Control": "private, max-age=604800, immutable"},
    )
