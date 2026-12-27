"""记录 CRUD + 图片上传 + 时间轴分页。

所有查询都以 user_id 过滤——这是多用户数据隔离的唯一入口，别绕过。
"""

from __future__ import annotations

import base64
import json
from datetime import datetime, timedelta, timezone
from uuid import UUID
from threading import Lock

from fastapi import APIRouter, Depends, File, Header, HTTPException, Query, UploadFile, status
from pydantic import BaseModel, Field, StrictBool, field_validator
from sqlalchemy import func, or_, select, text, tuple_, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.orm import Session, selectinload

from ..config import get_settings
from ..db import get_db
from ..services.page_totals import month_rows, page_total
from ..deps import get_current_user
from ..security import verify_password
from ..models import Entry, Media, User, utcnow
from ..schemas import (
    AppliedLocation,
    EntryCreate,
    EntryOut,
    EntryPage,
    EntryPatch,
    MapPin,
    MapPoints,
    MediaOut,
    MonthSummary,
    EntryDeleteIn,
)
from ..serializers import entry_stamp, entry_to_out, media_to_out
from ..services import geocode, images, storage
from ..services.storage import signed_url

router = APIRouter(prefix="/api/entries", tags=["entries"])

DEFAULT_TZ = 480  # 东八区，用户没给偏移时的兜底


class OrganizeChange(BaseModel):
    id: int = Field(gt=0, le=2**63 - 1)
    pinned: StrictBool | None = None
    starred: StrictBool | None = None
    tags: list[str] | None = Field(default=None, max_length=20)

    @field_validator("tags")
    @classmethod
    def validate_tags(cls, tags: list[str] | None) -> list[str] | None:
        if tags is None:
            return None
        cleaned = [tag.strip() for tag in tags]
        if any(not 1 <= len(tag) <= 24 or not tag.isprintable() for tag in cleaned):
            raise ValueError("标签须为 1 至 24 个可见字符")
        return list(dict.fromkeys(cleaned))


class OrganizeBatch(BaseModel):
    changes: list[OrganizeChange] = Field(max_length=200)


@router.post("/organize")
def organize_entries(
    body: OrganizeBatch, user: User = Depends(get_current_user), db: Session = Depends(get_db)
) -> dict:
    visible = (Entry.user_id == user.id, Entry.hidden_at.is_(None), Entry.deleted_at.is_(None))
    for change in body.changes:
        fields = change.model_dump(exclude_none=True, exclude={"id"})
        if "tags" in fields:
            tags = fields.pop("tags")
            fields["tags_json"] = json.dumps(tags, ensure_ascii=False) if tags else None
        if fields:
            # Organization does not count as editing the entry or invalidate summaries.
            db.execute(update(Entry).where(*visible, Entry.id == change.id)
                       .values(**fields, updated_at=Entry.updated_at))
    if body.changes:
        db.commit()
    query = select(Entry.id, Entry.pinned, Entry.starred, Entry.tags_json).where(
        *visible, or_(Entry.pinned.is_(True), Entry.starred.is_(True), Entry.tags_json.is_not(None))
    )
    return {"items": [
        {"id": eid, "pinned": pin, "starred": star, "tags": json.loads(tags) if tags else []}
        for eid, pin, star, tags in db.execute(query)
    ]}


def _split_time(dt: datetime, tz_offset: int | None) -> tuple[datetime, int]:
    """返回 (UTC naive, 偏移分钟)。带时区的直接用，不带时区的按给定偏移当本地时间。"""
    if dt.tzinfo is not None:
        offset = int(dt.utcoffset().total_seconds() // 60)
        return dt.astimezone(timezone.utc).replace(tzinfo=None), offset
    offset = tz_offset if tz_offset is not None else DEFAULT_TZ
    return dt - timedelta(minutes=offset), offset


def _normalize_coord(lat: float | None, lng: float | None, system: str):
    """数据库只存 WGS84；地图选点传进来的 GCJ-02 在这里一次转干净。"""
    if lat is None or lng is None:
        return None, None, "wgs84"
    if system == "gcj02":
        from ..services.geo import gcj02_to_wgs84

        lng, lat = gcj02_to_wgs84(lng, lat)
    return lat, lng, "wgs84"


def _encode_cursor(entry: Entry) -> str:
    raw = f"{entry.happened_at.isoformat()}|{entry.id}"
    return base64.urlsafe_b64encode(raw.encode()).decode().rstrip("=")


def _decode_cursor(cursor: str) -> tuple[datetime, int]:
    try:
        padded = cursor + "=" * (-len(cursor) % 4)
        raw = base64.urlsafe_b64decode(padded.encode()).decode()
        iso, _, entry_id = raw.rpartition("|")
        return datetime.fromisoformat(iso), int(entry_id)
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status.HTTP_400_BAD_REQUEST, "分页参数不对") from exc


def visible_clause():
    """「用户能看见的记录」= 没隐藏、没删除。列表、地图、摘要、详情都要带上它。"""
    return (Entry.hidden_at.is_(None), Entry.deleted_at.is_(None))


def _own_entry(db: Session, user: User, entry_id: int) -> Entry:
    entry = db.scalar(
        select(Entry)
        .options(selectinload(Entry.media))
        .where(
            Entry.id == entry_id,
            Entry.user_id == user.id,
            *visible_clause(),
        )
    )
    if entry is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "记录不存在")
    return entry


@router.post("", response_model=EntryOut, status_code=status.HTTP_201_CREATED)
def create_entry(
    payload: EntryCreate,
    idempotency_key: UUID | None = Header(None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    key = str(idempotency_key) if idempotency_key else None
    previous = select(Entry.id).where(Entry.user_id == user.id, Entry.request_key == key)
    if key and (existing_id := db.scalar(previous)) is not None:
        return entry_to_out(_own_entry(db, user, existing_id))
    if payload.happened_at is None:
        # 前端默认不填时间：记成「收到请求的那一刻」，
        # 偏移必须用客户端给的（拿 UTC 的 0 去存会让时间轴差 8 小时）
        offset = payload.tz_offset_minutes if payload.tz_offset_minutes is not None else DEFAULT_TZ
        happened_at = datetime.now(timezone.utc).replace(tzinfo=None)
    else:
        happened_at, offset = _split_time(payload.happened_at, payload.tz_offset_minutes)
    lat, lng, system = _normalize_coord(payload.lat, payload.lng, payload.coord_system)
    entry = Entry(
        user_id=user.id,
        request_key=key,
        content=(payload.content or "").strip(),
        happened_at=happened_at,
        happened_tz_offset=offset,
        lat=lat,
        lng=lng,
        coord_system=system,
        place_name=payload.place_name,
        mood=payload.mood,
    )
    db.add(entry)
    try:
        db.commit()
    except IntegrityError:
        db.rollback()
        if key and (existing_id := db.scalar(previous)) is not None:
            return entry_to_out(_own_entry(db, user, existing_id))
        raise
    db.refresh(entry)
    return entry_to_out(entry)


class JournalCursor(BaseModel):
    cursor: str | None = Field(None, pattern=r"^[0-9a-f]{32}$")


@router.post("/delta")
def journal_delta(
    request: JournalCursor,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    """Return only current visible versions of changed IDs; an expired cursor needs a baseline."""
    # Pin the log and both ORM queries to the same SQLite read snapshot.
    conn = db.connection()
    if not conn.connection.driver_connection.in_transaction:
        conn.exec_driver_sql("BEGIN")
    raw = db.scalar(text("SELECT journal_window FROM users WHERE id=:uid"), {"uid": user.id})
    events = json.loads(raw)
    head = events[-1][0]
    baseline = {"full": True, "cursor": head}
    start = next((i+1 for i,(token,_) in enumerate(events) if token == request.cursor), None)
    if start is None:
        return baseline
    ids = {eid for _,eid in events[start:]}
    if len(ids) > 80:
        return baseline
    rows = db.scalars(
        select(Entry).options(selectinload(Entry.media))
        .where(Entry.user_id == user.id, Entry.id.in_(ids), *visible_clause())
        .order_by(Entry.id)
    ).all() if ids else []
    return {"full": False, "cursor": head, "items": [entry_to_out(e) for e in rows],
            "removed": sorted(ids - {e.id for e in rows})}


@router.post("/changes")
def entry_changes(
    known: dict[int, str],
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> dict:
    """Compare a client's manifest against this account's complete visible set."""
    if len(known) > 20000 or any(len(value) != 64 for value in known.values()):
        raise HTTPException(422, "无效的同步清单")
    # 同步摘要及返回值都不用 EXIF、展示图和缩略图的存储键。
    query = (select(Entry).options(selectinload(Entry.media).load_only(
                 Media.entry_id, Media.id, Media.width, Media.height, Media.mime, Media.sort,
                 Media.captured_at, Media.original_key, raiseload=True))
             .where(Entry.user_id == user.id, *visible_clause()).order_by(Entry.id)
             .execution_options(yield_per=200))
    keep, changed = [], []
    for entry in db.scalars(query):
        if known.get(entry.id) == entry_stamp(entry):
            keep.append(entry.id)
        else:
            if len(changed) >= 80:
                return {"full": True}
            changed.append(entry_to_out(entry))
    return {"full": False, "keep": keep, "items": changed, "total": len(keep) + len(changed)}


def _local_month():
    # Drop fractional seconds to avoid SQLite rounding 23:59:59.999999 forward.
    return func.strftime(
        "%Y-%m", func.substr(Entry.happened_at, 1, 19),
        func.printf("%+d minutes", func.coalesce(Entry.happened_tz_offset, 0)),
    )


@router.get("", response_model=EntryPage)
def list_entries(
    limit: int = Query(20, ge=1, le=100),
    cursor: str | None = None,
    local_month: str | None = None,
    start: datetime | None = None,
    end: datetime | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryPage:
    query = (
        select(Entry)
        .options(selectinload(Entry.media).load_only(
            Media.id, Media.entry_id, Media.width, Media.height, Media.mime,
            Media.sort, Media.captured_at, Media.original_key, raiseload=True,
        ))
        .where(Entry.user_id == user.id, *visible_clause())
    )
    # 时间区间条件同时用于总数统计
    range_filters = []
    if local_month is not None:
        try:
            month_start = datetime.strptime(local_month, "%Y-%m")
            if month_start.strftime("%Y-%m") != local_month:
                raise ValueError()
            next_month = (month_start + timedelta(days=32)).replace(day=1)
            bounds = [Entry.happened_at >= month_start - timedelta(days=1),
                      Entry.happened_at < next_month + timedelta(days=1),
                      _local_month() == local_month]
        except (ValueError, OverflowError):
            raise HTTPException(422, "月份格式应为 YYYY-MM") from None
        query = query.where(*bounds)
        range_filters.extend(bounds)
    if start is not None:
        start_at = _split_time(start, None)[0]
        query = query.where(Entry.happened_at >= start_at)
        range_filters.append(Entry.happened_at >= start_at)
    if end is not None:
        end_at = _split_time(end, None)[0]
        query = query.where(Entry.happened_at < end_at)
        range_filters.append(Entry.happened_at < end_at)
    if cursor:
        last_at, last_id = _decode_cursor(cursor)
        # Match the composite timeline index, including ties at a page boundary.
        query = query.where(tuple_(Entry.happened_at, Entry.id) < (last_at, last_id))
    rows = db.scalars(
        query.order_by(Entry.happened_at.desc(), Entry.id.desc()).limit(limit + 1)
    ).all()
    has_more = len(rows) > limit
    items = rows[:limit]
    total = len(items) if not cursor and not has_more else page_total(
        db, user.id, ("timeline", start, end, local_month),
        select(func.count(Entry.id)).where(
            Entry.user_id == user.id, *visible_clause(), *range_filters
        )
    )
    return EntryPage(
        items=[entry_to_out(e) for e in items],
        next_cursor=_encode_cursor(items[-1]) if has_more and items else None,
        total=int(total or 0),
    )


@router.get("/summary", response_model=list[MonthSummary])
def timeline_summary(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[MonthSummary]:
    """时间轴首屏用：按月聚合，只给条数、最近一条时间和一张封面缩略图。

    按**记录自己的时区偏移**归月，不按服务器时区，否则月初月末的记录会串月。
    SQLite 负责归月和排名，查询只返回每月一行。
    """
    month = _local_month()
    ranked = (
        select(
            Entry.id, Entry.happened_at, Entry.happened_tz_offset, month.label("local_month"),
            func.count().over(partition_by=month).label("amount"),
            func.row_number().over(
                partition_by=month, order_by=(Entry.happened_at.desc(), Entry.id.desc())
            ).label("position"),
        )
        .where(Entry.user_id == user.id, *visible_clause())
        .subquery()
    )
    cover = (
        select(Media.id)
        .where(Media.user_id == user.id, Media.entry_id == ranked.c.id)
        .order_by(Media.sort, Media.id).limit(1).scalar_subquery()
    )
    rows = month_rows(
        db, user.id,
        select(ranked, cover.label("cover")).where(ranked.c.position == 1)
        .order_by(ranked.c.local_month.desc())
    )
    return [
        MonthSummary(
            year=int(row.local_month[:4]), month=int(row.local_month[5:]),
            count=row.amount, latest_at=row.happened_at,
            latest_tz_offset=row.happened_tz_offset or 0,
            cover_thumb_url=signed_url(row.cover, "thumb") if row.cover else None,
        )
        for row in rows
    ]


@router.get("/map", response_model=MapPoints)
def map_points(
    limit: int = Query(2000, ge=1, le=5000),
    cursor: str | None = None,
    start: datetime | None = None,
    end: datetime | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> MapPoints:
    """地图视图用：只返回带坐标且有照片的记录，省掉正文和多余字段。

    注意这个路由必须排在 /{entry_id} 前面，否则 "map" 会被当成 id 解析。
    """
    photo = (Media.entry_id == Entry.id, Media.kind == "image")
    cover = (select(Media.id).where(*photo).order_by(Media.sort, Media.id)
             .limit(1).correlate(Entry).scalar_subquery())
    count = select(func.count(Media.id)).where(*photo).correlate(Entry).scalar_subquery()
    query = (
        select(Entry.id, Entry.lat, Entry.lng, Entry.happened_at, Entry.happened_tz_offset,
               Entry.place_name, func.substr(Entry.content, 1, 120).label("excerpt"),
               cover.label("cover"), count.label("photos"))
        .where(
            Entry.user_id == user.id,
            *visible_clause(),
            Entry.media.any(Media.kind == "image"),
            Entry.lat.is_not(None),
            Entry.lng.is_not(None),
        )
    )
    if start is not None:
        query = query.where(Entry.happened_at >= _split_time(start, None)[0])
    if end is not None:
        query = query.where(Entry.happened_at < _split_time(end, None)[0])
    if cursor:
        query = query.where(tuple_(Entry.happened_at, Entry.id) < _decode_cursor(cursor))
    rows = db.execute(query.order_by(Entry.happened_at.desc(), Entry.id.desc()).limit(limit + 1)).all()
    items = [
        MapPin(
            id=entry.id,
            lat=entry.lat or 0.0,
            lng=entry.lng or 0.0,
            happened_at=entry.happened_at,
            happened_tz_offset=entry.happened_tz_offset,
            place_name=entry.place_name,
            content=entry.excerpt,
            thumb_url=signed_url(entry.cover, "thumb"),
            display_url=signed_url(entry.cover, "display"),
            media_count=entry.photos,
        )
        for entry in rows[:limit]
    ]
    return MapPoints(items=items, total=len(items),
                     next_cursor=_encode_cursor(rows[limit-1]) if len(rows) > limit else None)


@router.get("/hidden", response_model=EntryPage)
def hidden_entries(
    cursor: str | None = None,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryPage:
    """Account-only recovery list. Deleted rows stay in the admin recycle bin."""
    query = select(Entry).options(selectinload(Entry.media)).where(
        Entry.user_id == user.id, Entry.hidden_at.is_not(None), Entry.deleted_at.is_(None)
    )
    if cursor:
        query = query.where(tuple_(Entry.happened_at, Entry.id) < _decode_cursor(cursor))
    rows = db.scalars(query.order_by(Entry.happened_at.desc(), Entry.id.desc()).limit(21)).all()
    return EntryPage(
        items=[entry_to_out(row) for row in rows[:20]],
        next_cursor=_encode_cursor(rows[19]) if len(rows) > 20 else None,
    )


@router.get("/{entry_id}", response_model=EntryOut)
def get_entry(
    entry_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    return entry_to_out(_own_entry(db, user, entry_id))


@router.patch("/{entry_id}", response_model=EntryOut)
def patch_entry(
    entry_id: int,
    payload: EntryPatch,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    entry = _own_entry(db, user, entry_id)
    if payload.content is not None:
        entry.content = payload.content.strip()
    if payload.happened_at is not None:
        entry.happened_at, entry.happened_tz_offset = _split_time(
            payload.happened_at, payload.tz_offset_minutes
        )
    elif payload.tz_offset_minutes is not None:
        entry.happened_tz_offset = payload.tz_offset_minutes
    if payload.lat is not None or payload.lng is not None:
        entry.lat, entry.lng, entry.coord_system = _normalize_coord(
            payload.lat, payload.lng, payload.coord_system or "wgs84"
        )
    if payload.place_name is not None:
        entry.place_name = payload.place_name
    if payload.mood is not None:
        entry.mood = payload.mood
    # 比较规范化后的值，重复保存或重试不会多记一次编辑。
    if db.is_modified(entry, include_collections=False):
        entry.edit_count = (entry.edit_count or 0) + 1
        entry.last_edited_at = utcnow()
    db.commit()
    db.refresh(entry)
    return entry_to_out(entry)


@router.delete("/{entry_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_entry(
    entry_id: int,
    payload: EntryDeleteIn,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> None:
    """兼容旧客户端的删除入口，**同样要密码**。

    早期版本这里不需要密码，旧页面（浏览器缓存里的老 JS）还能发出无密码请求，
    所以服务端必须自己挡住——前端提示只是体验，不是防线。
    """
    if not verify_password(payload.password, user.password_hash):
        raise HTTPException(status.HTTP_403_FORBIDDEN, "密码不对，删除没有执行")
    entry = _own_entry(db, user, entry_id)
    entry.deleted_at = datetime.now(timezone.utc).replace(tzinfo=None)
    db.commit()


@router.post("/{entry_id}/hide", response_model=EntryOut)
def hide_entry(
    entry_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    """隐藏：从时间轴、地图、报告里消失，但设置页能恢复。"""
    entry = _own_entry(db, user, entry_id)
    entry.hidden_at = datetime.now(timezone.utc).replace(tzinfo=None)
    db.commit()
    db.refresh(entry)
    return entry_to_out(entry)


@router.post("/{entry_id}/restore", response_model=EntryOut)
def restore_entry(
    entry_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    """用户只能取消自己的隐藏，软删除由管理员恢复。"""
    entry = db.scalar(
        select(Entry)
        .options(selectinload(Entry.media))
        .where(
            Entry.id == entry_id, Entry.user_id == user.id,
            Entry.hidden_at.is_not(None), Entry.deleted_at.is_(None),
        )
    )
    if entry is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "记录不存在")
    entry.hidden_at = None
    db.commit()
    db.refresh(entry)
    return entry_to_out(entry)


@router.post("/{entry_id}/delete", response_model=EntryOut)
def delete_entry_with_password(
    entry_id: int,
    payload: EntryDeleteIn,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> EntryOut:
    """用户侧「真删除」：要输密码。

    对用户来说记录消失且不能自己恢复（要管理员在后台取消删除）；
    服务器上的行和图片都还在，只是打了 deleted_at。
    """
    if not verify_password(payload.password, user.password_hash):
        raise HTTPException(status.HTTP_403_FORBIDDEN, "密码不对，删除没有执行")
    entry = _own_entry(db, user, entry_id)
    entry.deleted_at = datetime.now(timezone.utc).replace(tzinfo=None)
    db.commit()
    db.refresh(entry)
    return entry_to_out(entry)


@router.get("/{entry_id}/media", response_model=list[MediaOut])
def list_media(
    entry_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> list[MediaOut]:
    entry = _own_entry(db, user, entry_id)
    return [media_to_out(m) for m in entry.media]


_upload_locks = [Lock() for _ in range(128)]


@router.post("/{entry_id}/media", response_model=MediaOut, status_code=status.HTTP_201_CREATED)
def upload_media(
    entry_id: int,
    file: UploadFile = File(...),
    use_photo_location: bool = Header(True),
    idempotency_key: UUID | None = Header(None),
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> MediaOut:
    with _upload_locks[entry_id % len(_upload_locks)]:
        return _upload_media(entry_id, file, use_photo_location, idempotency_key, user, db)


def _upload_media(entry_id, file, use_photo_location, idempotency_key, user, db):
    entry = db.scalar(select(Entry).where(
        Entry.id == entry_id, Entry.user_id == user.id, *visible_clause()
    ).execution_options(populate_existing=True))
    if entry is None:
        raise HTTPException(404, "记录不存在")
    key = str(idempotency_key) if idempotency_key else None
    previous = select(Media).where(
        Media.entry_id == entry.id, Media.user_id == user.id, Media.request_key == key,
    )
    if key and (existing := db.scalar(previous)) is not None:
        return media_to_out(existing)
    settings = get_settings()
    # 排队时保留上传临时文件，避免每个请求都提前持有整张照片。
    with images.decode_lock:
        size = file.file.seek(0, 2)
        if not size:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "空文件")
        if size > settings.max_upload_mb * 1024 * 1024:
            raise HTTPException(413, f"图片超过 {settings.max_upload_mb}MB")
        try:
            rendered = images.render(file.file, settings.thumb_size, settings.display_max_size)
        except Exception as exc:
            raise HTTPException(status.HTTP_400_BAD_REQUEST, "这张图我读不出来") from exc

    original_key = storage.new_key(user.id, rendered.original_ext)
    display_key = storage.new_key(user.id, ".jpg")
    thumb_key = storage.new_key(user.id, ".jpg")
    media = Media(
        user_id=user.id,
        request_key=key,
        entry_id=entry.id,
        original_key=original_key,
        display_key=display_key,
        thumb_key=thumb_key,
        mime=rendered.mime,
        byte_size=size,
        width=rendered.width,
        height=rendered.height,
        captured_at=rendered.captured_at,
        captured_tz_offset=rendered.captured_tz_offset,
        exif_json=json.dumps(rendered.exif, ensure_ascii=False) if rendered.exif else None,
        sort=db.scalar(select(func.coalesce(func.max(Media.sort), -1) + 1)
                       .where(Media.entry_id == entry.id, Media.user_id == user.id)),
    )
    db.add(media)
    entry.updated_at = utcnow()

    # 顺序上传时，第一张有 GPS 的照片补位。
    applied: AppliedLocation | None = None
    gps = (rendered.exif or {}).get("gps") or {}
    if (use_photo_location and entry.lat is None and entry.lng is None
            and gps.get("lat") is not None and gps.get("lng") is not None):
        entry.lat = float(gps["lat"])
        entry.lng = float(gps["lng"])
        entry.coord_system = "wgs84"
        if not entry.place_name:
            entry.place_name = geocode.reverse(entry.lat, entry.lng)
        applied = AppliedLocation(
            lat=entry.lat, lng=entry.lng, place_name=entry.place_name
        )

    try:
        storage.copy_upload(original_key, file.file, size)
        storage.write_bytes(display_key, rendered.display)
        storage.write_bytes(thumb_key, rendered.thumb)
        db.commit()
    except Exception as exc:
        db.rollback()
        storage.remove_keys(original_key, display_key, thumb_key)
        if key and isinstance(exc, IntegrityError) and (existing := db.scalar(previous)) is not None:
            return media_to_out(existing)
        raise
    db.refresh(media)
    return media_to_out(media, applied)


@router.delete("/{entry_id}/media/{media_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_media(
    entry_id: int,
    media_id: int,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> None:
    entry = _own_entry(db, user, entry_id)
    media = next((m for m in entry.media if m.id == media_id), None)
    if media is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "图片不存在")
    keys = (media.original_key, media.display_key, media.thumb_key)
    db.delete(media)
    entry.updated_at = utcnow()
    db.commit()
    storage.remove_keys(*keys)
