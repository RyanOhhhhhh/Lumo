"""管理后台：跨用户看/管全部数据，只有 role=admin 能调。

和用户侧接口的分工：
- `/api/entries`、`/api/media` 一律按 `user_id` 过滤，是数据隔离的第一道防线；
- 这里的 `/api/admin/*` 故意不过滤用户，但每个口子都挂 `require_admin`，
  而且**只能看，改动都写成显式的单个操作**（隐藏/恢复/删除），不做批量删库。
"""

from __future__ import annotations

import os
import platform
import sys
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Query, status
from sqlalchemy import Date, func, select
from sqlalchemy.orm import Session, selectinload

from ..config import get_settings
from ..db import get_db
from ..deps import require_admin
from ..models import Entry, Media, Report, ReportRun, SitePolicy, User, utcnow
from ..schemas import (
    AdminDayCount,
    AdminChecks,
    RegistrationPolicy,
    AdminEntryPage,
    AdminEntryRow,
    AdminMediaPage,
    AdminMediaRow,
    AdminOverview,
    AdminPasswordReset,
    AdminReportPage,
    AdminReportRow,
    AdminSystem,
    AdminTableRow,
    AdminUserPage,
    AdminUserRow,
    MediaOut,
    UserCreate,
    UserOut,
    UserPatch,
)
from ..serializers import entry_status, media_to_out, user_to_out
from ..security import hash_password
from ..services import checks, storage, usernames

router = APIRouter(prefix="/api/admin", tags=["admin"])

_STARTED_AT = utcnow()

# 后台按日期筛选时用：库里存 UTC，用户看到的日期是 +480 分钟之后那天（与 api/entries.py 的 DEFAULT_TZ 一致）
_DEFAULT_TZ = 480

# 状态筛选：给管理后台的「只看正常 / 只看隐藏 / 含已删除」用
_STATUS_FILTERS = {
    "normal": (Entry.hidden_at.is_(None), Entry.deleted_at.is_(None)),
    "hidden": (Entry.hidden_at.is_not(None), Entry.deleted_at.is_(None)),
    "deleted": (Entry.deleted_at.is_not(None),),
    "all": (),
}


def _since_days(days: int) -> datetime:
    return utcnow() - timedelta(days=days)


def _day_start(day: date) -> datetime:
    """把「本地某一天」换算成库里存的 UTC 时刻。

    后台按日期筛选时，用户想的是「记录自己那天」——`happened_at` 存 UTC、显示时 +8 小时，
    所以这一天在库里的范围是 `day 00:00 - 8h` 到 `次日 00:00 - 8h`。
    """
    return datetime(day.year, day.month, day.day) - timedelta(minutes=_DEFAULT_TZ)


def _excerpt(text: str, chars: int = 60) -> str:
    flat = (text or "").strip().replace("\n", " ")
    return flat[:chars] + "…" if len(flat) > chars else flat


# ---------------------------------------------------------------------------
# 概览
# ---------------------------------------------------------------------------


@router.get("/overview", response_model=AdminOverview)
def overview(
    _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> AdminOverview:
    users_total = db.scalar(select(func.count(User.id))) or 0
    users_active = db.scalar(select(func.count(User.id)).where(User.is_active.is_(True))) or 0
    entries_total = db.scalar(select(func.count(Entry.id))) or 0
    hidden = db.scalar(
        select(func.count(Entry.id)).where(
            Entry.hidden_at.is_not(None), Entry.deleted_at.is_(None)
        )
    ) or 0
    deleted = db.scalar(select(func.count(Entry.id)).where(Entry.deleted_at.is_not(None))) or 0
    media_total = db.scalar(select(func.count(Media.id))) or 0
    media_bytes = db.scalar(select(func.coalesce(func.sum(Media.byte_size), 0))) or 0
    reports_total = db.scalar(select(func.count(Report.id))) or 0
    runs_total = db.scalar(select(func.count(ReportRun.id))) or 0
    tokens_in = db.scalar(select(func.coalesce(func.sum(ReportRun.tokens_in), 0))) or 0
    tokens_out = db.scalar(select(func.coalesce(func.sum(ReportRun.tokens_out), 0))) or 0

    since = _since_days(14)
    entry_days = dict(
        db.execute(
            select(func.date(Entry.happened_at), func.count(Entry.id))
            .where(Entry.happened_at >= since, Entry.deleted_at.is_(None))
            .group_by(func.date(Entry.happened_at))
        ).all()
    )
    media_days = dict(
        db.execute(
            select(func.date(Media.created_at), func.count(Media.id))
            .where(Media.created_at >= since)
            .group_by(func.date(Media.created_at))
        ).all()
    )

    recent: list[AdminDayCount] = []
    today = utcnow().date()
    for offset in range(13, -1, -1):
        day = today - timedelta(days=offset)
        key = day.isoformat()
        recent.append(
            AdminDayCount(
                day=key,
                entries=int(entry_days.get(key, 0)),
                media=int(media_days.get(key, 0)),
            )
        )

    return AdminOverview(
        users_total=int(users_total),
        users_active=int(users_active),
        entries_total=int(entries_total),
        entries_hidden=int(hidden),
        entries_deleted=int(deleted),
        media_total=int(media_total),
        media_bytes=int(media_bytes),
        reports_total=int(reports_total),
        runs_total=int(runs_total),
        tokens_in=int(tokens_in),
        tokens_out=int(tokens_out),
        recent=recent,
    )


# ---------------------------------------------------------------------------
# 用户
# ---------------------------------------------------------------------------


@router.get("/users/page", response_model=AdminUserPage)
def page_users(
    q: str | None = None,
    page: int = Query(1, ge=1),
    size: int = Query(20, ge=1, le=100),
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> AdminUserPage:
    """带统计的用户列表（`/api/admin/users` 那个是给下拉框用的简版）。"""
    query = select(User)
    if q:
        like = f"%{q.strip().lower()}%"
        query = query.where(
            func.lower(func.coalesce(User.username, "")).like(like)
            | func.lower(User.email).like(like)
            | func.lower(User.nickname).like(like)
        )
    total = db.scalar(select(func.count()).select_from(query.subquery())) or 0
    users = db.scalars(query.order_by(User.id).offset((page - 1) * size).limit(size)).all()
    ids = [u.id for u in users]

    visible = (Entry.deleted_at.is_(None), Entry.hidden_at.is_(None))
    entry_counts = dict(
        db.execute(
            select(Entry.user_id, func.count(Entry.id))
            .where(Entry.user_id.in_(ids), *visible)
            .group_by(Entry.user_id)
        ).all()
    ) if ids else {}
    hidden_counts = dict(
        db.execute(
            select(Entry.user_id, func.count(Entry.id))
            .where(Entry.user_id.in_(ids), Entry.hidden_at.is_not(None), Entry.deleted_at.is_(None))
            .group_by(Entry.user_id)
        ).all()
    ) if ids else {}
    media_counts = dict(
        db.execute(
            select(Media.user_id, func.count(Media.id))
            .where(Media.user_id.in_(ids))
            .group_by(Media.user_id)
        ).all()
    ) if ids else {}
    byte_sums = dict(
        db.execute(
            select(Media.user_id, func.coalesce(func.sum(Media.byte_size), 0))
            .where(Media.user_id.in_(ids))
            .group_by(Media.user_id)
        ).all()
    ) if ids else {}
    last_entries = dict(
        db.execute(
            select(Entry.user_id, func.max(Entry.happened_at))
            .where(Entry.user_id.in_(ids), Entry.deleted_at.is_(None))
            .group_by(Entry.user_id)
        ).all()
    ) if ids else {}

    return AdminUserPage(
        items=[
            AdminUserRow(
                id=u.id,
                username=u.username,
                email=u.email,
                nickname=u.nickname,
                role=u.role,
                is_active=u.is_active,
                created_at=u.created_at,
                entry_count=int(entry_counts.get(u.id, 0)),
                hidden_count=int(hidden_counts.get(u.id, 0)),
                media_count=int(media_counts.get(u.id, 0)),
                bytes=int(byte_sums.get(u.id, 0)),
                last_entry_at=last_entries.get(u.id),
            )
            for u in users
        ],
        total=int(total),
    )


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
    username = usernames.normalize(payload.username or payload.email.split("@")[0])
    problem = usernames.check(username)
    if problem:
        raise HTTPException(status.HTTP_400_BAD_REQUEST, problem)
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
        if not payload.is_active:
            user.revoke_sessions()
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
    user.revoke_sessions()
    db.commit()


# ---------------------------------------------------------------------------
# 记录
# ---------------------------------------------------------------------------


@router.get("/entries", response_model=AdminEntryPage)
def page_entries(
    user_id: int | None = None,
    q: str | None = None,
    state: str = Query("all", pattern="^(normal|hidden|deleted|all)$"),
    start: date | None = None,
    end: date | None = None,
    page: int = Query(1, ge=1),
    size: int = Query(30, ge=1, le=100),
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> AdminEntryPage:
    query = select(Entry).options(selectinload(Entry.media)).join(User, Entry.user_id == User.id)
    if user_id:
        query = query.where(Entry.user_id == user_id)
    if q:
        like = f"%{q.strip()}%"
        query = query.where(
            Entry.content.like(like) | func.coalesce(Entry.place_name, "").like(like)
        )
    # 日期按"记录的当地时间"算：happened_at 存的是 UTC，用户看到的日期是 +tz_offset 之后那天
    if start:
        query = query.where(Entry.happened_at >= _day_start(start))
    if end:
        query = query.where(Entry.happened_at < _day_start(end + timedelta(days=1)))
    query = query.where(*_STATUS_FILTERS[state])

    total = db.scalar(select(func.count()).select_from(query.subquery())) or 0
    entries = db.scalars(
        query.order_by(Entry.happened_at.desc(), Entry.id.desc())
        .offset((page - 1) * size)
        .limit(size)
    ).all()

    owners = {
        u.id: u
        for u in db.scalars(
            select(User).where(User.id.in_({e.user_id for e in entries} or {0}))
        ).all()
    }

    items: list[AdminEntryRow] = []
    for e in entries:
        owner = owners.get(e.user_id)
        thumb = storage.signed_url(e.media[0].id, "thumb") if e.media else None
        items.append(
            AdminEntryRow(
                id=e.id,
                user_id=e.user_id,
                username=owner.username if owner else None,
                nickname=owner.nickname if owner else "",
                happened_at=e.happened_at,
                happened_tz_offset=e.happened_tz_offset,
                place_name=e.place_name,
                content=_excerpt(e.content, 120),
                status=entry_status(e),
                media_count=len(e.media),
                thumb_url=thumb,
                created_at=e.created_at,
            )
        )
    return AdminEntryPage(items=items, total=int(total), page=page, size=size)


@router.patch("/entries/{entry_id}", response_model=AdminEntryRow)
def patch_entry(
    entry_id: int,
    payload: dict,
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> AdminEntryRow:
    """只允许改两个开关：hidden（在时间轴/地图里藏起来）、deleted（软删除）。"""
    entry = db.get(Entry, entry_id)
    if entry is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "记录不存在")
    if "hidden" in payload:
        entry.hidden_at = utcnow() if payload["hidden"] else None
    if "deleted" in payload:
        entry.deleted_at = utcnow() if payload["deleted"] else None
    db.commit()
    db.refresh(entry)
    owner = db.get(User, entry.user_id)
    return AdminEntryRow(
        id=entry.id,
        user_id=entry.user_id,
        username=owner.username if owner else None,
        nickname=owner.nickname if owner else "",
        happened_at=entry.happened_at,
        happened_tz_offset=entry.happened_tz_offset,
        place_name=entry.place_name,
        content=_excerpt(entry.content, 120),
        status=entry_status(entry),
        media_count=len(entry.media),
        thumb_url=storage.signed_url(entry.media[0].id, "thumb") if entry.media else None,
        created_at=entry.created_at,
    )


@router.get("/entries/{entry_id}/media", response_model=list[MediaOut])
def entry_media(
    entry_id: int, _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> list[MediaOut]:
    """展开一条记录时用：它的全部照片（签名地址现签）。"""
    entry = db.get(Entry, entry_id)
    if entry is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "记录不存在")
    return [media_to_out(m) for m in entry.media]


@router.delete("/entries/{entry_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_entry(
    entry_id: int, _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> None:
    """彻底删掉一条记录：连图片文件一起清（不可恢复，前端会二次确认）。"""
    entry = db.get(Entry, entry_id)
    if entry is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "记录不存在")
    keys: list[str] = []
    for m in entry.media:
        keys += [m.original_key, m.display_key, m.thumb_key]
    db.delete(entry)
    db.commit()
    for key in keys:
        try:
            storage.remove_keys(key)
        except OSError:
            pass


# ---------------------------------------------------------------------------
# 照片
# ---------------------------------------------------------------------------


@router.get("/media", response_model=AdminMediaPage)
def page_media(
    user_id: int | None = None,
    start: date | None = None,
    end: date | None = None,
    page: int = Query(1, ge=1),
    size: int = Query(40, ge=1, le=100),
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> AdminMediaPage:
    conds = []
    if user_id:
        conds.append(Media.user_id == user_id)
    if start:
        conds.append(Entry.happened_at >= _day_start(start))
    if end:
        conds.append(Entry.happened_at < _day_start(end + timedelta(days=1)))

    query = select(Media, Entry).join(Entry, Media.entry_id == Entry.id).where(*conds)
    total = db.scalar(select(func.count()).select_from(query.subquery())) or 0
    bytes_total = db.scalar(
        select(func.coalesce(func.sum(Media.byte_size), 0))
        .select_from(Media)
        .join(Entry, Media.entry_id == Entry.id)
        .where(*conds)
    )
    rows = db.execute(
        query.order_by(Media.id.desc()).offset((page - 1) * size).limit(size)
    ).all()
    owners = {
        u.id: u
        for u in db.scalars(
            select(User).where(User.id.in_({m.user_id for m, _ in rows} or {0}))
        ).all()
    }
    items = [
        AdminMediaRow(
            id=m.id,
            user_id=m.user_id,
            username=owners[m.user_id].username if m.user_id in owners else None,
            entry_id=m.entry_id,
            mime=m.mime,
            byte_size=m.byte_size,
            width=m.width,
            height=m.height,
            created_at=m.created_at,
            thumb_url=storage.signed_url(m.id, "thumb"),
            display_url=storage.signed_url(m.id, "display"),
            entry_happened_at=e.happened_at,
            entry_tz_offset=e.happened_tz_offset,
            place_name=e.place_name,
            entry_status=entry_status(e),
        )
        for m, e in rows
    ]
    return AdminMediaPage(
        items=items,
        total=int(total),
        bytes_total=int(bytes_total or 0),
        page=page,
        size=size,
    )


@router.delete("/media/{media_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_media(
    media_id: int, _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> None:
    media = db.get(Media, media_id)
    if media is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "图片不存在")
    keys = [media.original_key, media.display_key, media.thumb_key]
    db.delete(media)
    db.commit()
    for key in keys:
        try:
            storage.remove_keys(key)
        except OSError:
            pass


# ---------------------------------------------------------------------------
# 报告
# ---------------------------------------------------------------------------


@router.get("/reports", response_model=AdminReportPage)
def page_reports(
    user_id: int | None = None,
    kind: str | None = None,
    start: date | None = None,
    end: date | None = None,
    page: int = Query(1, ge=1),
    size: int = Query(30, ge=1, le=100),
    _: User = Depends(require_admin),
    db: Session = Depends(get_db),
) -> AdminReportPage:
    query = select(Report).join(User, Report.user_id == User.id)
    if user_id:
        query = query.where(Report.user_id == user_id)
    if kind:
        query = query.where(Report.kind == kind)
    # 报告的日期按周期起点算（「11 月的月报」= period_start 在同一个月里）
    if start:
        query = query.where(Report.period_start >= start)
    if end:
        query = query.where(Report.period_start <= end)
    total = db.scalar(select(func.count()).select_from(query.subquery())) or 0
    reports = db.scalars(
        query.order_by(Report.updated_at.desc(), Report.id.desc())
        .offset((page - 1) * size)
        .limit(size)
    ).all()
    owners = {
        u.id: u
        for u in db.scalars(
            select(User).where(User.id.in_({r.user_id for r in reports} or {0}))
        ).all()
    }
    return AdminReportPage(
        items=[
            AdminReportRow(
                id=r.id,
                user_id=r.user_id,
                username=owners[r.user_id].username if r.user_id in owners else None,
                kind=r.kind,
                period_start=r.period_start,
                period_end=r.period_end,
                status=r.status,
                model=r.model,
                tokens_in=r.tokens_in,
                tokens_out=r.tokens_out,
                updated_at=r.updated_at,
                excerpt=_excerpt(r.content_md, 100),
            )
            for r in reports
        ],
        total=int(total),
        page=page,
        size=size,
    )


@router.delete("/reports/{report_id}", status_code=status.HTTP_204_NO_CONTENT)
def delete_report(
    report_id: int, _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> None:
    report = db.get(Report, report_id)
    if report is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "报告不存在")
    db.delete(report)
    db.commit()


# ---------------------------------------------------------------------------
# 系统
# ---------------------------------------------------------------------------


def _dir_stats(path: Path) -> tuple[int, int]:
    """返回 (文件数, 字节数)；目录不存在算 0。"""
    if not path.exists():
        return 0, 0
    files = 0
    total = 0
    for root, _dirs, names in os.walk(path):
        for name in names:
            p = Path(root) / name
            try:
                total += p.stat().st_size
                files += 1
            except OSError:
                continue
    return files, total


@router.get("/checks", response_model=AdminChecks)
def status_checks(_: User = Depends(require_admin), db: Session = Depends(get_db)) -> AdminChecks:
    return checks.inspect(db)


@router.patch("/registration", response_model=RegistrationPolicy)
def set_registration(
    payload: RegistrationPolicy, _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> RegistrationPolicy:
    if payload.enabled and not get_settings().allow_registration:
        raise HTTPException(403, "部署配置已禁止自助注册")
    db.merge(SitePolicy(id=1, registration_open=payload.enabled))
    db.commit()
    return payload


@router.get("/system", response_model=AdminSystem)
def system_info(
    _: User = Depends(require_admin), db: Session = Depends(get_db)
) -> AdminSystem:
    settings = get_settings()
    db_path = settings.database_url.removeprefix("sqlite:///")
    db_file = Path(db_path)
    if not db_file.is_absolute():
        db_file = Path.cwd() / db_file
    db_bytes = db_file.stat().st_size if db_file.exists() else 0

    media_dir = settings.media_root
    media_files, media_bytes = _dir_stats(media_dir)

    tables = [
        AdminTableRow(name="users", rows=int(db.scalar(select(func.count(User.id))) or 0)),
        AdminTableRow(name="entries", rows=int(db.scalar(select(func.count(Entry.id))) or 0)),
        AdminTableRow(name="media", rows=int(db.scalar(select(func.count(Media.id))) or 0)),
        AdminTableRow(name="reports", rows=int(db.scalar(select(func.count(Report.id))) or 0)),
        AdminTableRow(
            name="report_runs", rows=int(db.scalar(select(func.count(ReportRun.id))) or 0)
        ),
    ]

    uptime = int((utcnow() - _STARTED_AT).total_seconds())
    return AdminSystem(
        app_version=settings.app_version,
        python=sys.version.split()[0],
        platform=f"{platform.system()} {platform.release()}",
        db_path=str(db_file),
        db_bytes=db_bytes,
        media_dir=str(media_dir),
        media_files=media_files,
        media_bytes=media_bytes,
        tables=tables,
        started_at=_STARTED_AT,
        uptime_seconds=max(uptime, 0),
        report_enabled=settings.report_enabled,
        scheduler_enabled=settings.daily_report_enabled,
    )
