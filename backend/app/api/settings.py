"""设置接口：个人偏好、数据统计、导出。

偏好存 `users.prefs_json`（一段 JSON），这样加设置项不用动表结构；
读取时永远从「默认值 + 存下来的差异」合成，所以老数据、删掉的项都不会出问题。
"""

from __future__ import annotations

import json
from datetime import datetime, timedelta, timezone
from typing import Literal

from fastapi import APIRouter, Depends, Response
from fastapi.responses import StreamingResponse
from collections import OrderedDict
from threading import Lock
from time import monotonic
from sqlalchemy import func, select, text
from sqlalchemy.orm import Session, selectinload

from ..deps import get_current_user
from ..db import get_db
from ..models import Entry, Media, Report, ReportRun, User
from ..schemas import ReportKindStat, ReportStats, SettingsStats, UserPrefs, UserPrefsPatch
from ..services import storage
from ..services.prefs import prefs_of as _prefs_of

router = APIRouter(prefix="/api/settings", tags=["settings"])


@router.get("", response_model=UserPrefs)
def read_prefs(user: User = Depends(get_current_user)) -> UserPrefs:
    return _prefs_of(user)


@router.patch("", response_model=UserPrefs)
def update_prefs(
    payload: UserPrefsPatch,
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> UserPrefs:
    merged = _prefs_of(user).model_dump()
    merged.update(payload.model_dump(exclude_unset=True, exclude_none=True))
    prefs = UserPrefs.model_validate(merged)
    user.prefs_json = json.dumps(prefs.model_dump(), ensure_ascii=False)
    db.commit()
    return prefs


def _dir_bytes(keys: list[str | None]) -> int:
    """三份文件（原图/展示图/缩略图）在磁盘上的实际占用。"""
    total = 0
    for key in keys:
        if not key:
            continue
        try:
            total += storage.path_for(key).stat().st_size
        except OSError:
            # 文件被手工删过也算正常，别让统计接口整个 500
            continue
    return total


_capacity = OrderedDict()
_capacity_lock = Lock()


def _media_capacity(db, uid, visible):
    revision = db.scalar(text(
        "SELECT json_extract(journal_window, '$[#-1][0]') FROM users WHERE id=:uid"
    ), {"uid": uid})
    key = (uid, revision)
    now = monotonic()
    with _capacity_lock:
        cached = _capacity.get(key)
        if revision and cached and now - cached[0] < 300:
            return cached[1:]

    return _scan_capacity(db, uid, visible, key, now)


def _scan_capacity(db, uid, visible, key, now):
    media_rows = db.execute(
        select(Media.original_key, Media.display_key, Media.thumb_key).where(
            Media.user_id == uid, Media.entry_id.in_(
            select(Entry.id).where(*visible)
        ))
        .execution_options(yield_per=256)
    )
    media_count = storage_bytes = 0
    for batch in media_rows.partitions(256):
        media_count += len(batch)
        storage_bytes += _dir_bytes([k for row in batch for k in row])

    if key[1]:
        with _capacity_lock:
            _capacity[key] = (now, media_count, storage_bytes)
            if len(_capacity) > 128:
                _capacity.popitem(last=False)
    return media_count, storage_bytes


@router.get("/stats", response_model=SettingsStats)
def stats(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> SettingsStats:
    visible = (Entry.user_id == user.id, Entry.deleted_at.is_(None))
    entry_count, hidden_count = db.execute(
        select(func.count(Entry.id), func.count(Entry.hidden_at)).where(*visible)
    ).one()

    media_count, storage_bytes = _media_capacity(db, user.id, visible)

    first_entry = db.execute(
        select(Entry.happened_at, Entry.happened_tz_offset)
        .where(*visible)
        .order_by(Entry.happened_at.asc(), Entry.id.asc())
        .limit(1)
    ).one_or_none()
    latest_entry = db.execute(
        select(Entry.happened_at, Entry.happened_tz_offset)
        .where(*visible)
        .order_by(Entry.happened_at.desc(), Entry.id.desc())
        .limit(1)
    ).one_or_none()

    report_count = db.scalar(select(func.count(Report.id)).where(Report.user_id == user.id)) or 0

    return SettingsStats(
        entry_count=entry_count,
        hidden_count=hidden_count,
        media_count=media_count,
        storage_bytes=storage_bytes,
        first_entry_at=first_entry.happened_at if first_entry else None,
        latest_entry_at=latest_entry.happened_at if latest_entry else None,
        first_entry_tz_offset=first_entry.happened_tz_offset if first_entry else 480,
        latest_entry_tz_offset=latest_entry.happened_tz_offset if latest_entry else 480,
        account_created_at=user.created_at,
        report_count=report_count,
    )


@router.get("/report-stats", response_model=ReportStats)
def report_stats(
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> ReportStats:
    """报告生成的历史统计：共几次、被重新生成覆盖掉几次、按类型分、token 用量。

    数据源是 `report_runs`（只追加的流水），所以已经被覆盖的旧报告也计在内。
    """
    # Each kind contributes one row, regardless of the number of generations.
    rows = db.execute(
        select(
            ReportRun.kind,
            func.count().label("runs"),
            func.count().filter(ReportRun.status == "done").label("done"),
            func.count(ReportRun.period_start.distinct()).label("periods"),
            func.sum(ReportRun.tokens_in).label("tokens_in"),
            func.sum(ReportRun.tokens_out).label("tokens_out"),
            func.min(ReportRun.created_at).label("first_at"),
            func.max(ReportRun.created_at).label("last_at"),
        )
        .where(ReportRun.user_id == user.id)
        .group_by(ReportRun.kind)
        .order_by(func.min(ReportRun.created_at), func.min(ReportRun.id))
    ).all()
    by_kind = [
        ReportKindStat(
            kind=row.kind, runs=row.runs, done=row.done, failed=row.runs - row.done,
            tokens_in=row.tokens_in or 0, tokens_out=row.tokens_out or 0, last_at=row.last_at,
        )
        for row in rows
    ]
    order = {"daily": 0, "weekly": 1, "monthly": 2, "yearly": 3}
    return ReportStats(
        total_runs=sum(row.runs for row in rows),
        replaced_runs=sum(row.runs - row.periods for row in rows),
        tokens_in=sum(item.tokens_in for item in by_kind),
        tokens_out=sum(item.tokens_out for item in by_kind),
        first_at=min((row.first_at for row in rows), default=None),
        last_at=max((row.last_at for row in rows), default=None),
        by_kind=sorted(by_kind, key=lambda item: order.get(item.kind, 9)),
    )


@router.get("/export")
def export_all(
    format: Literal["json", "md"] = "json",
    user: User = Depends(get_current_user),
    db: Session = Depends(get_db),
) -> Response:
    """导出自己的全部记录（图片给的是签名链接，不是二进制）。

    `format=md` 给一份能直接读的 Markdown（拿去存档、粘进笔记软件）；
    默认 JSON 给程序用。真要备份图片，用 deploy/backup.sh 的 rsync。
    """
    uid = user.id
    metadata = {
        "app": "留光",
        "exported_at": datetime.now(timezone.utc).isoformat(),
        "user": {"username": user.username, "nickname": user.nickname, "email": user.email,
                 "created_at": user.created_at.isoformat()},
    }
    stamp = datetime.now().strftime("%Y%m%d-%H%M")
    return StreamingResponse(
        _stream_export(db, uid, metadata, format),
        media_type="text/markdown; charset=utf-8" if format == "md" else "application/json",
        headers={"Content-Disposition": f'attachment; filename="liuguang-{stamp}.{format}"'},
    )


def _export_row(entry):
    return {
        "id": entry.id,
        "content": entry.content,
        "happened_at": entry.happened_at.isoformat(),
        "happened_tz_offset": entry.happened_tz_offset,
        "lat": entry.lat,
        "lng": entry.lng,
        "place_name": entry.place_name,
        "mood": entry.mood,
        "hidden": entry.hidden_at is not None,
        "created_at": entry.created_at.isoformat(),
        "media": [
            {
                "id": m.id,
                "mime": m.mime,
                "width": m.width,
                "height": m.height,
                "byte_size": m.byte_size,
                "captured_at": m.captured_at.isoformat() if m.captured_at else None,
                # 链接有效期 1 小时；要长期保存请用 deploy/backup.sh
                "url": storage.signed_url(m.id, "original"),
            }
            for m in entry.media
        ],
    }


def _stream_export(db, uid, metadata, fmt):
    # One SQLite read snapshot keeps the count and streamed batches consistent.
    if not db.connection().connection.driver_connection.in_transaction:
        db.execute(text("BEGIN"))
    visible = (Entry.user_id == uid, Entry.deleted_at.is_(None))
    metadata["count"] = db.scalar(select(func.count(Entry.id)).where(*visible))
    query = (
        select(Entry).where(*visible)
        .options(selectinload(Entry.media).load_only(
            Media.entry_id, Media.id, Media.mime, Media.width, Media.height, Media.byte_size,
            Media.captured_at, raiseload=True,
        ))
        .order_by(Entry.happened_at, Entry.id)
        .execution_options(yield_per=64)
    )
    if fmt == "json":
        yield json.dumps(metadata, ensure_ascii=False)[:-1] + ', "entries": ['
    else:
        yield _markdown_header(metadata)
    for index, entry in enumerate(db.scalars(query)):
        item = _export_row(entry)
        if fmt == "json":
            yield ("," if index else "") + json.dumps(item, ensure_ascii=False)
        else:
            yield "\n" + _markdown_entry(item)
    if fmt == "json":
        yield "]}"


def _local_time(iso: str, offset_minutes: int) -> str:
    """把存下来的 UTC 时间换回记录发生时的地方时间（不依赖服务器时区）。"""
    moment = datetime.fromisoformat(iso) + timedelta(minutes=offset_minutes)
    return moment.strftime("%Y-%m-%d %H:%M")


def _markdown_header(payload: dict) -> str:
    """把导出的 JSON 摊成一份能直接读的 Markdown。

    每段用 `---` 隔开、图片用 Markdown 图片语法，粘进任何笔记软件都能看。
    """
    user = payload["user"]
    lines = [
        f"# 留光 · {user['nickname']} 的记录",
        "",
        f"导出于 {_local_time(payload['exported_at'], 480)}　共 {payload['count']} 条",
        "",
    ]
    if not payload["count"]:
        lines += ["还没有记录。", ""]
        return "\n".join(lines)

    return "\n".join(lines)


def _markdown_entry(item):
    lines = []
    offset = item["happened_tz_offset"]
    title = _local_time(item["happened_at"], offset)
    if item["place_name"]:
        title = f"{title} · {item['place_name']}"
    if item["hidden"]:
        title = f"{title}（已隐藏）"
    lines += ["---", "", f"## {title}", ""]

    text = (item["content"] or "").strip()
    if text:
        lines += [text, ""]

    if item["lat"] is not None and item["lng"] is not None:
        lines += [f"坐标：{item['lat']:.7f}, {item['lng']:.7f}", ""]

    for media in item["media"]:
        alt = media["captured_at"] or "照片"
        lines += [f"![{alt}]({media['url']})", ""]

    return "\n".join(lines)
