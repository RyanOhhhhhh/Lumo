"""从备份恢复：扫描快照库 + 照片目录，先看一遍，再决定要不要导进来。

场景：N100 崩了或重装，手上只剩 NAS 上的 `留光/数据库/liuguang-YYYY-MM-DD.db`
和 `留光/照片/`。管理后台要能「填两个路径 → 看看里面是谁的、多少条、图齐不齐 →
选择合并导入或全量替换」。

几条边界，写在这里免得以后忘：
- 快照库只读打开（`mode=ro`），绝不写；导入是「读出来 → 重建」到当前库。
- 照片一律重算派生图：备份里只有 original，display/thumb 用 `images.render` 重生成，
  写回**新**的 key，所以不会和现有文件撞名。
- 合并模式按「用户 username + 记录 (happened_at, content, place_name)」去重，
  重复的跳过；全量替换会先删当前库的记录/照片，只在库是空的时候允许（或 force）。
- 如果照片目录正好就是当前媒体目录（库没了、照片卷还在），不复制文件，
  直接把快照里的三份 key 认回来；缺哪份就按缺图计数。
- 替换只在独立来源、照片完整且数据库提交成功后清理旧照片。
- 头像、报告一起导；头像按 `avatars/{user_id}.jpg` 重新写。
"""

from __future__ import annotations

import sqlite3
from uuid import uuid4
from .story_schema import PhotoStory
import hashlib
from contextlib import closing, contextmanager
from itertools import groupby
from heapq import nlargest
import time
from dataclasses import dataclass, field
from datetime import datetime
from pathlib import Path
from typing import Any

from sqlalchemy import delete, select
from sqlalchemy.orm import Session

from ..config import get_settings
from ..models import Entry, Media, Report, User
from . import avatars, images, storage

USER_FIELDS = (
    "username",
    "email",
    "password_hash",
    "nickname",
    "role",
    "is_active",
    "avatar_key",
    "prefs_json",
    "created_at",
)
ENTRY_FIELDS = (
    "content",
    "happened_at",
    "happened_tz_offset",
    "lat",
    "lng",
    "coord_system",
    "place_name",
    "mood",
    "created_at",
    "updated_at",
    "edit_count",
    "last_edited_at",
    "deleted_at",
    "hidden_at",
)
MEDIA_FIELDS = (
    "story_json",
    "story_revision",
    "kind",
    "original_key",
    "display_key",
    "thumb_key",
    "mime",
    "byte_size",
    "width",
    "height",
    "captured_at",
    "captured_tz_offset",
    "exif_json",
    "sort",
    "created_at",
)
REPORT_FIELDS = (
    "kind",
    "period_start",
    "period_end",
    "content_md",
    "model",
    "prompt_version",
    "tokens_in",
    "tokens_out",
    "status",
    "error",
    "source_fingerprint",
    "source_entry_count",
    "source_latest_at",
    "created_at",
    "updated_at",
)

REQUIRED_TABLES = ("users", "entries", "media")


@dataclass
class Snapshot:
    """快照视图。导入时在只读连接的生命周期内分批读取。"""

    db_path: Path
    users: list[dict[str, Any]] = field(default_factory=list)
    entries: list[dict[str, Any]] = field(default_factory=list)
    media: list[dict[str, Any]] = field(default_factory=list)
    reports: list[dict[str, Any]] = field(default_factory=list)


def _connect(db_path: Path) -> sqlite3.Connection:
    """独立快照不创建 WAL/SHM 文件。未合并的日志可能有更新，不能忽略。"""
    for suffix in ("-wal", "-journal"):
        sidecar = Path(str(db_path) + suffix)
        if sidecar.exists() and sidecar.stat().st_size:
            raise ValueError("数据库仍有事务日志，请先使用 SQLite 备份生成独立快照")
    uri = db_path.as_uri() + "?mode=ro&immutable=1"
    conn = sqlite3.connect(uri, uri=True)
    conn.row_factory = sqlite3.Row
    return conn


def _columns(conn: sqlite3.Connection, table: str) -> set[str]:
    return {row["name"] for row in conn.execute(f'PRAGMA table_info("{table}")')}


class _Rows:
    def __init__(self, conn, table, sql):
        self.conn, self.table, self.sql = conn, table, sql

    def __len__(self):
        return self.conn.execute(f'SELECT count(*) FROM "{self.table}"').fetchone()[0]

    def __iter__(self):
        cursor = self.conn.execute(self.sql)
        while batch := cursor.fetchmany(128):
            for row in batch:
                yield dict(row)


def _rows(conn, table, fields, *, stream=False):
    have = _columns(conn, table)
    if not have:
        return []
    # id 一定取；带 user_id / entry_id 的表也一起取，导入时要靠它们重建外键
    wanted = ["id", *fields, "user_id", "entry_id"]
    cols = [c for c in dict.fromkeys(wanted) if c in have]
    if not cols:
        return []
    sql = f'SELECT {", ".join(cols)} FROM "{table}" ORDER BY id'
    if stream:
        if table == "media":
            sql = sql.removesuffix("ORDER BY id") + "ORDER BY entry_id, id"
        return _Rows(conn, table, sql)
    return [dict(row) for row in conn.execute(sql)]


def load(db_path: Path) -> Snapshot:
    with snapshot(db_path, stream=False) as snap:
        return snap


def preview_item(path, media_id):
    with closing(_connect(path)) as conn:
        fields = _columns(conn, "media")
        if not {"id", "original_key"} <= fields:
            return None
        cols = "original_key, mime" if "mime" in fields else "original_key"
        row = conn.execute(f"SELECT {cols} FROM media WHERE id=?", (media_id,)).fetchone()
        return dict(row) if row else None


@contextmanager
def snapshot(db_path: Path, *, stream=True):
    db_path = db_path.expanduser().resolve()
    if not db_path.is_file():
        raise ValueError(f"找不到这个数据库文件：{db_path}")
    if db_path.suffix.lower() not in {".db", ".sqlite", ".sqlite3"}:
        raise ValueError("只认 .db / .sqlite / .sqlite3 结尾的快照文件")

    try:
        conn = _connect(db_path)
    except (OSError, sqlite3.DatabaseError) as exc:
        raise ValueError("快照不可读，请检查文件和目录权限") from exc
    try:
        if conn.execute("PRAGMA quick_check").fetchall()[0][0] != "ok":
            raise ValueError("数据库快照完整性检查失败")
        tables = {
            row["name"]
            for row in conn.execute("SELECT name FROM sqlite_master WHERE type='table'")
        }
        missing = [t for t in REQUIRED_TABLES if t not in tables]
        if missing:
            raise ValueError(f"这个文件不像留光的库，缺少表：{', '.join(missing)}")
        snap = Snapshot(db_path=db_path)
        snap.users = _rows(conn, "users", USER_FIELDS)
        snap.entries = _rows(conn, "entries", ENTRY_FIELDS, stream=stream)
        snap.media = _rows(conn, "media", MEDIA_FIELDS, stream=stream)
        snap.reports = _rows(conn, "reports", REPORT_FIELDS, stream=stream) if "reports" in tables else []
        yield snap
    except sqlite3.DatabaseError as exc:
        raise ValueError(f"读不了这个库（可能损坏或不完整）：{exc}") from exc
    finally:
        conn.close()


def _entry_media(media: list[dict[str, Any]]) -> dict[int, list[dict[str, Any]]]:
    out: dict[int, list[dict[str, Any]]] = {}
    for row in media:
        out.setdefault(int(row["entry_id"]), []).append(row)
    for rows in out.values():
        rows.sort(key=lambda r: (int(r.get("sort") or 0), int(r["id"])))
    return out


def _file_size(path: Path) -> int:
    try:
        return path.stat().st_size
    except OSError:
        return 0


def scan(db_path: Path, media_dir: Path) -> dict[str, Any]:
    """扫描：统计 + 每个用户一行 + 前 12 条记录预览 + 原图齐不齐。"""
    started = time.time()
    with snapshot(db_path) as snap:
        return _scan(snap, media_dir, started)


def _scan(snap, media_dir, started):
    media_dir = media_dir.expanduser().resolve()

    users = {int(u["id"]): u for u in snap.users}
    ordered = nlargest(12, snap.entries, key=lambda e: str(e.get("happened_at") or ""))
    preview_ids = {int(e["id"]) for e in ordered}
    by_entry = {}

    per_user: dict[int, dict[str, Any]] = {}
    for entry, items in _entry_batches(snap):
        if int(entry["id"]) in preview_ids:
            by_entry[int(entry["id"])] = items
        uid = int(entry["user_id"])
        row = per_user.setdefault(
            uid, {"user_id": uid, "entries": 0, "media": 0, "first": None, "last": None}
        )
        row["entries"] += 1
        row["media"] += len(items)
        when = entry.get("happened_at")
        if when:
            row["first"] = when if row["first"] is None else min(row["first"], when)
            row["last"] = when if row["last"] is None else max(row["last"], when)

    user_rows = []
    for uid, row in sorted(per_user.items(), key=lambda kv: -kv[1]["entries"]):
        user = users.get(uid, {})
        row["username"] = user.get("username") or user.get("email") or f"#{uid}"
        row["nickname"] = user.get("nickname") or ""
        row["entry_count"] = row.pop("entries")
        row["first_at"] = row.pop("first")
        row["last_at"] = row.pop("last")
        user_rows.append(row)

    found = 0
    missing = 0
    for item in snap.media:
        key = str(item.get("original_key") or "")
        if not key:
            missing += 1
            continue
        target = (media_dir / key).resolve()
        if media_dir in target.parents and target.is_file():
            found += 1
        else:
            missing += 1

    preview = []
    for entry in ordered:
        uid = int(entry["user_id"])
        user = users.get(uid, {})
        items = by_entry.get(int(entry["id"]), [])
        preview.append(
            {
                "id": int(entry["id"]),
                "username": user.get("username") or user.get("email") or f"#{uid}",
                "happened_at": entry.get("happened_at"),
                "content": (entry.get("content") or "")[:160],
                "place_name": entry.get("place_name") or "",
                "mood": entry.get("mood") or "",
                "deleted": bool(entry.get("deleted_at")),
                "media": [
                    {
                        "id": int(m["id"]),
                        "sort": int(m.get("sort") or 0),
                        "exists": _media_src(media_dir, str(m.get("original_key") or "")) is not None,
                    }
                    for m in items
                ],
            }
        )

    settings = get_settings()
    return {
        "db_path": str(snap.db_path),
        "db_bytes": _file_size(snap.db_path),
        "media_dir": str(media_dir),
        "media_dir_ok": media_dir.is_dir(),
        "current_db": str(Path(settings.database_url.replace("sqlite:///", ""))),
        "counts": {
            "users": len(snap.users),
            "entries": len(snap.entries),
            "media": len(snap.media),
            "reports": len(snap.reports),
        },
        "media_files": {"found": found, "missing": missing},
        "users": user_rows,
        "preview": preview,
        "elapsed_ms": int((time.time() - started) * 1000),
    }


def _as_dt(value: Any) -> datetime | None:
    if value in (None, ""):
        return None
    if isinstance(value, datetime):
        return value
    text = str(value).replace("T", " ").split("+")[0].strip()
    for fmt in ("%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%d"):
        try:
            return datetime.strptime(text, fmt)
        except ValueError:
            continue
    return None


def _media_src(media_dir: Path, key: str) -> Path | None:
    if not key:
        return None
    target = (media_dir / key).resolve()
    if media_dir not in target.parents:
        return None
    return target if target.is_file() else None


def _existing_keys(item: dict[str, Any]) -> tuple[str, str, str] | None:
    """库里丢了、照片还在时，把快照里的三份 key 直接认回来（不复制）。"""
    keys = (
        str(item.get("original_key") or ""),
        str(item.get("display_key") or ""),
        str(item.get("thumb_key") or ""),
    )
    if not all(keys):
        return None
    if not all(storage.path_for(key).is_file() for key in keys):
        return None
    return keys


def _entry_batches(snap):
    if not isinstance(snap.media, _Rows):
        grouped = _entry_media(snap.media)
        for row in snap.entries:
            yield row, grouped.get(int(row["id"]), [])
        return
    groups = groupby(snap.media, key=lambda m: int(m["entry_id"]))
    current = next(groups, None)
    for row in snap.entries:
        eid = int(row["id"])
        while current and current[0] < eid:
            current = next(groups, None)
        if current and current[0] == eid:
            yield row, sorted(current[1], key=lambda m: (int(m.get("sort") or 0), int(m["id"])))
            current = next(groups, None)
        else:
            yield row, []


def import_snapshot(
    db: Session,
    snap: Snapshot,
    media_dir: Path,
    *,
    mode: str,
    force: bool = False,
) -> dict[str, Any]:
    """把快照导入当前库。mode = merge | replace。

    merge：缺的用户建出来、缺的记录补进去，已有的跳过。
    replace：先清空当前库的记录/照片/报告（用户账号保留，含管理员），再全量导入。
    """
    started = time.time()
    if mode not in {"merge", "replace"}:
        raise ValueError("mode 只能是 merge 或 replace")
    media_dir = media_dir.expanduser().resolve()
    if not media_dir.is_dir():
        raise ValueError(f"照片目录不存在：{media_dir}")
    live = get_settings().media_root.resolve()
    # samefile 也能认出同一卷的不同挂载路径。目录嵌套时也不清理，以免误删来源。
    reuse_existing = media_dir.samefile(live)
    overlap = reuse_existing or live in media_dir.parents or media_dir in live.parents
    old_keys: set[str] = set()

    entries_now = db.scalar(select(Entry.id).limit(1)) is not None
    if mode == "replace":
        if entries_now and not force:
            raise ValueError("当前库里已有记录，全量替换会先删掉它们；确认清空请带 force")
        # 文件系统无法随 SQLite 回滚。这里只记录候选文件，不能先删再读。
        if not overlap:
            for row in db.execute(select(Media.original_key, Media.display_key, Media.thumb_key)):
                old_keys.update(row)
        db.execute(delete(Report))
        db.execute(delete(Media))
        db.execute(delete(Entry))
        db.flush()

    # ---- 用户 ----
    created_users = 0
    merged_users = 0
    user_id_map: dict[int, int] = {}
    for row in snap.users:
        username = (row.get("username") or "").strip()
        email = (row.get("email") or "").strip().lower() or None
        existing = None
        if username:
            existing = db.scalar(select(User).where(User.username == username))
        if existing is None and email:
            existing = db.scalar(select(User).where(User.email == email))
        if existing is not None:
            user_id_map[int(row["id"])] = existing.id
            merged_users += 1
            continue

        user = User(
            username=username or None,
            email=email or f"restored-{row['id']}@liuguang.local",
            password_hash=str(row.get("password_hash") or ""),
            nickname=str(row.get("nickname") or ""),
            role="user",  # 不从备份里继承管理员，避免多出一个后台账号
            is_active=bool(row.get("is_active", 1)),
            prefs_json=row.get("prefs_json"),
            created_at=_as_dt(row.get("created_at")) or datetime.now(),
        )
        db.add(user)
        db.flush()
        user_id_map[int(row["id"])] = user.id
        created_users += 1

        avatar_key = str(row.get("avatar_key") or "")
        src = _media_src(media_dir, avatar_key) if avatar_key else None
        if src is not None:
            try:
                data = avatars.process(src.read_bytes())
                key = f"avatars/{user.id}.jpg"
                storage.write_bytes(key, data)
                user.avatar_key = key
            except Exception:  # noqa: BLE001 —— 头像坏了不该挡住整次恢复
                user.avatar_key = None

    # ---- 记录 + 照片 ----
    existing_keys = {
        (int(e.user_id), _as_dt(e.happened_at), hashlib.sha256((e.content or "").strip().encode()).digest(),
         (e.place_name or "").strip())
        for e in db.execute(select(Entry.user_id, Entry.happened_at, Entry.content, Entry.place_name)
                            .execution_options(yield_per=128))
    }

    imported_entries = 0
    skipped_entries = 0
    copied_media = 0
    missing_media = 0
    failed_media: list[str] = []
    settings = get_settings()

    for row, media_items in _entry_batches(snap):
        if row.get("deleted_at"):
            skipped_entries += 1
            continue
        new_uid = user_id_map.get(int(row["user_id"]))
        if new_uid is None:
            skipped_entries += 1
            continue
        happened = _as_dt(row.get("happened_at")) or datetime.now()
        content = (row.get("content") or "").strip()
        place = (row.get("place_name") or "").strip()
        key = (new_uid, happened, hashlib.sha256(content.encode()).digest(), place)
        if key in existing_keys:
            skipped_entries += 1
            continue
        existing_keys.add(key)

        offset = row.get("happened_tz_offset")
        hidden_at = _as_dt(row.get("hidden_at"))
        if row.get("hidden_at") and hidden_at is None:
            raise ValueError("无法识别快照中的隐藏时间，已停止导入")
        entry = Entry(
            user_id=new_uid,
            content=row.get("content") or "",
            happened_at=happened,
            happened_tz_offset=480 if offset in (None, "") else int(offset),
            hidden_at=hidden_at,
            lat=row.get("lat"),
            lng=row.get("lng"),
            coord_system=str(row.get("coord_system") or "wgs84"),
            place_name=row.get("place_name"),
            mood=row.get("mood"),
            created_at=_as_dt(row.get("created_at")) or happened,
            updated_at=_as_dt(row.get("updated_at")) or happened,
            edit_count=int(row.get("edit_count") or 0),
            last_edited_at=_as_dt(row.get("last_edited_at")),
        )
        db.add(entry)
        db.flush()
        imported_entries += 1

        for item in media_items:
            story = item.get("story_json")
            story_data = PhotoStory.model_validate_json(story).model_dump_json(exclude_none=True) if story else None
            story_version = uuid4().hex if story_data or item.get("story_revision") else None
            if reuse_existing:
                keys = _existing_keys(item)
                if keys is None:
                    missing_media += 1
                    continue
                original_key, display_key, thumb_key = keys
                db.add(
                    Media(
                        user_id=new_uid,
                        entry_id=entry.id,
                        kind=str(item.get("kind") or "image"),
                        original_key=original_key,
                        display_key=display_key,
                        thumb_key=thumb_key,
                        mime=str(item.get("mime") or "image/jpeg"),
                        byte_size=int(item.get("byte_size") or 0),
                        width=int(item.get("width") or 0),
                        height=int(item.get("height") or 0),
                        captured_at=_as_dt(item.get("captured_at")),
                        captured_tz_offset=item.get("captured_tz_offset"),
                        story_json=story_data, story_revision=story_version,
                        exif_json=item.get("exif_json"),
                        sort=int(item.get("sort") or 0),
                    )
                )
                copied_media += 1
                continue

            src = _media_src(media_dir, str(item.get("original_key") or ""))
            if src is None:
                missing_media += 1
                continue
            try:
                with src.open("rb") as raw:
                    size = raw.seek(0, 2)
                    rendered = images.render(raw, settings.thumb_size, settings.display_max_size)
            except Exception as exc:  # noqa: BLE001
                failed_media.append(f"#{item['id']} {type(exc).__name__}")
                continue
            original_key = storage.new_key(new_uid, rendered.original_ext)
            display_key = storage.new_key(new_uid, ".jpg")
            thumb_key = storage.new_key(new_uid, ".jpg")
            with src.open("rb") as raw:
                storage.copy_upload(original_key, raw, size)
            storage.write_bytes(display_key, rendered.display)
            storage.write_bytes(thumb_key, rendered.thumb)
            db.add(
                Media(
                    user_id=new_uid,
                    entry_id=entry.id,
                    kind=str(item.get("kind") or "image"),
                    original_key=original_key,
                    display_key=display_key,
                    thumb_key=thumb_key,
                    mime=rendered.mime,
                    byte_size=size,
                    width=rendered.width,
                    height=rendered.height,
                    captured_at=_as_dt(item.get("captured_at")),
                    captured_tz_offset=item.get("captured_tz_offset"),
                    story_json=story_data, story_revision=story_version,
                    exif_json=item.get("exif_json"),
                    sort=int(item.get("sort") or 0),
                )
            )
            copied_media += 1

    # ---- 报告 ----
    imported_reports = 0
    for row in snap.reports:
        new_uid = user_id_map.get(int(row["user_id"]))
        if new_uid is None:
            continue
        period_start = _as_dt(row.get("period_start"))
        if period_start is None:
            continue
        exists = db.scalar(
            select(Report.id).where(
                Report.user_id == new_uid,
                Report.kind == str(row.get("kind") or ""),
                Report.period_start == period_start,
            )
        )
        if exists:
            continue
        db.add(
            Report(
                user_id=new_uid,
                kind=str(row.get("kind") or "daily"),
                period_start=period_start,
                period_end=_as_dt(row.get("period_end")) or period_start,
                content_md=str(row.get("content_md") or ""),
                model=str(row.get("model") or ""),
                prompt_version=str(row.get("prompt_version") or "v1"),
                tokens_in=int(row.get("tokens_in") or 0),
                tokens_out=int(row.get("tokens_out") or 0),
                status=row.get("status") or ("done" if row.get("content_md") else "failed"),
                error=row.get("error"),
                source_fingerprint=row.get("source_fingerprint") or "",
                source_entry_count=int(row.get("source_entry_count") or 0),
                source_latest_at=_as_dt(row.get("source_latest_at")),
                created_at=_as_dt(row.get("created_at")),
                updated_at=_as_dt(row.get("updated_at")),
            )
        )
        imported_reports += 1

    db.commit()
    # 独立来源的照片全部写入新 UUID；缺图或解码失败时保留旧文件供人工找回。
    if old_keys and copied_media == len(snap.media) and not missing_media and not failed_media:
        storage.remove_keys(*old_keys)
    return {
        "mode": mode,
        "created_users": created_users,
        "merged_users": merged_users,
        "imported_entries": imported_entries,
        "skipped_entries": skipped_entries,
        "copied_media": copied_media,
        "missing_media": missing_media,
        "failed_media": failed_media[:20],
        "imported_reports": imported_reports,
        "elapsed_ms": int((time.time() - started) * 1000),
    }
